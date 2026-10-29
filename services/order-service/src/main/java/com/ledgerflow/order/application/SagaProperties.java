package com.ledgerflow.order.application;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/** Step timeouts and retry budgets of the order sagas. */
@ConfigurationProperties("ledgerflow.saga")
public record SagaProperties(Duration reserveTimeout, Duration chargeTimeout, Duration ledgerTimeout,
                             Integer maxAttempts, Duration timeoutScanInterval) {

    public SagaProperties {
        reserveTimeout = reserveTimeout == null ? Duration.ofSeconds(15) : reserveTimeout;
        chargeTimeout = chargeTimeout == null ? Duration.ofSeconds(30) : chargeTimeout;
        ledgerTimeout = ledgerTimeout == null ? Duration.ofSeconds(15) : ledgerTimeout;
        maxAttempts = maxAttempts == null ? 3 : maxAttempts;
        timeoutScanInterval = timeoutScanInterval == null ? Duration.ofSeconds(1) : timeoutScanInterval;
    }
}
