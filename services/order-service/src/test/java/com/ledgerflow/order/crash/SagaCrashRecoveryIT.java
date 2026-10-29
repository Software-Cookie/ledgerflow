package com.ledgerflow.order.crash;

import com.ledgerflow.events.Topics;
import com.ledgerflow.order.saga.SagaOrchestrator;
import com.ledgerflow.testsupport.Containers;
import com.ledgerflow.testsupport.FreePorts;
import com.ledgerflow.testsupport.JvmProcess;
import com.ledgerflow.testsupport.KafkaTestSupport;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/**
 * "Resumes correctly after crash/restart", proven by really killing the JVM.
 *
 * <p>order-service runs in a child JVM. {@code Runtime.halt()} (crash points) and {@code destroyForcibly()}
 * (kill -9) give it no chance to clean up: no shutdown hooks, no transaction completion, no Kafka offset commit.</p>
 */
class SagaCrashRecoveryIT {

    private static final String MAIN = "com.ledgerflow.order.OrderServiceApplication";
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private static final String ORDER = """
            {"merchantId":"acme","currency":"USD","items":[{"sku":"ACME-MUG","quantity":1,"unitPriceMinor":1200}]}""";

    @BeforeAll
    static void topics() {
        KafkaTestSupport.createTopics(Containers.redpanda().getBootstrapServers(), Topics.ALL, 6);
    }

    @Test
    void crashAfterCommitBeforePublishResumesOnRestart() throws Exception {
        Db db = new Db();
        int port = FreePorts.next();
        try (JvmProcess first = start(db, port, SagaOrchestrator.CRASH_START_AFTER_COMMIT, false)) {
            assertThatThrownBy(() -> placeOrder(port)).isInstanceOf(IOException.class); // the JVM died mid-request
            assertThat(first.awaitExit(Duration.ofSeconds(30))).isEqualTo(137);
        }
        // the transaction committed: order + saga + unsent ReserveStock are durable
        assertThat(db.jdbc.queryForObject("SELECT status FROM orders", String.class)).isEqualTo("PENDING");
        assertThat(db.jdbc.queryForObject("SELECT count(*) FROM outbox_event WHERE event_type = 'ReserveStock' AND sent_at IS NULL", Integer.class)).isEqualTo(1);

        try (FakeParticipants participants = new FakeParticipants(Containers.redpanda().getBootstrapServers(), 0);
             JvmProcess second = start(db, port, "", true)) {
            await().atMost(Duration.ofSeconds(120)).until(() -> "CONFIRMED".equals(db.jdbc.queryForObject("SELECT status FROM orders", String.class)));
            assertThat(db.jdbc.queryForObject("SELECT state FROM saga_instance", String.class)).isEqualTo("COMPLETED");
            assertThat(participants.received("ChargePayment")).isGreaterThanOrEqualTo(1);
            assertThat(second.isAlive()).isTrue();
        }
    }

    @Test
    void crashWhileHandlingAReplyLosesNothingBecauseTheReplyIsRedelivered() throws Exception {
        Db db = new Db();
        int port = FreePorts.next();
        try (FakeParticipants participants = new FakeParticipants(Containers.redpanda().getBootstrapServers(), 0)) {
            try (JvmProcess first = start(db, port, SagaOrchestrator.CRASH_REPLY_BEFORE_COMMIT, true)) {
                assertThat(placeOrder(port)).isEqualTo(202);
                // relay publishes ReserveStock -> fake inventory answers -> JVM halts before committing the transition
                assertThat(first.awaitExit(Duration.ofSeconds(60))).isEqualTo(137);
            }
            assertThat(db.jdbc.queryForObject("SELECT step_name FROM saga_instance", String.class)).isEqualTo("RESERVE_STOCK");
            assertThat(db.jdbc.queryForObject("SELECT status FROM orders", String.class)).isEqualTo("PENDING");
            assertThat(db.jdbc.queryForObject("SELECT count(*) FROM processed_event", Integer.class)).isZero();

            try (JvmProcess second = start(db, port, "", true)) {
                // the uncommitted Kafka offset makes the broker redeliver StockReserved to the new JVM
                await().atMost(Duration.ofSeconds(120)).until(() -> "CONFIRMED".equals(db.jdbc.queryForObject("SELECT status FROM orders", String.class)));
                assertThat(second.isAlive()).isTrue();
            }
        }
    }

    @Test
    void killMinusNineUnderLoadThenRestartCompletesEveryOrder() throws Exception {
        Db db = new Db();
        int port = FreePorts.next();
        int orders = 30;
        try (FakeParticipants participants = new FakeParticipants(Containers.redpanda().getBootstrapServers(), 150)) {
            try (JvmProcess first = start(db, port, "", true)) {
                for (int i = 0; i < orders; i++) {
                    assertThat(placeOrder(port)).isEqualTo(202);
                }
                await().atMost(Duration.ofSeconds(90)).until(() ->
                        db.jdbc.queryForObject("SELECT count(*) FROM orders WHERE status <> 'PENDING'", Integer.class) > 0);
                first.kill(); // kill -9 while sagas are in every possible step
            }
            Integer unfinished = db.jdbc.queryForObject("SELECT count(*) FROM saga_instance WHERE state = 'RUNNING'", Integer.class);
            System.out.println("Sagas still running at the moment of kill -9: " + unfinished + "/" + orders);

            try (JvmProcess second = start(db, port, "", true)) {
                await().atMost(Duration.ofSeconds(180)).until(() ->
                        db.jdbc.queryForObject("SELECT count(*) FROM orders WHERE status = 'CONFIRMED'", Integer.class) == orders);
            }
        }
        assertThat(db.jdbc.queryForObject("SELECT count(*) FROM saga_instance WHERE state = 'COMPLETED'", Integer.class)).isEqualTo(orders);
        // every status change is in the outbox exactly once per version (no duplicated or skipped transitions)
        assertThat(db.jdbc.queryForObject("""
                SELECT count(*) FROM (SELECT aggregate_id, aggregate_version, count(*) c FROM outbox_event
                                      WHERE event_type = 'OrderStatusChanged' GROUP BY 1, 2 HAVING count(*) > 1) d""", Integer.class)).isZero();
        assertThat(db.jdbc.queryForObject("SELECT count(*) FROM outbox_event WHERE event_type = 'OrderStatusChanged'", Integer.class))
                .isEqualTo(orders * 4);
    }

    private static JvmProcess start(Db db, int port, String crashPoints, boolean relay) {
        Map<String, String> props = new HashMap<>();
        props.put("spring.datasource.url", db.url);
        props.put("spring.datasource.username", Containers.postgres().getUsername());
        props.put("spring.datasource.password", Containers.postgres().getPassword());
        props.put("spring.kafka.bootstrap-servers", Containers.redpanda().getBootstrapServers());
        props.put("server.port", Integer.toString(port));
        props.put("ledgerflow.outbox.relay.enabled", Boolean.toString(relay));
        props.put("ledgerflow.crash-points", crashPoints);
        props.put("ledgerflow.saga.reserve-timeout", "PT5S");
        props.put("ledgerflow.saga.charge-timeout", "PT5S");
        props.put("ledgerflow.saga.ledger-timeout", "PT5S");
        props.put("logging.level.org.apache.kafka", "error");
        return JvmProcess.ofMainClass("order-service", MAIN, props).start()
                .awaitLog("Started OrderServiceApplication", Duration.ofSeconds(90));
    }

    private static int placeOrder(int port) throws IOException, InterruptedException {
        return HTTP.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/orders"))
                .timeout(Duration.ofSeconds(20))
                .header("Content-Type", "application/json").header("X-Customer-Id", "crash-" + UUID.randomUUID())
                .POST(HttpRequest.BodyPublishers.ofString(ORDER)).build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private static final class Db {
        final String url = Containers.newDatabase("orders_crash");
        final JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(url, Containers.postgres().getUsername(),
                Containers.postgres().getPassword()));
    }
}
