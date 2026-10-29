package com.ledgerflow.payment.provider;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Initial mock-provider behaviour; can be changed at runtime through the admin API. */
@ConfigurationProperties("ledgerflow.provider")
public record ProviderProperties(Integer failurePercent, Integer timeoutPercent, Integer asyncPercent,
                                 Integer duplicateWebhooks, Integer latencyMs, Integer asyncDelayMs,
                                 String webhookUrl, String webhookSecret) {

    public ProviderProperties {
        failurePercent = failurePercent == null ? 0 : failurePercent;
        timeoutPercent = timeoutPercent == null ? 0 : timeoutPercent;
        asyncPercent = asyncPercent == null ? 0 : asyncPercent;
        duplicateWebhooks = duplicateWebhooks == null ? 0 : duplicateWebhooks;
        latencyMs = latencyMs == null ? 0 : latencyMs;
        asyncDelayMs = asyncDelayMs == null ? 1_000 : asyncDelayMs;
        webhookUrl = webhookUrl == null ? "http://localhost:8083/webhooks/provider" : webhookUrl;
        webhookSecret = webhookSecret == null ? "whsec_dev_only_change_me" : webhookSecret;
    }

    public ProviderSettings toSettings() {
        return new ProviderSettings(failurePercent, timeoutPercent, asyncPercent, duplicateWebhooks, latencyMs, asyncDelayMs);
    }
}
