package com.ledgerflow.inbox;

import com.ledgerflow.events.EventEnvelope;
import com.ledgerflow.events.EventHeaders;
import com.ledgerflow.events.EventJson;
import com.ledgerflow.events.MalformedEventException;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.springframework.kafka.support.Acknowledgment;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;

/**
 * The listener logic for main and retry topics.
 *
 * <pre>
 * main topic --fail--> retry.1 (1s) --fail--> retry.2 (10s) --fail--> retry.3 (60s) --fail--> dlq
 *     \--malformed / non-retryable----------------------------------------------------------^
 * </pre>
 */
public class RecordProcessor {

    /** Never pause longer than this in one go (stays far below max.poll.interval.ms). */
    private static final long MAX_PAUSE_MS = 30_000;

    private final EventDispatcher dispatcher;
    private final RetryRouter router;
    private final Clock clock;

    public RecordProcessor(EventDispatcher dispatcher, RetryRouter router, Clock clock) {
        this.dispatcher = dispatcher;
        this.router = router;
        this.clock = clock;
    }

    public void onMain(ConsumerRecord<String, String> record, Acknowledgment ack) {
        process(record, record.topic(), 0, 1, ack);
    }

    /** {@code level} is 1-based. Waits (without blocking the poll loop) until the record is due. */
    public void onRetry(int level, ConsumerRecord<String, String> record, Acknowledgment ack) {
        long dueAt = longHeader(record, EventHeaders.DUE_AT, 0);
        long wait = dueAt - clock.millis();
        if (wait > 0) {
            // nack = seek back to this record and pause the consumer; Kafka redelivers it after the sleep.
            ack.nack(Duration.ofMillis(Math.min(wait, MAX_PAUSE_MS)));
            return;
        }
        String originalTopic = stringHeader(record, EventHeaders.ORIGINAL_TOPIC, record.topic());
        int attempt = (int) longHeader(record, EventHeaders.ATTEMPT, level) + 1;
        process(record, originalTopic, level, attempt, ack);
    }

    private void process(ConsumerRecord<String, String> record, String originalTopic, int level, int attempt,
                         Acknowledgment ack) {
        try {
            EventEnvelope envelope = EventJson.readEnvelope(record.value());
            dispatcher.dispatch(envelope);
        } catch (MalformedEventException | NonRetryableEventException e) {
            router.toDeadLetter(record, originalTopic, attempt, e);
        } catch (RuntimeException e) {
            if (level < router.maxLevel()) {
                router.toRetry(record, originalTopic, level + 1, attempt, e);
            } else {
                router.toDeadLetter(record, originalTopic, attempt, e);
            }
        }
        ack.acknowledge();
    }

    static String stringHeader(ConsumerRecord<?, ?> record, String name, String fallback) {
        Header h = record.headers().lastHeader(name);
        return h == null ? fallback : new String(h.value(), StandardCharsets.UTF_8);
    }

    static long longHeader(ConsumerRecord<?, ?> record, String name, long fallback) {
        String v = stringHeader(record, name, null);
        if (v == null) {
            return fallback;
        }
        try {
            return Long.parseLong(v);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
