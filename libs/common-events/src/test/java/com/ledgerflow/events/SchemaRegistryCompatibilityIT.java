package com.ledgerflow.events;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ledgerflow.testsupport.Containers;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Runs the schemas through Redpanda's real Schema Registry with BACKWARD compatibility: v1 then v2 of
 * OrderStatusChanged must be accepted, and a breaking change (a new required field) must be rejected.
 */
class SchemaRegistryCompatibilityIT {

    private static SchemaRegistryClient registry;

    @BeforeAll
    static void start() {
        registry = new SchemaRegistryClient(Containers.redpanda().getSchemaRegistryAddress());
    }

    @Test
    void v2IsBackwardCompatibleWithV1() {
        String subject = "compat-test-" + System.nanoTime() + "-OrderStatusChanged";
        registry.register(subject, EventSchemaValidator.schemaText("OrderStatusChanged", 1));
        registry.setCompatibility(subject, "BACKWARD");

        String v2 = EventSchemaValidator.schemaText("OrderStatusChanged", 2);
        assertThat(registry.isCompatible(subject, v2)).isTrue();
        assertThat(registry.register(subject, v2)).isPositive();
    }

    /**
     * Redpanda follows the Confluent JSON rules: with an open content model it accepts a new *required* field,
     * so that case is caught by our own contract test (SchemaEvolutionTest). A type change is rejected here.
     */
    @Test
    void changingAFieldTypeIsRejected() throws Exception {
        String subject = "compat-test-" + System.nanoTime() + "-OrderStatusChanged";
        registry.register(subject, EventSchemaValidator.schemaText("OrderStatusChanged", 1));
        registry.setCompatibility(subject, "BACKWARD");

        ObjectNode breaking = (ObjectNode) EventJson.mapper().readTree(EventSchemaValidator.schemaText("OrderStatusChanged", 2));
        ((ObjectNode) breaking.get("properties")).set("amountMinor",
                EventJson.mapper().createObjectNode().put("type", "string"));

        assertThat(registry.isCompatible(subject, breaking.toString())).isFalse();
    }

    @Test
    void everyCatalogSchemaRegisters() {
        for (EventCatalog.Entry entry : EventCatalog.all()) {
            String subject = "all-" + System.nanoTime() + "-" + SchemaRegistryClient.subject(entry);
            assertThat(registry.register(subject, EventSchemaValidator.schemaText(entry.eventType(), entry.schemaVersion())))
                    .isPositive();
        }
    }
}
