package com.ledgerflow.events;

import com.fasterxml.jackson.databind.JsonNode;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Validates payloads against the JSON Schemas shipped in {@code schemas/}. Producers run it before writing to the
 * outbox (so a bad event never leaves the service) and contract tests run it against every message type.
 */
public final class EventSchemaValidator {

    private static final JsonSchemaFactory FACTORY = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012);
    private static final Map<String, JsonSchema> CACHE = new ConcurrentHashMap<>();

    public static void validate(String eventType, int schemaVersion, JsonNode payload) {
        Set<ValidationMessage> errors = schema(eventType, schemaVersion).validate(payload);
        if (!errors.isEmpty()) {
            String details = errors.stream().map(ValidationMessage::getMessage).sorted().collect(Collectors.joining("; "));
            throw new MalformedEventException(eventType + " v" + schemaVersion + " violates its schema: " + details);
        }
    }

    public static void validate(EventEnvelope envelope) {
        validate(envelope.eventType(), envelope.schemaVersion(), envelope.payload());
    }

    public static String schemaText(String eventType, int schemaVersion) {
        try (InputStream in = open(eventType, schemaVersion)) {
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static JsonSchema schema(String eventType, int version) {
        return CACHE.computeIfAbsent(eventType + ".v" + version, key -> {
            try (InputStream in = open(eventType, version)) {
                return FACTORY.getSchema(in);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    private static InputStream open(String eventType, int version) {
        String path = "schemas/" + eventType + ".v" + version + ".json";
        InputStream in = EventSchemaValidator.class.getClassLoader().getResourceAsStream(path);
        if (in == null) {
            throw new IllegalArgumentException("No schema " + path);
        }
        return in;
    }

    private EventSchemaValidator() {
    }
}
