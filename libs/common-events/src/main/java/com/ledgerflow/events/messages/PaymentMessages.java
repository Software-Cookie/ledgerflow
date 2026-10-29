package com.ledgerflow.events.messages;

import java.util.UUID;

/** Commands handled by payment-service and the events it publishes. */
public final class PaymentMessages {

    public record ChargePayment(UUID sagaId, UUID orderId, String customerId, long amountMinor, String currency) {
    }

    /** Command (compensation or customer refund). Safe to send even if no charge happened. */
    public record RefundPayment(UUID sagaId, UUID orderId, String reason) {
    }

    public record PaymentSucceeded(UUID sagaId, UUID orderId, UUID paymentId, String providerChargeId,
                                   long amountMinor, String currency) {
    }

    public record PaymentFailed(UUID sagaId, UUID orderId, String reason) {
    }

    /** {@code amountMinor = 0} and {@code paymentId = null} when nothing had been charged. */
    public record PaymentRefunded(UUID sagaId, UUID orderId, UUID paymentId, long amountMinor, String currency) {
    }

    private PaymentMessages() {
    }
}
