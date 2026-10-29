package com.ledgerflow.inbox;

import com.ledgerflow.events.EventEnvelope;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Routes an envelope to its handler, inside one transaction with the inbox insert. */
public class EventDispatcher {

    public enum Outcome { PROCESSED, DUPLICATE, IGNORED }

    private static final Logger log = LoggerFactory.getLogger(EventDispatcher.class);

    private final Map<String, EventHandler> handlers = new HashMap<>();
    private final Inbox inbox;
    private final TransactionTemplate tx;
    private final String consumer;
    private final MeterRegistry meters;
    private final Counter duplicates;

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
            Outcome outcome = tx.execute(status -> {
                if (handler.useInbox() && !inbox.markProcessed(consumer, event.eventId(), event.eventType())) {
                    return Outcome.DUPLICATE;
                }
                handler.handle(event);
                return Outcome.PROCESSED;
            });
            if (outcome == Outcome.DUPLICATE) {
                duplicates.increment();
                log.info("{} skipped duplicate {} {}", consumer, event.eventType(), event.eventId());
            }
            result = outcome == null ? "error" : outcome.name().toLowerCase();
            return outcome;
        } finally {
            sample.stop(Timer.builder("ledgerflow.consumer.handle")
                    .tag("consumer", consumer).tag("event_type", event.eventType()).tag("outcome", result)
                    .publishPercentileHistogram()
                    .register(meters));
        }
    }

    public boolean handles(String eventType) {
        return handlers.containsKey(eventType);
    }
}
