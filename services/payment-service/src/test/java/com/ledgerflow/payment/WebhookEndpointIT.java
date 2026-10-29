package com.ledgerflow.payment;

import com.ledgerflow.payment.domain.WebhookSignature;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Attacks on the webhook endpoint: forged, tampered, replayed and duplicated requests. */
class WebhookEndpointIT extends PaymentTestBase {

    private static final String SECRET = "whsec_dev_only_change_me";

    @Test
    void forgedSignatureIs401() throws Exception {
        String body = event("evt_forged_" + UUID.randomUUID());
        String header = WebhookSignature.sign("attacker-guess", Instant.now().getEpochSecond(), body);
        assertThat(post(body, header).statusCode()).isEqualTo(401);
    }

    @Test
    void missingOrMalformedSignatureIs400() throws Exception {
        String body = event("evt_x_" + UUID.randomUUID());
        assertThat(post(body, null).statusCode()).isEqualTo(400);
        assertThat(post(body, "garbage").statusCode()).isEqualTo(400);
    }

    @Test
    void capturedRequestReplayedLaterIsRejected() throws Exception {
        String body = event("evt_old_" + UUID.randomUUID());
        String header = WebhookSignature.sign(SECRET, Instant.now().minusSeconds(3600).getEpochSecond(), body);
        HttpResponse<String> r = post(body, header);
        assertThat(r.statusCode()).isEqualTo(400);
        assertThat(r.body()).contains("TIMESTAMP_OUT_OF_TOLERANCE");
    }

    @Test
    void sameEventDeliveredTwiceIsAppliedOnce() throws Exception {
        String body = event("evt_dup_" + UUID.randomUUID());
        String header = WebhookSignature.sign(SECRET, Instant.now().getEpochSecond(), body);
        HttpResponse<String> first = post(body, header);
        HttpResponse<String> second = post(body, header);
        assertThat(first.statusCode()).isEqualTo(200);
        assertThat(first.body()).contains("UNKNOWN_CHARGE").doesNotContain("DUPLICATE");
        assertThat(second.statusCode()).isEqualTo(200);
        assertThat(second.body()).contains("DUPLICATE");
    }

    @Test
    void validButIrrelevantEventsAreAcknowledged() throws Exception {
        String body = "{\"id\":\"evt_other_" + UUID.randomUUID() + "\",\"type\":\"payout.paid\",\"data\":{\"orderRef\":\"" + UUID.randomUUID() + "\"}}";
        HttpResponse<String> r = post(body, WebhookSignature.sign(SECRET, Instant.now().getEpochSecond(), body));
        assertThat(r.statusCode()).isEqualTo(200);
        assertThat(r.body()).contains("NO_CHANGE");
        String notJson = "not json";
        assertThat(post(notJson, WebhookSignature.sign(SECRET, Instant.now().getEpochSecond(), notJson)).statusCode()).isEqualTo(400);
    }

    private static String event(String id) {
        return "{\"id\":\"" + id + "\",\"type\":\"charge.succeeded\",\"data\":{\"chargeId\":\"ch_x\",\"orderRef\":\"not-a-uuid\",\"amountMinor\":1,\"currency\":\"USD\",\"failureReason\":null}}";
    }

    private static HttpResponse<String> post(String body, String signature) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base() + "/webhooks/provider"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
        if (signature != null) {
            b.header(WebhookSignature.HEADER, signature);
        }
        return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }
}
