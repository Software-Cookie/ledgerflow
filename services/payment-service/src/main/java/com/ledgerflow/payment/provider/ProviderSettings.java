package com.ledgerflow.payment.provider;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

/**
 * Chaos knobs of the mock provider. All rates are integer percents (0..100) - no floating point anywhere.
 *
 * @param failurePercent    charges declined ("card_declined")
 * @param timeoutPercent    charge succeeds at the provider but the response is lost (we see a timeout)
 * @param asyncPercent      charge returns PENDING and settles later, announced by webhook
 * @param duplicateWebhooks extra copies of every webhook (tests duplicate handling)
 * @param latencyMs         artificial latency of every provider call
 * @param asyncDelayMs      time until an async charge settles
 */
public record ProviderSettings(
        @Min(0) @Max(100) int failurePercent,
        @Min(0) @Max(100) int timeoutPercent,
        @Min(0) @Max(100) int asyncPercent,
        @Min(0) @Max(5) int duplicateWebhooks,
        @Min(0) @Max(10_000) int latencyMs,
        @Min(0) @Max(120_000) int asyncDelayMs) {

    public static ProviderSettings reliable() {
        return new ProviderSettings(0, 0, 0, 0, 0, 1_000);
    }
}
