package com.ledgerflow.outbox;

import com.fasterxml.jackson.databind.JsonNode;
import com.ledgerflow.events.EventCatalog;
import com.ledgerflow.events.EventEnvelope;
import com.ledgerflow.events.EventJson;
import com.ledgerflow.events.EventSchemaValidator;
import com.ledgerflow.observability.TraceContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** Inserts the outbox row with plain JDBC on the caller's transaction (works with JPA and JDBC services). */
public class JdbcOutboxPublisher implements OutboxPublisher {

    private final JdbcTemplate jdbc;
    private final OutboxProperties properties;
    private final OutboxRelay relay;
    private final Clock clock;

    public JdbcOutboxPublisher(JdbcTemplate jdbc, OutboxProperties properties, OutboxRelay relay, Clock clock) {
        this.jdbc = jdbc;
        this.properties = properties;
        this.relay = relay;
        this.clock = clock;
    }

    @Override
    public UUID publish(String aggregateType, String aggregateId, long aggregateVersion, Object payload,
                        String correlationId, String causationId) {
        // Propagation.MANDATORY, checked by hand so the rule also holds for non-proxied calls.
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalTransactionStateException(
                    "OutboxPublisher.publish must run inside the business transaction (no transaction is active)");
        }
        EventCatalog.Entry entry = EventCatalog.forPayload(payload.getClass());
        JsonNode payloadJson = EventJson.mapper().valueToTree(payload);
        if (properties.isValidateSchemas()) {
            EventSchemaValidator.validate(entry.eventType(), entry.schemaVersion(), payloadJson);
        }

        UUID eventId = UUID.randomUUID();
        Instant now = clock.instant();
        EventEnvelope envelope = new EventEnvelope(eventId, entry.eventType(), entry.schemaVersion(), aggregateType,
                aggregateId, aggregateVersion, now, correlationId, causationId, payloadJson);
        Map<String, String> headers = TraceContext.capture();

        jdbc.update("""
                        INSERT INTO outbox_event (event_id, aggregate_type, aggregate_id, aggregate_version, event_type,
                                                  schema_version, topic, envelope, headers, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                eventId, aggregateType, aggregateId, aggregateVersion, entry.eventType(), entry.schemaVersion(),
                entry.topic(), EventJson.write(envelope), EventJson.write(headers), java.sql.Timestamp.from(now));

        // Low latency: wake the relay as soon as the business transaction commits instead of waiting for a poll.
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                relay.nudge();
            }
        });
        return eventId;
    }
}
