package com.ledgerflow.payment;

import com.ledgerflow.events.EventEnvelope;
import com.ledgerflow.events.EventJson;
import com.ledgerflow.events.Topics;
import com.ledgerflow.payment.provider.MockPaymentProvider;
import com.ledgerflow.payment.provider.ProviderSettings;
import com.ledgerflow.testsupport.Containers;
import com.ledgerflow.testsupport.FreePorts;
import com.ledgerflow.testsupport.KafkaTestSupport;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Real HTTP port (the mock provider delivers webhooks over HTTP to this very service), real Postgres + Redpanda.
 * One shared context for every payment test class.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT, properties = {
        "ledgerflow.consumer.retry-delays=200ms,400ms,600ms",
        "ledgerflow.provider.webhook-poll=PT0.2S",
        "ledgerflow.payment.reconcile-interval=PT1H",
        "ledgerflow.payment.reconcile-processing-after=PT0S"
})
public abstract class PaymentTestBase {

    protected static final int PORT = FreePorts.next();
    protected static final HttpClient HTTP = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        Containers.registerDatabase(registry, "payments");
        Containers.registerKafka(registry);
        registry.add("server.port", () -> PORT);
        registry.add("ledgerflow.provider.webhook-url", () -> "http://localhost:" + PORT + "/webhooks/provider");
    }

    @Autowired protected MockPaymentProvider provider;
    @Autowired protected JdbcTemplate jdbc;

    protected KafkaConsumer<String, String> replies;

    @BeforeEach
    void resetProvider() {
        provider.update(ProviderSettings.reliable());
        replies = KafkaTestSupport.consumer(bootstrap(), List.of(Topics.PAYMENT_EVENTS));
    }

    @AfterEach
    void closeConsumer() {
        provider.update(ProviderSettings.reliable());
        replies.close();
    }

    protected static String bootstrap() {
        return Containers.redpanda().getBootstrapServers();
    }

    protected static String base() {
        return "http://localhost:" + PORT;
    }

    protected void sendCommand(String type, UUID order, Object payload) {
        sendCommand(type, order, payload, UUID.randomUUID());
    }

    protected void sendCommand(String type, UUID order, Object payload, UUID saga) {
        String json = EventJson.write(new EventEnvelope(UUID.randomUUID(), type, 1, "Order", order.toString(), 0,
                Instant.now(), saga.toString(), null, EventJson.mapper().valueToTree(payload)));
        KafkaTestSupport.send(bootstrap(), Topics.PAYMENT_COMMANDS, order.toString(), json, Map.of());
    }

    protected List<EventEnvelope> awaitReplies(UUID order, int count, Duration timeout) {
        return KafkaTestSupport.await(replies, r -> r.key().equals(order.toString()), count, timeout).stream()
                .map(ConsumerRecord::value).map(EventJson::readEnvelope).toList();
    }

    protected long providerCharges(UUID order) {
        Long n = jdbc.queryForObject("SELECT count(*) FROM provider_charge WHERE order_ref = ?", Long.class, order.toString());
        return n == null ? 0 : n;
    }

    protected long providerRefunds(UUID order) {
        Long n = jdbc.queryForObject("""
                SELECT count(*) FROM provider_refund r JOIN provider_charge c ON c.id = r.charge_id WHERE c.order_ref = ?""",
                Long.class, order.toString());
        return n == null ? 0 : n;
    }
}
