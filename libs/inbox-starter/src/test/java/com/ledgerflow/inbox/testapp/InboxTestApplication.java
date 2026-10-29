package com.ledgerflow.inbox.testapp;

import com.ledgerflow.events.EventEnvelope;
import com.ledgerflow.events.messages.InventoryMessages.StockReserved;
import com.ledgerflow.inbox.EventHandler;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

@SpringBootApplication
public class InboxTestApplication {

    @Bean
    MeterRegistry meterRegistry() {
        return new SimpleMeterRegistry();
    }

    /** Applies a side effect per StockReserved event. Tests decide how often it fails for a given order. */
    @Component
    public static class ReservationHandler implements EventHandler {
        public static final Map<UUID, AtomicInteger> FAILURES_LEFT = new ConcurrentHashMap<>();
        public static final Set<UUID> POISON = ConcurrentHashMap.newKeySet();

        private final JdbcTemplate jdbc;

        public ReservationHandler(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
        }

        @Override
        public Set<String> eventTypes() {
            return Set.of("StockReserved");
        }

        @Override
        public void handle(EventEnvelope event) {
            StockReserved msg = event.payloadAs(StockReserved.class);
            // side effect first, then fail: proves the rollback also removes the side effect and the inbox row
            jdbc.update("INSERT INTO side_effect (order_id, event_id) VALUES (?, ?)", msg.orderId(), event.eventId());
            if (POISON.contains(msg.orderId())) {
                throw new IllegalStateException("downstream permanently broken for " + msg.orderId());
            }
            AtomicInteger left = FAILURES_LEFT.get(msg.orderId());
            if (left != null && left.getAndDecrement() > 0) {
                throw new IllegalStateException("transient failure for " + msg.orderId());
            }
        }
    }
}
