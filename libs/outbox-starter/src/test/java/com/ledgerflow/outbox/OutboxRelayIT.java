package com.ledgerflow.outbox;

import com.ledgerflow.events.EventEnvelope;
import com.ledgerflow.events.EventHeaders;
import com.ledgerflow.events.EventJson;
import com.ledgerflow.events.MalformedEventException;
import com.ledgerflow.events.Topics;
import com.ledgerflow.events.messages.InventoryMessages.StockReleased;
import com.ledgerflow.events.messages.PaymentMessages.ChargePayment;
import com.ledgerflow.observability.CrashPoints;
import com.ledgerflow.outbox.testapp.OutboxTestApplication;
import com.ledgerflow.outbox.testapp.OutboxTestApplication.WidgetService;
import com.ledgerflow.testsupport.Containers;
import com.ledgerflow.testsupport.KafkaTestSupport;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(classes = OutboxTestApplication.class)
class OutboxRelayIT {

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        Containers.registerDatabase(registry, "outbox");
        Containers.registerKafka(registry);
    }

    @Autowired WidgetService widgets;
    @Autowired OutboxRelay relay;
    @Autowired OutboxPublisher publisher;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager txManager;

    private KafkaConsumer<String, String> consumer;

    @BeforeEach
    void setUp() {
        drainOutbox();
        consumer = KafkaTestSupport.consumer(Containers.redpanda().getBootstrapServers(), List.of(Topics.INVENTORY_EVENTS));
    }

    @AfterEach
    void tearDown() {
        CrashPoints.reset();
        consumer.close();
    }

    @Test
    void publishOutsideATransactionIsRejected() {
        assertThatThrownBy(() -> publisher.publish("Order", "x", 1, new StockReleased(UUID.randomUUID(), UUID.randomUUID(), true), null, null))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    @Test
    void eventCommitsAndRollsBackWithTheBusinessChange() {
        UUID committed = UUID.randomUUID();
        widgets.change(committed, 1, false);
        UUID rolledBack = UUID.randomUUID();
        assertThatThrownBy(() -> widgets.change(rolledBack, 1, true)).isInstanceOf(IllegalStateException.class);

        assertThat(count("SELECT count(*) FROM widget WHERE order_id = ?", committed)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM outbox_event WHERE aggregate_id = ?", committed.toString())).isEqualTo(1);
        // no business row, no event: they share one transaction
        assertThat(count("SELECT count(*) FROM widget WHERE order_id = ?", rolledBack)).isZero();
        assertThat(count("SELECT count(*) FROM outbox_event WHERE aggregate_id = ?", rolledBack.toString())).isZero();
    }

    @Test
    void invalidPayloadNeverReachesTheOutbox() {
        TransactionTemplate tx = new TransactionTemplate(txManager);
        assertThatThrownBy(() -> tx.executeWithoutResult(s ->
                publisher.publish("Order", "o", 1, new ChargePayment(UUID.randomUUID(), UUID.randomUUID(), "c", -5, "USD"), null, null)))
                .isInstanceOf(MalformedEventException.class);
    }

    @Test
    void crashBeforePublishLosesNothing() {
        // The service commits and then "crashes" before the relay ever runs (relay is disabled in tests).
        UUID order = UUID.randomUUID();
        UUID eventId = widgets.change(order, 1, false);
        assertThat(KafkaTestSupport.drain(consumer, Duration.ofSeconds(1))).noneMatch(r -> r.key().equals(order.toString()));

        // On restart the relay finds the unsent row and publishes it.
        assertThat(relay.relayOnce()).isEqualTo(1);
        List<ConsumerRecord<String, String>> got = awaitKey(order, 1);
        assertThat(KafkaTestSupport.header(got.get(0), EventHeaders.EVENT_ID)).isEqualTo(eventId.toString());
        assertThat(KafkaTestSupport.header(got.get(0), EventHeaders.EVENT_TYPE)).isEqualTo("StockReleased");
        EventEnvelope envelope = EventJson.readEnvelope(got.get(0).value());
        assertThat(envelope.eventId()).isEqualTo(eventId);
        assertThat(envelope.aggregateVersion()).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM outbox_event WHERE event_id = ? AND sent_at IS NOT NULL", eventId)).isEqualTo(1);
    }

    @Test
    void crashAfterPublishBeforeMarkingSentRepublishes() {
        UUID order = UUID.randomUUID();
        UUID eventId = widgets.change(order, 1, false);

        // Kafka acked, then the process died before "UPDATE outbox_event SET sent_at".
        CrashPoints.install(Set.of(OutboxRelay.CRASH_AFTER_PUBLISH), name -> {
            throw new SimulatedCrash();
        });
        assertThatThrownBy(relay::relayOnce).isInstanceOf(SimulatedCrash.class);
        CrashPoints.reset();
        assertThat(count("SELECT count(*) FROM outbox_event WHERE event_id = ? AND sent_at IS NULL", eventId)).isEqualTo(1);

        // Restart: the relay publishes again -> at-least-once. Consumers must dedupe on eventId.
        assertThat(relay.relayOnce()).isEqualTo(1);
        List<ConsumerRecord<String, String>> copies = awaitKey(order, 2);
        assertThat(copies).hasSize(2);
        assertThat(copies).allSatisfy(r -> assertThat(KafkaTestSupport.header(r, EventHeaders.EVENT_ID)).isEqualTo(eventId.toString()));
        assertThat(relay.relayOnce()).isZero();
    }

    @Test
    void eventsOfOneAggregateArriveInCommitOrderOnOnePartition() {
        List<UUID> orders = List.of(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        for (int v = 1; v <= 10; v++) {
            for (UUID o : orders) {
                widgets.change(o, v, false);
            }
        }
        while (relay.relayOnce() > 0) {
            // drain
        }
        Set<String> keys = orders.stream().map(UUID::toString).collect(Collectors.toSet());
        List<ConsumerRecord<String, String>> got = KafkaTestSupport.await(consumer, r -> keys.contains(r.key()), 40, Duration.ofSeconds(20));
        assertThat(got).hasSize(40);
        Map<String, List<ConsumerRecord<String, String>>> byKey = got.stream().collect(Collectors.groupingBy(ConsumerRecord::key));
        byKey.forEach((key, records) -> {
            assertThat(records.stream().map(ConsumerRecord::partition).distinct()).hasSize(1);
            List<Long> versions = records.stream().map(r -> EventJson.readEnvelope(r.value()).aggregateVersion()).toList();
            assertThat(versions).containsExactly(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L, 10L);
        });
    }

    @Test
    void onlyOneRelayPublishesAtATime() throws Exception {
        widgets.change(UUID.randomUUID(), 1, false);
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread other = new Thread(() -> new TransactionTemplate(txManager).executeWithoutResult(s -> {
            jdbc.queryForObject("SELECT pg_try_advisory_xact_lock(?)", Boolean.class, 7_277_274L);
            locked.countDown();
            await(release);
        }));
        other.start();
        assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
        // another replica holds the leader lock -> this one does nothing (no interleaving, no reordering)
        assertThat(relay.relayOnce()).isZero();
        release.countDown();
        other.join();
        assertThat(relay.relayOnce()).isEqualTo(1);
    }

    @Test
    void stopsAtTheFirstFailureToPreserveOrder() {
        UUID order = UUID.randomUUID();
        widgets.change(order, 1, false);
        // A row that cannot be published (illegal topic name), followed by a valid one.
        jdbc.update("""
                INSERT INTO outbox_event (event_id, aggregate_type, aggregate_id, aggregate_version, event_type,
                                          schema_version, topic, envelope)
                SELECT gen_random_uuid(), aggregate_type, aggregate_id, 2, event_type, schema_version, 'bad topic name!', envelope
                FROM outbox_event WHERE aggregate_id = ?""", order.toString());
        widgets.change(order, 3, false);

        assertThat(relay.relayOnce()).isEqualTo(1); // only the row before the failure
        Map<String, Object> bad = jdbc.queryForMap("SELECT attempts, last_error, sent_at FROM outbox_event WHERE topic = 'bad topic name!'");
        assertThat(bad.get("sent_at")).isNull();
        assertThat((Integer) bad.get("attempts")).isEqualTo(1);
        assertThat((String) bad.get("last_error")).isNotBlank();
        assertThat(count("SELECT count(*) FROM outbox_event WHERE aggregate_id = ? AND aggregate_version = 3 AND sent_at IS NULL", order.toString()))
                .as("version 3 must wait behind version 2").isEqualTo(1);

        jdbc.update("DELETE FROM outbox_event WHERE topic = 'bad topic name!'");
        assertThat(relay.relayOnce()).isEqualTo(1);
    }

    @Test
    void cleanupRemovesOldSentRowsOnly() {
        UUID order = UUID.randomUUID();
        widgets.change(order, 1, false);
        widgets.change(order, 2, false);
        relay.relayOnce();
        jdbc.update("UPDATE outbox_event SET sent_at = now() - interval '30 days' WHERE aggregate_id = ? AND aggregate_version = 1", order.toString());
        widgets.change(order, 3, false); // unsent: must never be deleted

        assertThat(relay.cleanup()).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM outbox_event WHERE aggregate_id = ?", order.toString())).isEqualTo(2);
    }

    @Test
    void traceHeadersStoredWithTheRowArePropagatedToKafka() {
        UUID order = UUID.randomUUID();
        widgets.change(order, 1, false);
        String traceparent = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
        jdbc.update("UPDATE outbox_event SET headers = ? WHERE aggregate_id = ?", "{\"traceparent\":\"" + traceparent + "\"}", order.toString());
        relay.relayOnce();
        ConsumerRecord<String, String> record = awaitKey(order, 1).get(0);
        assertThat(KafkaTestSupport.header(record, "traceparent")).isEqualTo(traceparent);
    }

    private List<ConsumerRecord<String, String>> awaitKey(UUID key, int count) {
        List<ConsumerRecord<String, String>> got = new ArrayList<>(
                KafkaTestSupport.await(consumer, r -> r.key().equals(key.toString()), count, Duration.ofSeconds(15)));
        // give a duplicate a moment to show up so "exactly N" assertions are meaningful
        got.addAll(KafkaTestSupport.await(consumer, r -> r.key().equals(key.toString()), 1, Duration.ofMillis(800)));
        return got;
    }

    private void drainOutbox() {
        jdbc.update("DELETE FROM outbox_event");
    }

    private long count(String sql, Object... args) {
        Long n = jdbc.queryForObject(sql, Long.class, args);
        return n == null ? 0 : n;
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    static final class SimulatedCrash extends RuntimeException {
        SimulatedCrash() {
            super("simulated crash");
        }
    }
}
