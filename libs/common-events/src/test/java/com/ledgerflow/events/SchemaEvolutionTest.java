package com.ledgerflow.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ledgerflow.events.messages.OrderMessages.OrderItem;
import com.ledgerflow.events.messages.OrderMessages.OrderStatusChanged;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Demonstrates backward-compatible schema evolution of OrderStatusChanged: v2 added an optional field.
 * Old consumers keep working on new events, and new consumers keep working on old events.
 */
class SchemaEvolutionTest {

    /** What a consumer compiled against v1 looks like: it does not know customerEmail. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record OrderStatusChangedV1(UUID orderId, String customerId, String merchantId, String status,
                                String previousStatus, long amountMinor, String currency,
                                List<OrderItem> items, String reason) {
    }

    private final OrderStatusChanged v2Event = new OrderStatusChanged(UUID.randomUUID(), "alice", "alice@example.com",
            "acme", "CONFIRMED", "PAID", 1000, "USD", List.of(new OrderItem("SKU-1", 1, 1000)), null);

    @Test
    void v1ConsumerReadsV2Event() throws Exception {
        JsonNode json = EventJson.mapper().valueToTree(v2Event);
        // v2 data is also valid against the v1 schema (no additionalProperties=false) -> forward compatible
        EventSchemaValidator.validate("OrderStatusChanged", 1, json);

        OrderStatusChangedV1 old = EventJson.mapper().treeToValue(json, OrderStatusChangedV1.class);
        assertThat(old.status()).isEqualTo("CONFIRMED");
        assertThat(old.amountMinor()).isEqualTo(1000);
    }

    @Test
    void v2ConsumerReadsV1Event() throws Exception {
        ObjectNode v1Json = EventJson.mapper().valueToTree(new OrderStatusChangedV1(v2Event.orderId(), "alice", "acme",
                "CONFIRMED", "PAID", 1000, "USD", v2Event.items(), null));
        // v1 data validates against the v2 schema -> backward compatible
        EventSchemaValidator.validate("OrderStatusChanged", 2, v1Json);

        OrderStatusChanged current = EventJson.mapper().treeToValue(v1Json, OrderStatusChanged.class);
        assertThat(current.customerEmail()).isNull(); // consumer must apply a default
        assertThat(current.orderId()).isEqualTo(v2Event.orderId());
    }

    /** The rule our contract tests enforce: a new version must accept data written by the previous one. */
    @Test
    void makingTheNewFieldRequiredWouldBreakOldData() throws Exception {
        ObjectNode v1Json = EventJson.mapper().valueToTree(new OrderStatusChangedV1(v2Event.orderId(), "alice", "acme",
                "CONFIRMED", "PAID", 1000, "USD", v2Event.items(), null));
        ObjectNode strictV2 = (ObjectNode) EventJson.mapper().readTree(EventSchemaValidator.schemaText("OrderStatusChanged", 2));
        ((com.fasterxml.jackson.databind.node.ArrayNode) strictV2.get("required")).add("customerEmail");

        var schema = com.networknt.schema.JsonSchemaFactory
                .getInstance(com.networknt.schema.SpecVersion.VersionFlag.V202012).getSchema(strictV2);
        assertThat(schema.validate(v1Json)).isNotEmpty();
    }
}
