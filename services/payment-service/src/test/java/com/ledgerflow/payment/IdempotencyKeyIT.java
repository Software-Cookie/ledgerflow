package com.ledgerflow.payment;

import com.fasterxml.jackson.databind.JsonNode;
import com.ledgerflow.events.EventJson;
import com.ledgerflow.payment.provider.ProviderSettings;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

class IdempotencyKeyIT extends PaymentTestBase {

    @Test
    void missingKeyIsRejected() throws Exception {
        assertThat(post(null, "alice", body(1_000)).statusCode()).isEqualTo(400);
    }

    @Test
    void sameKeySameBodyReplaysTheFirstResponseAndChargesOnce() throws Exception {
        String key = UUID.randomUUID().toString();
        HttpResponse<String> first = post(key, "alice", body(1_500));
        HttpResponse<String> second = post(key, "alice", body(1_500));

        assertThat(first.statusCode()).isEqualTo(201);
        assertThat(second.statusCode()).isEqualTo(201);
        assertThat(second.headers().firstValue("Idempotent-Replayed")).contains("true");
        assertThat(first.headers().firstValue("Idempotent-Replayed")).isEmpty();
        assertThat(json(second).path("id").asText()).isEqualTo(json(first).path("id").asText());
        assertThat(providerCharges(UUID.fromString(json(first).path("orderId").asText()))).isEqualTo(1);
    }

    @Test
    void sameKeyDifferentBodyIs422() throws Exception {
        String key = UUID.randomUUID().toString();
        assertThat(post(key, "alice", body(100)).statusCode()).isEqualTo(201);
        HttpResponse<String> reused = post(key, "alice", body(999));
        assertThat(reused.statusCode()).isEqualTo(422);
        assertThat(reused.body()).contains("different request");
    }

    @Test
    void keysAreScopedPerCustomer() throws Exception {
        String key = UUID.randomUUID().toString();
        HttpResponse<String> alice = post(key, "alice", body(100));
        HttpResponse<String> bob = post(key, "bob", body(100));
        assertThat(alice.statusCode()).isEqualTo(201);
        assertThat(bob.statusCode()).isEqualTo(201);
        assertThat(json(alice).path("id").asText()).isNotEqualTo(json(bob).path("id").asText());
    }

    @Test
    void concurrentDuplicatesProduceOneChargeAndConflicts() throws Exception {
        provider.update(new ProviderSettings(0, 0, 0, 0, 300, 1_000)); // slow provider widens the race window
        String key = UUID.randomUUID().toString();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        List<Future<HttpResponse<String>>> futures = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            futures.add(pool.submit((Callable<HttpResponse<String>>) () -> post(key, "carol", body(700))));
        }
        List<Integer> statuses = new ArrayList<>();
        String paymentId = null;
        for (Future<HttpResponse<String>> f : futures) {
            HttpResponse<String> r = f.get();
            statuses.add(r.statusCode());
            if (r.statusCode() == 201) {
                paymentId = json(r).path("id").asText();
            }
        }
        pool.shutdown();
        assertThat(statuses).containsOnly(201, 409);
        assertThat(statuses).contains(201);
        UUID order = UUID.fromString(json(post(key, "carol", body(700))).path("orderId").asText());
        assertThat(providerCharges(order)).isEqualTo(1);
        assertThat(paymentId).isNotNull();
    }

    @Test
    void timeoutThenRetryWithSameKeyChargesExactlyOnce() throws Exception {
        String key = UUID.randomUUID().toString();
        provider.update(new ProviderSettings(0, 100, 0, 0, 0, 1_000)); // provider charges, then the response is lost
        HttpResponse<String> timedOut = post(key, "dave", body(4_200));
        assertThat(timedOut.statusCode()).isEqualTo(503);

        provider.update(ProviderSettings.reliable());
        HttpResponse<String> retried = post(key, "dave", body(4_200));
        assertThat(retried.statusCode()).isEqualTo(201);
        UUID order = UUID.fromString(json(retried).path("orderId").asText());
        // the first (timed out) attempt DID charge; the retry found that charge instead of making a new one
        assertThat(providerCharges(order)).isEqualTo(1);
    }

    @Test
    void declineIsStoredAndReplayed() throws Exception {
        provider.update(new ProviderSettings(100, 0, 0, 0, 0, 1_000));
        String key = UUID.randomUUID().toString();
        HttpResponse<String> declined = post(key, "erin", body(300));
        assertThat(declined.statusCode()).isEqualTo(402);
        assertThat(json(declined).path("failureReason").asText()).isEqualTo("card_declined");
        provider.update(ProviderSettings.reliable());
        HttpResponse<String> replay = post(key, "erin", body(300));
        assertThat(replay.statusCode()).isEqualTo(402); // a stored 4xx is part of the contract: same answer
        assertThat(replay.headers().firstValue("Idempotent-Replayed")).contains("true");
    }

    @Test
    void readEndpoints() throws Exception {
        String id = json(post(UUID.randomUUID().toString(), "frank", body(50))).path("id").asText();
        assertThat(get("/payments/" + id).statusCode()).isEqualTo(200);
        assertThat(get("/payments/" + UUID.randomUUID()).statusCode()).isEqualTo(404);
        assertThat(get("/payments?limit=5").statusCode()).isEqualTo(200);
        assertThat(get("/payments/admin/provider").body()).contains("failurePercent");
        HttpResponse<String> invalid = HTTP.send(HttpRequest.newBuilder(URI.create(base() + "/payments/admin/provider"))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString("{\"failurePercent\":101,\"timeoutPercent\":0,\"asyncPercent\":0,\"duplicateWebhooks\":0,\"latencyMs\":0,\"asyncDelayMs\":0}"))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertThat(invalid.statusCode()).isEqualTo(400);
    }

    private static String body(long amount) {
        return "{\"amountMinor\":" + amount + ",\"currency\":\"USD\",\"description\":\"test\"}";
    }

    private static HttpResponse<String> post(String key, String customer, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base() + "/payments"))
                .header("Content-Type", "application/json").header("X-Customer-Id", customer)
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (key != null) {
            b.header("Idempotency-Key", key);
        }
        return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> get(String path) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create(base() + path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode json(HttpResponse<String> r) throws Exception {
        return EventJson.mapper().readTree(r.body());
    }
}
