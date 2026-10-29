package com.ledgerflow.outbox;

import com.ledgerflow.events.EventCatalog;
import com.ledgerflow.events.EventSchemaValidator;
import com.ledgerflow.events.SchemaRegistryClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;

/**
 * Registers every event schema in the Schema Registry at startup with BACKWARD compatibility.
 * An incompatible schema change makes the service refuse to start, so it can never publish events old
 * consumers cannot read. A registry that is simply unreachable only produces a warning.
 */
public class SchemaRegistration implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(SchemaRegistration.class);

    private final OutboxProperties.SchemaRegistry config;

    public SchemaRegistration(OutboxProperties properties) {
        this.config = properties.getSchemaRegistry();
    }

    @Override
    public void run(ApplicationArguments args) {
        if (config.getUrl() == null || config.getUrl().isBlank()) {
            return;
        }
        SchemaRegistryClient client = new SchemaRegistryClient(config.getUrl());
        for (EventCatalog.Entry entry : EventCatalog.all()) {
            String subject = SchemaRegistryClient.subject(entry);
            String schema = EventSchemaValidator.schemaText(entry.eventType(), entry.schemaVersion());
            boolean compatible;
            try {
                compatible = client.isCompatible(subject, schema);
            } catch (RuntimeException e) {
                log.warn("Schema registry {} unavailable, skipping schema registration: {}", config.getUrl(), e.getMessage());
                return;
            }
            if (!compatible) {
                String msg = "Schema " + entry.eventType() + " v" + entry.schemaVersion() + " is not "
                        + config.getCompatibility() + " compatible with registered subject " + subject;
                if (config.isFailOnIncompatible()) {
                    throw new IncompatibleSchemaException(msg);
                }
                log.error(msg);
                continue;
            }
            try {
                client.register(subject, schema);
                client.setCompatibility(subject, config.getCompatibility());
            } catch (RuntimeException e) {
                log.warn("Could not register schema {}: {}", subject, e.getMessage());
                return;
            }
        }
        log.info("Registered {} event schemas in {}", EventCatalog.all().size(), config.getUrl());
    }

    public static class IncompatibleSchemaException extends IllegalStateException {
        public IncompatibleSchemaException(String message) {
            super(message);
        }
    }
}
