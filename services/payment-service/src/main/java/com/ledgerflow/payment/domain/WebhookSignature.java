package com.ledgerflow.payment.domain;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;

/**
 * Stripe-style webhook signatures: header {@code LedgerFlow-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256>}
 * where the HMAC is computed over {@code "<t>.<raw body>"} with a shared secret.
 *
 * <ul>
 *   <li>HMAC proves the sender knows the secret and the body was not modified.</li>
 *   <li>Signing the timestamp and rejecting old ones stops an attacker from replaying a captured request later.</li>
 *   <li>The comparison is constant-time ({@link MessageDigest#isEqual}) so timing reveals nothing.</li>
 * </ul>
 */
public final class WebhookSignature {

    public static final String HEADER = "LedgerFlow-Signature";

    public enum Result { VALID, MALFORMED, BAD_SIGNATURE, TIMESTAMP_OUT_OF_TOLERANCE }

    public static String sign(String secret, long timestampSeconds, String body) {
        return "t=" + timestampSeconds + ",v1=" + hmac(secret, timestampSeconds + "." + body);
    }

    public static Result verify(String secret, String header, String body, Instant now, Duration tolerance) {
        if (header == null || header.isBlank()) {
            return Result.MALFORMED;
        }
        Long timestamp = null;
        String signature = null;
        for (String part : header.split(",")) {
            String[] kv = part.trim().split("=", 2);
            if (kv.length != 2) {
                continue;
            }
            if (kv[0].equals("t")) {
                try {
                    timestamp = Long.parseLong(kv[1]);
                } catch (NumberFormatException e) {
                    return Result.MALFORMED;
                }
            } else if (kv[0].equals("v1")) {
                signature = kv[1];
            }
        }
        if (timestamp == null || signature == null) {
            return Result.MALFORMED;
        }
        String expected = hmac(secret, timestamp + "." + body);
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), signature.getBytes(StandardCharsets.UTF_8))) {
            return Result.BAD_SIGNATURE;
        }
        long age = Math.abs(now.getEpochSecond() - timestamp);
        if (age > tolerance.toSeconds()) {
            return Result.TIMESTAMP_OUT_OF_TOLERANCE;
        }
        return Result.VALID;
    }

    private static String hmac(String secret, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }

    private WebhookSignature() {
    }
}
