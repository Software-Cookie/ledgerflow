package com.ledgerflow.e2e;

import com.ledgerflow.events.Topics;
import com.ledgerflow.testsupport.Containers;
import com.ledgerflow.testsupport.FreePorts;
import com.ledgerflow.testsupport.JvmProcess;
import com.ledgerflow.testsupport.KafkaTestSupport;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import java.io.File;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * The whole system on one machine: Postgres, Redpanda (+ Schema Registry), Redis and Mailpit in containers, and the
 * seven services as separate JVMs started from their real boot jars - the same artefacts that ship in the images.
 */
final class LedgerFlowStack implements AutoCloseable {

    record Service(String name, String mainLog, int port, String db, Map<String, String> extra) {
    }

    private final File root = new File(System.getProperty("ledgerflow.e2e.root", ".."));
    private final Map<String, Service> services = new LinkedHashMap<>();
    private final Map<String, JvmProcess> running = new HashMap<>();
    private final Map<String, String> dbUrls = new HashMap<>();
    final GenericContainer<?> mailpit = new GenericContainer<>("axllent/mailpit:v1.32")
            .withExposedPorts(1025, 8025).waitingFor(Wait.forHttp("/livez").forPort(8025));

    LedgerFlowStack() {
        mailpit.start();
        KafkaTestSupport.createTopics(Containers.redpanda().getBootstrapServers(), Topics.ALL, 6);
        for (String db : List.of("orders", "inventory", "payments", "ledger", "notifications", "query")) {
            dbUrls.put(db, Containers.newDatabase("e2e_" + db));
        }
        Map<String, Integer> ports = new HashMap<>();
        for (String s : List.of("gateway", "order", "inventory", "payment", "ledger", "notification", "query")) {
            ports.put(s, FreePorts.next());
        }
        String url = "http://localhost:";
        add(new Service("order-service", "Started OrderServiceApplication", ports.get("order"), "orders", Map.of(
                "ledgerflow.saga.reserve-timeout", "PT10S",
                "ledgerflow.saga.charge-timeout", "PT15S",
                "ledgerflow.saga.ledger-timeout", "PT10S",
                "ledgerflow.saga.max-attempts", "6")));
        add(new Service("inventory-service", "Started InventoryServiceApplication", ports.get("inventory"), "inventory", Map.of()));
        add(new Service("payment-service", "Started PaymentServiceApplication", ports.get("payment"), "payments", Map.of(
                "ledgerflow.provider.webhook-url", url + ports.get("payment") + "/webhooks/provider",
                "ledgerflow.provider.latency-ms", "10")));
        add(new Service("ledger-service", "Started LedgerServiceApplication", ports.get("ledger"), "ledger", Map.of(
                "ledgerflow.ledger.reconciliation.order-service-url", url + ports.get("order"),
                "ledgerflow.ledger.reconciliation.payment-service-url", url + ports.get("payment"),
                "ledgerflow.ledger.reconciliation.interval", "PT1H",
                "ledgerflow.ledger.reconciliation.initial-delay", "PT1H",
                "ledgerflow.ledger.reconciliation.grace", "PT1S")));
        add(new Service("notification-service", "Started NotificationServiceApplication", ports.get("notification"), "notifications", Map.of(
                "spring.mail.host", mailpit.getHost(),
                "spring.mail.port", Integer.toString(mailpit.getMappedPort(1025)))));
        add(new Service("query-service", "Started QueryServiceApplication", ports.get("query"), "query", Map.of()));
        Map<String, String> gw = new HashMap<>();
        gw.put("spring.data.redis.host", Containers.redis().getHost());
        gw.put("spring.data.redis.port", Integer.toString(Containers.redis().getMappedPort(6379)));
        gw.put("ledgerflow.gateway.rate-limit.replenish-rate", "2000");
        gw.put("ledgerflow.gateway.rate-limit.burst-capacity", "4000");
        for (String s : List.of("order", "inventory", "payment", "ledger", "notification", "query")) {
            gw.put("ledgerflow.gateway.services." + s, url + ports.get(s));
        }
        add(new Service("api-gateway", "Started GatewayApplication", ports.get("gateway"), null, gw));
    }

    private void add(Service s) {
        services.put(s.name(), s);
    }

    /** Starts every service in parallel and waits until all are up. */
    LedgerFlowStack startAll() {
        List<CompletableFuture<Void>> starting = new ArrayList<>();
        for (String name : services.keySet()) {
            starting.add(CompletableFuture.runAsync(() -> start(name)));
        }
        starting.forEach(CompletableFuture::join);
        return this;
    }

    void start(String name) {
        Service s = services.get(name);
        Map<String, String> props = new HashMap<>(s.extra());
        props.put("server.port", Integer.toString(s.port()));
        props.put("spring.kafka.bootstrap-servers", Containers.redpanda().getBootstrapServers());
        props.put("ledgerflow.outbox.schema-registry.url", Containers.redpanda().getSchemaRegistryAddress());
        props.put("logging.level.org.apache.kafka", "error");
        props.put("logging.level.root", "warn");
        props.put("logging.level.com.ledgerflow", "info");
        props.put("logging.level.org.springframework.boot.StartupInfoLogger", "info");
        props.put("spring.main.banner-mode", "off");
        if (s.db() != null) {
            props.put("spring.datasource.url", dbUrls.get(s.db()));
            props.put("spring.datasource.username", Containers.postgres().getUsername());
            props.put("spring.datasource.password", Containers.postgres().getPassword());
        }
        File jar = new File(root, "services/" + name + "/build/libs/" + name + ".jar");
        if (!jar.isFile()) {
            throw new IllegalStateException("Missing " + jar + " - run ./gradlew :e2e:e2eTest (it builds the jars)");
        }
        JvmProcess p = JvmProcess.ofJar(name, jar, props).start().awaitLog(s.mainLog(), Duration.ofSeconds(150));
        synchronized (running) {
            running.put(name, p);
        }
    }

    /** kill -9: no graceful shutdown, no offset commit, no transaction completion. */
    void kill(String name) {
        JvmProcess p;
        synchronized (running) {
            p = running.remove(name);
        }
        if (p != null) {
            p.kill();
        }
    }

    String gatewayUrl() {
        return "http://localhost:" + services.get("api-gateway").port();
    }

    String mailpitApi() {
        return "http://" + mailpit.getHost() + ":" + mailpit.getMappedPort(8025);
    }

    JdbcTemplate db(String name) {
        return new JdbcTemplate(new DriverManagerDataSource(dbUrls.get(name), Containers.postgres().getUsername(),
                Containers.postgres().getPassword()));
    }

    @Override
    public void close() {
        synchronized (running) {
            running.values().forEach(JvmProcess::kill);
            running.clear();
        }
        mailpit.stop();
    }
}
