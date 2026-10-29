package com.ledgerflow.inbox;

import com.ledgerflow.events.EventEnvelope;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Routes an envelope to its handler, inside one transaction with the inbox insert.
 *
 * <p>Lost races ({@link ConcurrencyFailureException}: optimistic lock conflict, deadlock victim, or a concurrent
 * duplicate insert) are retried right here by re-running the whole transaction a few times with jitter. They are
 * normal under contention and almost always succeed on the next attempt, so sending them to a delayed retry
 * topic would only add seconds of latency. Anything else propagates to the retry topics.</p>
 */
public class EventDispatcher {

    public enum Outcome { PROCESSED, DUPLICATE, IGNORED }

    static final int MAX_CONFLICT_ATTEMPTS = 8;

    private static final Logger log = LoggerFactory.getLogger(EventDispatcher.class);

    private final Map<String, EventHandler> handlers = new HashMap<>();
    private final Inbox inbox;
    private final TransactionTemplate tx;
    private final String consumer;
    private final MeterRegistry meters;
    private final Counter duplicates;
    private final Counter conflicts;

    public EventDispatcher(List<EventHandler> handlerBeans, Inbox inbox, TransactionTemplate tx, String consumer,
                           MeterRegistry meters) {
        for (EventHandler h : handlerBeans) {
            for (String type : h.eventTypes()) {
                EventHandler previous = handlers.put(type, h);
                if (previous != null && previous != h) {
                    throw new IllegalStateException("Two handlers for " + type + ": " + previous + " and " + h);
                }
            }
        }
        this.inbox = inbox;
        this.tx = tx;
        this.consumer = consumer;
        this.meters = meters;
        this.duplicates = Counter.builder("ledgerflow.consumer.duplicates").tag("consumer", consumer)
                .description("Redelivered events skipped by the inbox").register(meters);
        this.conflicts = Counter.builder("ledgerflow.consumer.conflicts").tag("consumer", consumer)
                .description("Transactions re-run after a lost optimistic-lock / concurrency race").register(meters);
    }

    public Outcome dispatch(EventEnvelope event) {
        EventHandler handler = handlers.get(event.eventType());
        if (handler == null) {
            log.debug("{} ignores event type {}", consumer, event.eventType());
            return Outcome.IGNORED;
        }
        Timer.Sample sample = Timer.start(meters);
        String result = "error";
        try {
            Outcome outcome = runWithConflictRetries(handler, event);
            if (outcome == Outcome.DUPLICATE) {
                duplicates.increment();
                log.info("{} skipped duplicate {} {}", consumer, event.eventType(), event.eventId());
            }
            result = outcome.name().toLowerCase();
            return outcome;
        } finally {
            sample.stop(Timer.builder("ledgerflow.consumer.handle")
                    .tag("consumer", consumer).tag("event_type", event.eventType()).tag("outcome", result)
                    .publishPercentileHistogram()
                    .register(meters));
        }
    }

    private Outcome runWithConflictRetries(EventHandler handler, EventEnvelope event) {
        for (int attempt = 1; ; attempt++) {
            try {
                if (!handler.transactional()) {
                    if (handler.useInbox() && inbox.wasProcessed(consumer, event.eventId())) {
                        return Outcome.DUPLICATE;
                    }
                    handler.handle(event);
                    return Outcome.PROCESSED;
                }
                Outcome outcome = tx.execute(status -> {
                    if (handler.useInbox() && !inbox.markProcessed(consumer, event.eventId(), event.eventType())) {
                        return Outcome.DUPLICATE;
                    }
                    handler.handle(event);
                    return Outcome.PROCESSED;
                });
                return outcome == null ? Outcome.PROCESSED : outcome;
            } catch (ConcurrencyFailureException | DataIntegrityViolationException e) {
                if (attempt >= MAX_CONFLICT_ATTEMPTS) {
                    throw e;
                }
                conflicts.increment();
                sleepJitter(attempt);
            }
        }
    }

    private static void sleepJitter(int attempt) {
        long maxMs = Math.min(5L << attempt, 200);
        try {
            Thread.sleep(ThreadLocalRandom.current().nextLong(1, maxMs + 1));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    public boolean handles(String eventType) {
        return handlers.containsKey(eventType);
    }
}
