package com.ledgerflow.payment.domain;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static com.ledgerflow.payment.domain.WebhookSignature.Result.BAD_SIGNATURE;
import static com.ledgerflow.payment.domain.WebhookSignature.Result.MALFORMED;
import static com.ledgerflow.payment.domain.WebhookSignature.Result.TIMESTAMP_OUT_OF_TOLERANCE;
import static com.ledgerflow.payment.domain.WebhookSignature.Result.VALID;
import static org.assertj.core.api.Assertions.assertThat;

class WebhookSignatureTest {

    private static final String SECRET = "whsec_test";
    private static final Duration TOLERANCE = Duration.ofMinutes(5);
    private final Instant now = Instant.parse("2026-10-29T12:00:00Z");
    private final String body = "{\"id\":\"evt_1\",\"type\":\"charge.succeeded\"}";

    @Test
    void validSignatureVerifies() {
        String header = WebhookSignature.sign(SECRET, now.getEpochSecond(), body);
        assertThat(header).startsWith("t=" + now.getEpochSecond() + ",v1=");
        assertThat(WebhookSignature.verify(SECRET, header, body, now, TOLERANCE)).isEqualTo(VALID);
    }

    @Test
    void tamperedBodyOrWrongSecretIsRejected() {
        String header = WebhookSignature.sign(SECRET, now.getEpochSecond(), body);
        assertThat(WebhookSignature.verify(SECRET, header, body.replace("succeeded", "failed"), now, TOLERANCE)).isEqualTo(BAD_SIGNATURE);
        assertThat(WebhookSignature.verify("whsec_other", header, body, now, TOLERANCE)).isEqualTo(BAD_SIGNATURE);
    }

    @Test
    void replayedOldRequestIsRejectedEvenWithAValidSignature() {
        long tenMinutesAgo = now.minusSeconds(600).getEpochSecond();
        String header = WebhookSignature.sign(SECRET, tenMinutesAgo, body);
        assertThat(WebhookSignature.verify(SECRET, header, body, now, TOLERANCE)).isEqualTo(TIMESTAMP_OUT_OF_TOLERANCE);
        // an attacker cannot just bump t=: the timestamp is part of the signed payload
        String forged = header.replace("t=" + tenMinutesAgo, "t=" + now.getEpochSecond());
        assertThat(WebhookSignature.verify(SECRET, forged, body, now, TOLERANCE)).isEqualTo(BAD_SIGNATURE);
    }

    @Test
    void malformedHeaders() {
        assertThat(WebhookSignature.verify(SECRET, null, body, now, TOLERANCE)).isEqualTo(MALFORMED);
        assertThat(WebhookSignature.verify(SECRET, " ", body, now, TOLERANCE)).isEqualTo(MALFORMED);
        assertThat(WebhookSignature.verify(SECRET, "v1=abc", body, now, TOLERANCE)).isEqualTo(MALFORMED);
        assertThat(WebhookSignature.verify(SECRET, "t=notanumber,v1=abc", body, now, TOLERANCE)).isEqualTo(MALFORMED);
        assertThat(WebhookSignature.verify(SECRET, "t=1,junk", body, now, TOLERANCE)).isEqualTo(MALFORMED);
    }
}
