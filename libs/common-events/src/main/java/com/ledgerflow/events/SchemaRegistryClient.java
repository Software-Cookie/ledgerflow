package com.ledgerflow.events;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * Minimal client for the Confluent-compatible Schema Registry API that Redpanda exposes (port 8081).
 * Subjects use the TopicRecordNameStrategy style: {@code <topic>-<eventType>}.
 */
public final class SchemaRegistryClient {

    private static final String CONTENT_TYPE = "application/vnd.schemaregistry.v1+json";

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final ObjectMapper mapper = EventJson.mapper();
    private final String baseUrl;

    public SchemaRegistryClient(String baseUrl) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    public static String subject(EventCatalog.Entry entry) {
        return entry.topic() + "-" + entry.eventType();
    }

    /** Sets the compatibility level of a subject (BACKWARD, FORWARD, FULL, NONE...). */
    public void setCompatibility(String subject, String level) {
        ObjectNode body = mapper.createObjectNode().put("compatibility", level);
        send("PUT", "/config/" + subject, body);
    }

    /** Checks the schema against the latest registered version. Returns true if there is no version yet. */
    public boolean isCompatible(String subject, String schemaJson) {
        Response r = send("POST", "/compatibility/subjects/" + subject + "/versions/latest", schemaBody(schemaJson), true);
        if (r.status == 404) {
            return true;
        }
        r.requireOk();
        return r.json.path("is_compatible").asBoolean(false);
    }

    /** Registers a schema version (idempotent: registering the same schema returns the existing id). */
    public int register(String subject, String schemaJson) {
        Response r = send("POST", "/subjects/" + subject + "/versions", schemaBody(schemaJson), true);
        r.requireOk();
        return r.json.path("id").asInt();
    }

    private ObjectNode schemaBody(String schemaJson) {
        return mapper.createObjectNode().put("schemaType", "JSON").put("schema", schemaJson);
    }

    private Response send(String method, String path, JsonNode body) {
        Response r = send(method, path, body, true);
        r.requireOk();
        return r;
    }

    private Response send(String method, String path, JsonNode body, boolean allowError) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", CONTENT_TYPE)
                    .method(method, HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            JsonNode json = response.body() == null || response.body().isBlank()
                    ? mapper.createObjectNode() : mapper.readTree(response.body());
            return new Response(response.statusCode(), json, method + " " + path);
        } catch (IOException e) {
            throw new IllegalStateException("Schema registry call failed: " + method + " " + path, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private record Response(int status, JsonNode json, String call) {
        void requireOk() {
            if (status / 100 != 2) {
                throw new IllegalStateException("Schema registry " + call + " -> " + status + ": " + json);
            }
        }
    }
}
