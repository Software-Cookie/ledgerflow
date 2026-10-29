package com.ledgerflow.outbox.testapp;

import com.ledgerflow.events.messages.InventoryMessages.StockReleased;
import com.ledgerflow.outbox.OutboxPublisher;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/** Minimal app used by the outbox tests: a "widget" business table plus an event per change. */
@SpringBootApplication
public class OutboxTestApplication {

    @Service
    public static class WidgetService {
        private final JdbcTemplate jdbc;
        private final OutboxPublisher outbox;

        public WidgetService(JdbcTemplate jdbc, OutboxPublisher outbox) {
            this.jdbc = jdbc;
            this.outbox = outbox;
        }

        /** Business row + event in one transaction. */
        @Transactional
        public UUID change(UUID orderId, long version, boolean failAfterPublish) {
            jdbc.update("INSERT INTO widget (order_id, version) VALUES (?, ?)", orderId, version);
            UUID eventId = outbox.publish("Order", orderId.toString(), version,
                    new StockReleased(UUID.randomUUID(), orderId, true), orderId.toString(), null);
            if (failAfterPublish) {
                throw new IllegalStateException("business rule failed after the event was written");
            }
            return eventId;
        }
    }
}
