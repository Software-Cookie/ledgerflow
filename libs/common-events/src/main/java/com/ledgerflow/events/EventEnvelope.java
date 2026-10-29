package com.ledgerflow.events;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * The wire format of every message. The payload is kept as a JSON tree so a consumer can read the
 * envelope (id, type, version) without knowing every payload class, and so unknown fields survive.
 *
 * @param eventId          globally unique id; consumers deduplicate on it
 * @param eventType        e.g. "StockReserved"
 * @param schemaVersion    version of the payload schema (backward-compatible evolution)
 * @param aggregateType    e.g. "Order"
 * @param aggregateId      Kafka partition key: all events of one aggregate stay in order
 * @param aggregateVersion monotonically increasing per aggregate; lets read models drop stale events
 * @param correlationId    the saga / business flow this message belongs to
 * @param causationId      the message that caused this one (null for the first)
 */
public record EventEnvelope(
        UUID eventId,
        String eventType,
        int schemaVersion,
        String aggregateType,
        String aggregateId,
        long aggregateVersion,
        Instant occurredAt,
        String correlationId,
        String causationId,
        JsonNode payload) {

    public EventEnvelope {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(eventType, "eventType");
        Objects.requireNonNull(aggregateId, "aggregateId");
        Objects.requireNonNull(occurredAt, "occurredAt");
        Objects.requireNonNull(payload, "payload");
    }

    public <T> T payloadAs(Class<T> type) {
        return payloadAs(type, EventJson.mapper());
    }

    public <T> T payloadAs(Class<T> type, ObjectMapper mapper) {
        try {
            return mapper.treeToValue(payload, type);
        } catch (Exception e) {
            throw new MalformedEventException("Cannot read " + eventType + " payload as " + type.getSimpleName(), e);
        }
    }
}
