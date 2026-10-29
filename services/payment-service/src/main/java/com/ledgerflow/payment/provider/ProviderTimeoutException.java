package com.ledgerflow.payment.provider;

/**
 * The provider did not answer in time. The charge MAY have happened. The only safe reaction is to retry with the
 * same idempotency key - never with a new one.
 */
public class ProviderTimeoutException extends RuntimeException {
    public ProviderTimeoutException(String message) {
        super(message);
    }
}
