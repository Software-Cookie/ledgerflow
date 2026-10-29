package com.ledgerflow.payment.application;

/** A refund was requested while the charge is still settling. Retryable: the retry topics try again later. */
public class PaymentStillProcessingException extends RuntimeException {
    public PaymentStillProcessingException(String message) {
        super(message);
    }
}
