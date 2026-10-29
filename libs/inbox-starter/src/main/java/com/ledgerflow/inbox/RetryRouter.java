package com.ledgerflow.inbox;

import com.ledgerflow.events.EventHeaders;
import com.ledgerflow.events.Topics;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.Header;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Forwards a failed record to the next delayed retry topic, or to the DLQ. The send is synchronous: the original
 * record is acknowledged only after the forward is durable, so a failure can never be "lost" between topics.
 *
 * <p>Why retry <em>topics</em> instead of retrying in place: a blocking in-place retry stalls the whole partition
 * (head-of-line blocking) for every other order behind the failing one. A retry topic moves the failing message
 * aside so the main topic keeps flowing.</p>
 */
public class RetryRouter {

    private static final Logger log = LoggerFactory.getLogger(RetryRouter.class);
    private static final Set<String> OWN_HEADERS = Set.of(EventHeaders.ORIGINAL_TOPIC, EventHeaders.ATTEMPT,
            EventHeaders.DUE_AT, EventHeaders.LAST_ERROR);

    private final KafkaTemplate<String, String> kafka;
    private final String consumer;
    private final List<Duration> delays;
    private final Clock clock;
    private final MeterRegistry meters;
    private final Counter deadLettered;

    public RetryRouter(KafkaTemplate<String, String> kafka, String consumer, List<Duration> delays, Clock clock,
                       MeterRegistry meters) {
        this.kafka = kafka;
        this.consumer = consumer;
        this.delays = List.copyOf(delays);
        this.clock = clock;
        this.meters = meters;
        this.deadLettered = Counter.builder("ledgerflow.consumer.dead_lettered").tag("consumer", consumer)
                .description("Messages moved to the dead letter topic").register(meters);
    }

    public int maxLevel() {
        return delays.size();
    }

    /** Sends the record to retry level {@code level} (1-based), due after that level's delay. */
    public void toRetry(ConsumerRecord<String, String> record, String originalTopic, int level, int attempt, Throwable error) {
        long dueAt = clock.millis() + delays.get(level - 1).toMillis();
        log.warn("{}: {} failed (attempt {}), retry level {} in {} ms: {}", consumer, originalTopic, attempt, level,
                delays.get(level - 1).toMillis(), describe(error));
        forward(Topics.retry(consumer, level), record, originalTopic, attempt, dueAt, error);
        Counter.builder("ledgerflow.consumer.retried").tag("consumer", consumer).tag("level", Integer.toString(level))
                .register(meters).increment();
    }

    public void toDeadLetter(ConsumerRecord<String, String> record, String originalTopic, int attempt, Throwable error) {
        log.error("{}: giving up on message from {} after {} attempt(s), moving to DLQ: {}", consumer, originalTopic,
                attempt, describe(error));
        forward(Topics.deadLetter(consumer), record, originalTopic, attempt, clock.millis(), error);
        deadLettered.increment();
    }

    /** Re-injects a stored dead letter at retry level 1, due immediately. */
    public void replay(String originalTopic, String key, String payload, List<Header> headers) {
        ProducerRecord<String, String> out = new ProducerRecord<>(Topics.retry(consumer, 1), key, payload);
        headers.stream().filter(h -> !OWN_HEADERS.contains(h.key())).forEach(h -> out.headers().add(h));
        out.headers().add(EventHeaders.ORIGINAL_TOPIC, bytes(originalTopic));
        out.headers().add(EventHeaders.ATTEMPT, bytes("0"));
        out.headers().add(EventHeaders.DUE_AT, bytes(Long.toString(clock.millis())));
        sendSync(out);
    }

    private void forward(String topic, ConsumerRecord<String, String> record, String originalTopic, int attempt,
                         long dueAt, Throwable error) {
        ProducerRecord<String, String> out = new ProducerRecord<>(topic, record.key(), record.value());
        for (Header h : record.headers()) {
            if (!OWN_HEADERS.contains(h.key())) {
                out.headers().add(h); // keeps traceparent, event id/type
            }
        }
        out.headers().add(EventHeaders.ORIGINAL_TOPIC, bytes(originalTopic));
        out.headers().add(EventHeaders.ATTEMPT, bytes(Integer.toString(attempt)));
        out.headers().add(EventHeaders.DUE_AT, bytes(Long.toString(dueAt)));
        out.headers().add(EventHeaders.LAST_ERROR, bytes(truncate(describe(error), 1000)));
        sendSync(out);
    }

    private void sendSync(ProducerRecord<String, String> record) {
        try {
            kafka.send(record).get(15, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while forwarding to " + record.topic(), e);
        } catch (Exception e) {
            // Propagate: the container's error handler re-seeks the original record and tries again.
            throw new IllegalStateException("Could not forward message to " + record.topic(), e);
        }
    }

    static String describe(Throwable t) {
        if (t == null) {
            return "";
        }
        Throwable root = t;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String own = t.getClass().getSimpleName() + ": " + t.getMessage();
        return root == t ? own : own + " (cause " + root.getClass().getSimpleName() + ": " + root.getMessage() + ")";
    }

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
