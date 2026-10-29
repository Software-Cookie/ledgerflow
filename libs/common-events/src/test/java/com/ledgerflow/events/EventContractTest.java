package com.ledgerflow.events;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ledgerflow.events.messages.InventoryMessages.ReserveStock;
import com.ledgerflow.events.messages.PaymentMessages.ChargePayment;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Instant;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Contract tests: every message type in the catalog has a schema, real instances validate against it, and the
 * JSON round-trips without losing data. A producer change that breaks a schema fails here, before deployment.
 */
class EventContractTest {

    static Stream<EventCatalog.Entry> entries() {
        return EventCatalog.all().stream();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("entries")
    void sampleValidatesAgainstSchemaAndRoundTrips(EventCatalog.Entry entry) throws Exception {
        Object sample = SamplePayloads.all().get(entry.payloadType());
        assertThat(sample).as("sample for " + entry.eventType()).isNotNull();

        JsonNode json = EventJson.mapper().valueToTree(sample);
        EventSchemaValidator.validate(entry.eventType(), entry.schemaVersion(), json);

        Object back = EventJson.mapper().treeToValue(json, entry.payloadType());
        assertThat(back).isEqualTo(sample);
    }

    @Test
    void everyCatalogEntryHasASchemaFile() {
        for (EventCatalog.Entry entry : EventCatalog.all()) {
            assertThat(getClass().getClassLoader().getResource(entry.schemaResource()))
                    .as(entry.schemaResource()).isNotNull();
        }
    }

    @Test
    void schemaRejectsInvalidPayloads() {
        ObjectNode bad = EventJson.mapper().valueToTree(new ChargePayment(SamplePayloads.SAGA, SamplePayloads.ORDER, "alice", 0, "usd"));
        assertThatThrownBy(() -> EventSchemaValidator.validate("ChargePayment", 1, bad))
                .isInstanceOf(MalformedEventException.class)
                .hasMessageContaining("ChargePayment");

        ObjectNode missing = EventJson.mapper().valueToTree(new ReserveStock(SamplePayloads.SAGA, SamplePayloads.ORDER, "USD", java.util.List.of()));
        assertThatThrownBy(() -> EventSchemaValidator.validate("ReserveStock", 1, missing))
                .isInstanceOf(MalformedEventException.class);
    }

    @Test
    void catalogLookups() {
        assertThat(EventCatalog.forPayload(ChargePayment.class).topic()).isEqualTo(Topics.PAYMENT_COMMANDS);
        assertThat(EventCatalog.forType("StockReserved")).isPresent();
        assertThat(EventCatalog.forType("Nope")).isEmpty();
        assertThatThrownBy(() -> EventCatalog.forPayload(String.class)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> EventSchemaValidator.validate("Nope", 1, EventJson.mapper().createObjectNode()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void envelopeRoundTripKeepsUnknownPayloadFields() {
        ObjectNode payload = EventJson.mapper().createObjectNode().put("a", 1).put("futureField", "x");
        EventEnvelope env = new EventEnvelope(UUID.randomUUID(), "Something", 3, "Order", "o-1", 7,
                Instant.parse("2026-01-01T00:00:00Z"), "c-1", null, payload);
        EventEnvelope back = EventJson.readEnvelope(EventJson.write(env));
        assertThat(back).isEqualTo(env);
        assertThat(back.payload().get("futureField").asText()).isEqualTo("x");
    }

    @Test
    void malformedEnvelopeIsNonRetryable() {
        assertThatThrownBy(() -> EventJson.readEnvelope("{not json")).isInstanceOf(MalformedEventException.class);
        assertThatThrownBy(() -> EventJson.readEnvelope("{\"eventType\":\"X\"}")).isInstanceOf(MalformedEventException.class);
    }

    @Test
    void retryAndDlqTopicNames() {
        assertThat(Topics.retry("ledger-service", 2)).isEqualTo("ledgerflow.retry.ledger-service.2");
        assertThat(Topics.deadLetter("ledger-service")).isEqualTo("ledgerflow.dlq.ledger-service");
        assertThat(Topics.ALL).hasSize(7);
    }
}
