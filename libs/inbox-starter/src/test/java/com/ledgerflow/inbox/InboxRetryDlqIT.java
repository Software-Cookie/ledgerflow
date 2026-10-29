package com.ledgerflow.inbox;

import com.fasterxml.jackson.databind.JsonNode;
import com.ledgerflow.events.EventEnvelope;
import com.ledgerflow.events.EventHeaders;
import com.ledgerflow.events.EventJson;
import com.ledgerflow.events.Topics;
import com.ledgerflow.events.messages.InventoryMessages.StockReserved;
import com.ledgerflow.inbox.testapp.InboxTestApplication;
import com.ledgerflow.inbox.testapp.InboxTestApplication.ReservationHandler;
import com.ledgerflow.testsupport.Containers;
import com.ledgerflow.testsupport.KafkaTestSupport;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = InboxTestApplication.class)
@AutoConfigureMockMvc
class InboxRetryDlqIT {

    private static final String CONSUMER = "inbox-test";

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        Containers.registerDatabase(registry, "inbox");
        Containers.registerKafka(registry);
    }

    @BeforeAll
    static void topics() {
        KafkaTestSupport.createTopics(Containers.redpanda().getBootstrapServers(), List.of(Topics.INVENTORY_EVENTS), 3);
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @Autowired DeadLetterStore deadLetters;
    @Autowired MeterRegistry meters;

    @Test
    void duplicateDeliveryIsAppliedExactlyOnce() {
        UUID order = UUID.randomUUID();
        String event = envelope(order);
        send(order, event);
        send(order, event); // the relay crashed after publishing and published again

        await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(count("SELECT count(*) FROM processed_event WHERE consumer = ?", CONSUMER)).isPositive());
        await().pollDelay(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(sideEffects(order)).isEqualTo(1));
        assertThat(meters.get("ledgerflow.consumer.duplicates").tag("consumer", CONSUMER).counter().count()).isGreaterThanOrEqualTo(1);
    }

    @Test
    void transientFailureIsRetriedThroughRetryTopicsAndAppliedOnce() {
        UUID order = UUID.randomUUID();
        ReservationHandler.FAILURES_LEFT.put(order, new AtomicInteger(2)); // fails on main and on retry.1
        try (KafkaConsumer<String, String> retries = KafkaTestSupport.consumer(Containers.redpanda().getBootstrapServers(),
                List.of(Topics.retry(CONSUMER, 1), Topics.retry(CONSUMER, 2)))) {
            send(order, envelope(order));

            await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertThat(sideEffects(order)).isEqualTo(1));
            List<ConsumerRecord<String, String>> forwarded = KafkaTestSupport.await(retries,
                    r -> r.key().equals(order.toString()), 2, Duration.ofSeconds(10));
            assertThat(forwarded).extracting(ConsumerRecord::topic)
                    .containsExactly(Topics.retry(CONSUMER, 1), Topics.retry(CONSUMER, 2));
            assertThat(KafkaTestSupport.header(forwarded.get(0), EventHeaders.ORIGINAL_TOPIC)).isEqualTo(Topics.INVENTORY_EVENTS);
            assertThat(KafkaTestSupport.header(forwarded.get(1), EventHeaders.LAST_ERROR)).contains("transient failure");
        }
        // the failed attempts rolled back their side effect AND their inbox row
        assertThat(deadLetters.list(true, 100)).noneMatch(d -> order.toString().equals(d.key()));
    }

    @Test
    void permanentFailureEndsInDlqAndCanBeReplayedAfterTheFix() throws Exception {
        UUID order = UUID.randomUUID();
        ReservationHandler.POISON.add(order);
        send(order, envelope(order));

        DeadLetterStore.DeadLetter dl = await().atMost(Duration.ofSeconds(40)).until(
                () -> deadLetters.list(false, 100).stream().filter(d -> order.toString().equals(d.key())).findFirst(),
                java.util.Optional::isPresent).orElseThrow();
        assertThat(dl.attempts()).isEqualTo(4); // main + 3 retry levels
        assertThat(dl.originalTopic()).isEqualTo(Topics.INVENTORY_EVENTS);
        assertThat(dl.error()).contains("permanently broken");
        assertThat(sideEffects(order)).isZero();

        mvc.perform(get("/admin/dlq")).andExpect(status().isOk()).andExpect(jsonPath("$.open").isNumber());

        // operator fixes the root cause, then replays
        ReservationHandler.POISON.remove(order);
        mvc.perform(post("/admin/dlq/" + dl.id() + "/replay")).andExpect(status().isOk())
                .andExpect(jsonPath("$.replayCount").value(1));
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(sideEffects(order)).isEqualTo(1));

        mvc.perform(post("/admin/dlq/999999/replay")).andExpect(status().isNotFound());
    }

    @Test
    void malformedMessageSkipsRetriesAndGoesStraightToDlq() {
        String key = "malformed-" + UUID.randomUUID();
        KafkaTestSupport.send(Containers.redpanda().getBootstrapServers(), Topics.INVENTORY_EVENTS, key, "{not json", Map.of());

        DeadLetterStore.DeadLetter dl = await().atMost(Duration.ofSeconds(20)).until(
                () -> deadLetters.list(false, 100).stream().filter(d -> key.equals(d.key())).findFirst(),
                java.util.Optional::isPresent).orElseThrow();
        assertThat(dl.attempts()).isEqualTo(1);
        assertThat(dl.error()).contains("Malformed");
    }

    @Test
    void unknownEventTypesAreIgnoredNotDeadLettered() {
        UUID order = UUID.randomUUID();
        JsonNode payload = EventJson.mapper().createObjectNode().put("orderId", order.toString());
        EventEnvelope env = new EventEnvelope(UUID.randomUUID(), "SomethingNewFromTheFuture", 1, "Order",
                order.toString(), 1, Instant.now(), null, null, payload);
        send(order, EventJson.write(env));
        UUID marker = UUID.randomUUID();
        send(marker, envelope(marker)); // processed after the unknown one on the same consumer
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(sideEffects(marker)).isEqualTo(1));
        assertThat(deadLetters.list(true, 200)).noneMatch(d -> order.toString().equals(d.key()));
    }

    private String envelope(UUID order) {
        StockReserved payload = new StockReserved(UUID.randomUUID(), order, Instant.parse("2026-01-01T00:00:00Z"));
        return EventJson.write(new EventEnvelope(UUID.randomUUID(), "StockReserved", 1, "Order", order.toString(), 2,
                Instant.now(), order.toString(), null, EventJson.mapper().valueToTree(payload)));
    }

    private void send(UUID key, String value) {
        KafkaTestSupport.send(Containers.redpanda().getBootstrapServers(), Topics.INVENTORY_EVENTS, key.toString(), value,
                Map.of(EventHeaders.EVENT_TYPE, "StockReserved"));
    }

    private long sideEffects(UUID order) {
        return count("SELECT count(*) FROM side_effect WHERE order_id = ?", order);
    }

    private long count(String sql, Object... args) {
        Long n = jdbc.queryForObject(sql, Long.class, args);
        return n == null ? 0 : n;
    }
}
