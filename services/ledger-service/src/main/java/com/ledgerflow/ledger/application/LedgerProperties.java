package com.ledgerflow.ledger.application;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties("ledgerflow.ledger")
public record LedgerProperties(Integer platformFeeBps, Reconciliation reconciliation) {

    public LedgerProperties {
        platformFeeBps = platformFeeBps == null ? 290 : platformFeeBps;
        reconciliation = reconciliation == null ? new Reconciliation(null, null, null, null, null, null) : reconciliation;
    }

    /**
     * @param grace          orders changed more recently than this are in flight and skipped
     * @param stuckThreshold non-final orders older than this are reported as stuck
     */
    public record Reconciliation(Boolean enabled, Duration interval, Duration grace, Duration stuckThreshold,
                                 String orderServiceUrl, String paymentServiceUrl) {
        public Reconciliation {
            enabled = enabled == null || enabled;
            interval = interval == null ? Duration.ofMinutes(5) : interval;
            grace = grace == null ? Duration.ofSeconds(30) : grace;
            stuckThreshold = stuckThreshold == null ? Duration.ofMinutes(10) : stuckThreshold;
            orderServiceUrl = orderServiceUrl == null ? "http://localhost:8081" : orderServiceUrl;
            paymentServiceUrl = paymentServiceUrl == null ? "http://localhost:8083" : paymentServiceUrl;
        }
    }
}
