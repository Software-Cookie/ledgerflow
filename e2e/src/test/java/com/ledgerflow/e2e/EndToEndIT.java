package com.ledgerflow.e2e;

import com.fasterxml.jackson.databind.JsonNode;
import com.ledgerflow.events.Topics;
import com.ledgerflow.testsupport.Containers;
import com.ledgerflow.testsupport.KafkaTestSupport;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;

import java.io.File;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * The real system, end to end, through the gateway. Ends with the chaos run that proves the NFRs:
 * 0 lost orders, 0 double charges, ledger balanced - while payment and ledger services are killed.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class EndToEndIT {

    private static LedgerFlowStack stack;
    private static Api alice;
    private static Api bob;
    private static Api admin;

    @BeforeAll
    static void boot() {
        long t0 = System.nanoTime();
        stack = new LedgerFlowStack().startAll();
        System.out.printf("E2E stack (7 JVMs + 4 containers) up in %d s%n", TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - t0));
        alice = Api.login(stack.gatewayUrl(), "alice", "password");
        bob = Api.login(stack.gatewayUrl(), "bob", "password");
        admin = Api.login(stack.gatewayUrl(), "admin", "admin");
    }

    @AfterAll
    static void shutdown() {
        if (stack != null) {
            stack.close();
        }
    }

    @Test
    @Order(1)
    void happyPathFromCatalogToConfirmedOrderReadModelLedgerAndEmail() {
        Api.Response catalog = alice.get("/api/inventory/products");
        assertThat(catalog.status()).isEqualTo(200);
        JsonNode coffee = find(catalog.body(), "ACME-COFFEE-1KG");
        int stockBefore = coffee.get("available").asInt();

        Api.Response placed = alice.post("/api/orders", Api.order("acme", "ACME-COFFEE-1KG", 2, coffee.get("priceMinor").asLong()),
                Map.of("Idempotency-Key", UUID.randomUUID().toString()));
        assertThat(placed.status()).isEqualTo(202);
        String id = placed.body().get("id").asText();

        JsonNode order = awaitFinal(alice, id);
        assertThat(order.get("status").asText()).isEqualTo("CONFIRMED");
        assertThat(order.get("sagas").get(0).get("state").asText()).isEqualTo("COMPLETED");

        // CQRS read model caught up (eventually consistent)
        await().atMost(Duration.ofSeconds(20)).until(() -> {
            Api.Response mine = alice.get("/api/customers/alice/orders?limit=50");
            for (JsonNode o : mine.body()) {
                if (o.get("orderId").asText().equals(id)) {
                    return "CONFIRMED".equals(o.get("status").asText());
                }
            }
            return false;
        });
        // stock moved, books posted, customer notified
        assertThat(find(alice.get("/api/inventory/products").body(), "ACME-COFFEE-1KG").get("available").asInt()).isEqualTo(stockBefore - 2);
        JsonNode entries = admin.get("/api/ledger/entries?orderId=" + id).body();
        assertThat(entries).hasSize(1);
        assertThat(entries.get(0).get("kind").asText()).isEqualTo("CAPTURE");
        await().atMost(Duration.ofSeconds(20)).until(() -> mailboxContains(id.substring(0, 8).toUpperCase()));
        // customers cannot read the books
        assertThat(alice.get("/api/ledger/accounts").status()).isEqualTo(403);
    }

    @Test
    @Order(2)
    void declinedPaymentCancelsTheOrderAndPutsStockBack() {
        assertThat(admin.put("/api/payments/admin/provider", provider(100, 0, 0, 0)).status()).isEqualTo(200);
        try {
            int before = find(bob.get("/api/inventory/products").body(), "ACME-MUG").get("available").asInt();
            String id = bob.post("/api/orders", Api.order("acme", "ACME-MUG", 3, 1_200), Map.of()).body().get("id").asText();
            JsonNode order = awaitFinal(bob, id);
            assertThat(order.get("status").asText()).isEqualTo("CANCELLED");
            assertThat(order.get("statusReason").asText()).contains("card_declined");
            await().atMost(Duration.ofSeconds(10)).until(() ->
                    find(bob.get("/api/inventory/products").body(), "ACME-MUG").get("available").asInt() == before);
        } finally {
            admin.put("/api/payments/admin/provider", provider(0, 0, 0, 1));
        }
    }

    @Test
    @Order(3)
    void frozenMerchantAccountRefundsThePaymentAndReleasesStock() {
        // make sure the merchant account exists, then freeze it
        String warmup = alice.post("/api/orders", Api.order("globex", "GLOBEX-MOUSE", 1, 4_900), Map.of()).body().get("id").asText();
        assertThat(awaitFinal(alice, warmup).get("status").asText()).isEqualTo("CONFIRMED");
        assertThat(admin.post("/api/ledger/accounts/merchant:globex:USD/freeze", null, Map.of()).status()).isEqualTo(200);
        try {
            String id = alice.post("/api/orders", Api.order("globex", "GLOBEX-MOUSE", 1, 4_900), Map.of()).body().get("id").asText();
            JsonNode order = awaitFinal(alice, id);
            assertThat(order.get("status").asText()).isEqualTo("CANCELLED");
            assertThat(order.get("statusReason").asText()).contains("MERCHANT_ACCOUNT_FROZEN");
            List<String> actions = new ArrayList<>();
            order.get("sagas").get(0).get("timeline").forEach(t -> actions.add(t.get("step").asText() + ":" + t.get("action").asText()));
            assertThat(actions).contains("CHARGE_PAYMENT:COMPENSATE_SENT", "RESERVE_STOCK:COMPENSATE_SENT");
            JsonNode payment = admin.get("/api/payments?orderId=" + id).body().get(0);
            assertThat(payment.get("status").asText()).isEqualTo("REFUNDED");
        } finally {
            admin.post("/api/ledger/accounts/merchant:globex:USD/unfreeze", null, Map.of());
        }
    }

    @Test
    @Order(4)
    void customerRefundRunsTheRefundSaga() {
        String id = bob.post("/api/orders", Api.order("acme", "ACME-KETTLE", 1, 6_450), Map.of()).body().get("id").asText();
        assertThat(awaitFinal(bob, id).get("status").asText()).isEqualTo("CONFIRMED");
        assertThat(alice.post("/api/orders/" + id + "/refund", null, Map.of()).status()).as("not alice's order").isEqualTo(404);
        assertThat(bob.post("/api/orders/" + id + "/refund", null, Map.of()).status()).isEqualTo(202);
        await().atMost(Duration.ofSeconds(60)).until(() -> "REFUNDED".equals(bob.get("/api/orders/" + id).body().get("status").asText()));
        JsonNode entries = admin.get("/api/ledger/entries?orderId=" + id).body();
        assertThat(entries).extracting(e -> e.get("kind").asText()).containsExactly("CAPTURE", "REFUND");
    }

    @Test
    @Order(5)
    void poisonMessageLandsInTheDlqAndIsVisibleToOperators() {
        String key = "poison-" + UUID.randomUUID();
        KafkaTestSupport.send(Containers.redpanda().getBootstrapServers(), Topics.LEDGER_COMMANDS, key, "{definitely not json", Map.of());
        await().atMost(Duration.ofSeconds(30)).until(() -> {
            JsonNode dlq = admin.get("/api/admin/ledger/dlq").body();
            for (JsonNode item : dlq.get("items")) {
                if (key.equals(item.get("key").asText())) {
                    return true;
                }
            }
            return false;
        });
        assertThat(alice.get("/api/admin/ledger/dlq").status()).isEqualTo(403);
    }

    @Test
    @Order(6)
    void reconciliationProvesEverythingSoFarIsConsistent() {
        JsonNode report = admin.post("/api/ledger/reconciliation/runs", null, Map.of()).body();
        assertThat(report.get("discrepancies")).as(report.toString()).isEmpty();
        assertThat(report.get("status").asText()).isEqualTo("OK");
    }

    /**
     * NFR chaos run: N orders under concurrency while the provider misbehaves AND payment-service and ledger-service are
     * killed with kill -9 and restarted mid-run. Then: every order is final, reconciliation is clean.
     */
    @Test
    @Order(7)
    void chaosUnderLoadLosesNothingAndChargesNothingTwice() throws Exception {
        int orders = Integer.getInteger("ledgerflow.e2e.orders", 200);
        admin.put("/api/payments/admin/provider", Map.of("failurePercent", 10, "timeoutPercent", 10, "asyncPercent", 30,
                "duplicateWebhooks", 1, "latencyMs", 20, "asyncDelayMs", 1_500));
        Instant start = Instant.now();
        ConcurrentLinkedQueue<String> ids = new ConcurrentLinkedQueue<>();
        ExecutorService pool = Executors.newFixedThreadPool(16);
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < orders; i++) {
            Api who = i % 2 == 0 ? alice : bob;
            String sku = i % 3 == 0 ? "GLOBEX-KEYBOARD" : "ACME-MUG";
            String merchant = sku.startsWith("GLOBEX") ? "globex" : "acme";
            long price = sku.startsWith("GLOBEX") ? 12_900 : 1_200;
            String key = UUID.randomUUID().toString();
            futures.add(pool.submit(() -> {
                // a real client retries with the same Idempotency-Key if the gateway or a service is briefly down
                for (int attempt = 0; attempt < 20; attempt++) {
                    try {
                        Api.Response r = who.post("/api/orders", Api.order(merchant, sku, 1, price), Map.of("Idempotency-Key", key));
                        if (r.status() == 202 || r.status() == 200) {
                            ids.add(r.body().get("id").asText());
                            return null;
                        }
                    } catch (RuntimeException e) {
                        // connection refused while order-service restarts: retry
                    }
                    Thread.sleep(500);
                }
                throw new IllegalStateException("order could not be placed");
            }));
        }
        // chaos: kill -9 the payment service, then the ledger service, while orders are flowing
        Thread.sleep(3_000);
        stack.kill("payment-service");
        Thread.sleep(5_000);
        stack.start("payment-service");
        stack.kill("ledger-service");
        Thread.sleep(5_000);
        stack.start("ledger-service");
        for (Future<?> f : futures) {
            f.get(5, TimeUnit.MINUTES);
        }
        pool.shutdown();
        Instant placedAll = Instant.now();
        admin.put("/api/payments/admin/provider", provider(0, 0, 0, 1));

        // 0 lost orders: every single one reaches a final state
        var ordersDb = stack.db("orders");
        await().atMost(Duration.ofMinutes(6)).pollInterval(Duration.ofSeconds(2)).until(() -> ordersDb.queryForObject(
                "SELECT count(*) FROM orders WHERE status IN ('PENDING','STOCK_RESERVED','PAID')", Integer.class) == 0);
        Instant finished = Instant.now();

        Map<String, Object> results = new LinkedHashMap<>();
        results.put("orders", orders);
        results.put("placedSeconds", Duration.between(start, placedAll).toMillis() / 1000.0);
        results.put("allFinalSeconds", Duration.between(start, finished).toMillis() / 1000.0);
        results.put("byStatus", ordersDb.queryForMap("""
                SELECT count(*) FILTER (WHERE status = 'CONFIRMED') AS confirmed,
                       count(*) FILTER (WHERE status = 'CANCELLED') AS cancelled FROM orders WHERE id = ANY(?::uuid[])""",
                (Object) ids.toArray(String[]::new)));
        results.put("sagaMillis", ordersDb.queryForMap("""
                SELECT round(percentile_cont(0.50) WITHIN GROUP (ORDER BY ms)) AS p50,
                       round(percentile_cont(0.95) WITHIN GROUP (ORDER BY ms)) AS p95,
                       round(percentile_cont(0.99) WITHIN GROUP (ORDER BY ms)) AS p99, max(ms) AS max
                FROM (SELECT EXTRACT(EPOCH FROM (completed_at - created_at)) * 1000 AS ms FROM saga_instance
                      WHERE saga_type = 'ORDER_FULFILLMENT' AND aggregate_id = ANY(?)) t""", (Object) ids.toArray(String[]::new)));
        results.put("sagaRetries", ordersDb.queryForObject("SELECT count(*) FROM saga_step_log WHERE action = 'RETRY'", Integer.class));
        var paymentsDb = stack.db("payments");
        results.put("doubleCharges", paymentsDb.queryForObject("""
                SELECT count(*) FROM (SELECT order_ref FROM provider_charge WHERE status = 'SUCCEEDED' GROUP BY order_ref HAVING count(*) > 1) d""",
                Integer.class));
        results.put("providerTimeoutsSurvived", paymentsDb.queryForObject("SELECT count(*) FROM provider_charge", Integer.class));

        JsonNode report = admin.post("/api/ledger/reconciliation/runs", null, Map.of()).body();
        results.put("reconciliationStatus", report.get("status").asText());
        results.put("discrepancies", report.get("discrepancies").size());
        results.put("trialBalance", report.get("summary").get("trialBalance"));
        writeResults("chaos.json", results);
        System.out.println("CHAOS RESULTS " + Api.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(results));

        assertThat(ids).hasSize(orders);
        assertThat((Integer) results.get("doubleCharges")).isZero();
        assertThat(report.get("discrepancies")).as(report.toString()).isEmpty();
        assertThat(report.get("status").asText()).isEqualTo("OK");
    }

    /** Latency without queueing: one order at a time, so the numbers show the cost of the saga itself. */
    @Test
    @Order(8)
    void latencyAtLowLoad() throws Exception {
        admin.put("/api/payments/admin/provider", provider(0, 0, 0, 0));
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            String id = alice.post("/api/orders", Api.order("acme", "ACME-MUG", 1, 1_200), Map.of()).body().get("id").asText();
            awaitFinal(alice, id);
            ids.add(id);
        }
        var ordersDb = stack.db("orders");
        Map<String, Object> results = new LinkedHashMap<>(ordersDb.queryForMap("""
                SELECT round(percentile_cont(0.50) WITHIN GROUP (ORDER BY ms)) AS "sagaMillisP50",
                       round(percentile_cont(0.95) WITHIN GROUP (ORDER BY ms)) AS "sagaMillisP95",
                       round(min(ms)) AS "sagaMillisMin"
                FROM (SELECT EXTRACT(EPOCH FROM (completed_at - created_at)) * 1000 AS ms FROM saga_instance
                      WHERE saga_type = 'ORDER_FULFILLMENT' AND aggregate_id = ANY(?)) t""", (Object) ids.toArray(String[]::new)));
        results.put("orders", ids.size());
        results.put("mode", "sequential, one order in flight");
        writeResults("latency.json", results);
        System.out.println("LATENCY RESULTS " + Api.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(results));
    }

    /** Throughput run with a well-behaved provider (no chaos): orders/s and saga latency percentiles. */
    @Test
    @Order(9)
    void throughputBaseline() throws Exception {
        int orders = Integer.getInteger("ledgerflow.e2e.orders", 200) * 2;
        admin.put("/api/payments/admin/provider", provider(0, 0, 0, 0));
        ConcurrentLinkedQueue<String> ids = new ConcurrentLinkedQueue<>();
        ExecutorService pool = Executors.newFixedThreadPool(32);
        Instant start = Instant.now();
        List<Future<?>> futures = new ArrayList<>();
        String[][] catalog = {{"ACME-MUG", "1200"}, {"ACME-COFFEE-1KG", "2499"}, {"ACME-KETTLE", "6450"}, {"ACME-GRINDER", "8900"}};
        ConcurrentLinkedQueue<Long> placeMillis = new ConcurrentLinkedQueue<>();
        for (int i = 0; i < orders; i++) {
            Api who = i % 2 == 0 ? alice : bob;
            String[] item = catalog[i % catalog.length];
            futures.add(pool.submit(() -> {
                long t = System.nanoTime();
                ids.add(who.post("/api/orders", Api.order("acme", item[0], 1, Long.parseLong(item[1])), Map.of()).body().get("id").asText());
                placeMillis.add(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t));
            }));
        }
        for (Future<?> f : futures) {
            f.get(5, TimeUnit.MINUTES);
        }
        pool.shutdown();
        var ordersDb = stack.db("orders");
        await().atMost(Duration.ofMinutes(5)).pollInterval(Duration.ofMillis(500)).until(() -> ordersDb.queryForObject(
                "SELECT count(*) FROM orders WHERE status = 'CONFIRMED' AND id = ANY(?::uuid[])", Integer.class,
                (Object) ids.toArray(String[]::new)) == orders);
        Map<String, Object> window = ordersDb.queryForMap("""
                SELECT EXTRACT(EPOCH FROM (max(s.completed_at) - min(s.created_at))) AS seconds,
                       round(percentile_cont(0.50) WITHIN GROUP (ORDER BY EXTRACT(EPOCH FROM (s.completed_at - s.created_at)) * 1000)) AS p50,
                       round(percentile_cont(0.95) WITHIN GROUP (ORDER BY EXTRACT(EPOCH FROM (s.completed_at - s.created_at)) * 1000)) AS p95,
                       round(percentile_cont(0.99) WITHIN GROUP (ORDER BY EXTRACT(EPOCH FROM (s.completed_at - s.created_at)) * 1000)) AS p99
                FROM saga_instance s WHERE s.saga_type = 'ORDER_FULFILLMENT' AND s.aggregate_id = ANY(?)""",
                (Object) ids.toArray(String[]::new));
        double seconds = ((Number) window.get("seconds")).doubleValue();
        Map<String, Object> results = new LinkedHashMap<>();
        results.put("orders", orders);
        results.put("clientConcurrency", 32);
        results.put("wallSeconds", Duration.between(start, Instant.now()).toMillis() / 1000.0);
        results.put("ordersPerSecondEndToEnd", Math.round(orders / seconds * 10) / 10.0);
        results.put("sagaMillisP50", window.get("p50"));
        results.put("sagaMillisP95", window.get("p95"));
        results.put("sagaMillisP99", window.get("p99"));
        List<Long> sorted = placeMillis.stream().sorted().toList();
        results.put("placeOrderHttpMillisP50", sorted.get(sorted.size() / 2));
        results.put("placeOrderHttpMillisP95", sorted.get((int) (sorted.size() * 0.95)));
        results.put("stepMillis", ordersDb.queryForList("""
                SELECT step_name AS step,
                       round(percentile_cont(0.50) WITHIN GROUP (ORDER BY ms)) AS p50,
                       round(percentile_cont(0.95) WITHIN GROUP (ORDER BY ms)) AS p95
                FROM (SELECT l.saga_id, l.step_name,
                             EXTRACT(EPOCH FROM (max(l.created_at) FILTER (WHERE l.action = 'SUCCEEDED')
                                               - min(l.created_at) FILTER (WHERE l.action = 'COMMAND_SENT'))) * 1000 AS ms
                      FROM saga_step_log l JOIN saga_instance s ON s.id = l.saga_id
                      WHERE s.saga_type = 'ORDER_FULFILLMENT' AND s.aggregate_id = ANY(?)
                      GROUP BY l.saga_id, l.step_name) t
                WHERE ms IS NOT NULL GROUP BY step_name ORDER BY p50 DESC""", (Object) ids.toArray(String[]::new)));
        writeResults("throughput.json", results);
        System.out.println("THROUGHPUT RESULTS " + Api.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(results));
        assertThat(admin.post("/api/ledger/reconciliation/runs", null, Map.of()).body().get("status").asText()).isEqualTo("OK");
    }

    private static JsonNode awaitFinal(Api api, String orderId) {
        return await().atMost(Duration.ofSeconds(90)).pollInterval(Duration.ofMillis(300)).until(() -> api.get("/api/orders/" + orderId).body(),
                o -> List.of("CONFIRMED", "CANCELLED", "REFUNDED").contains(o.path("status").asText()));
    }

    private static JsonNode find(JsonNode products, String sku) {
        for (JsonNode p : products) {
            if (sku.equals(p.get("sku").asText())) {
                return p;
            }
        }
        throw new IllegalStateException("no product " + sku);
    }

    private static boolean mailboxContains(String text) throws Exception {
        java.net.http.HttpResponse<String> r = java.net.http.HttpClient.newHttpClient().send(java.net.http.HttpRequest.newBuilder(
                java.net.URI.create(stack.mailpitApi() + "/api/v1/messages?limit=200")).build(), java.net.http.HttpResponse.BodyHandlers.ofString());
        return r.body().contains(text);
    }

    private static Map<String, Object> provider(int failure, int timeout, int async, int duplicates) {
        return Map.of("failurePercent", failure, "timeoutPercent", timeout, "asyncPercent", async,
                "duplicateWebhooks", duplicates, "latencyMs", 10, "asyncDelayMs", 1_000);
    }

    private static void writeResults(String file, Map<String, Object> results) throws Exception {
        File dir = new File(System.getProperty("ledgerflow.e2e.results", "build/e2e-results"));
        Files.createDirectories(dir.toPath());
        results.put("measuredAt", Instant.now().toString());
        Files.writeString(new File(dir, file).toPath(), Api.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(results));
    }
}
