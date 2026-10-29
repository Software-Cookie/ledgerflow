package com.ledgerflow.payment.application;

import com.ledgerflow.events.EventEnvelope;
import com.ledgerflow.events.messages.PaymentMessages.PaymentFailed;
import com.ledgerflow.events.messages.PaymentMessages.PaymentRefunded;
import com.ledgerflow.events.messages.PaymentMessages.PaymentSucceeded;
import com.ledgerflow.inbox.Inbox;
import com.ledgerflow.outbox.OutboxPublisher;
import com.ledgerflow.payment.domain.Payment;
import com.ledgerflow.payment.domain.PaymentRepository;
import com.ledgerflow.payment.provider.MockPaymentProvider;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

/**
 * Transaction boundaries for payments. The provider is NEVER called inside one of these transactions:
 * <pre>
 *   tx 1  start(): insert PROCESSING row (or find the existing one)            -- commit
 *   ----  provider.charge(key = order:&lt;id&gt;:charge)                            -- slow, remote, may time out
 *   tx 2  completeCharge(): apply result + inbox row + reply event (outbox)   -- commit
 * </pre>
 * If the process dies between the steps, the redelivered command finds the PROCESSING row and calls the provider
 * again with the same key; the provider returns the same charge. No path creates a second charge.
 */
@Service
public class PaymentService {

    /** What tx 1 of a refund decided. */
    public enum RefundStep { NEEDS_PROVIDER_REFUND, ANSWERED, DUPLICATE, STILL_PROCESSING }

    private final PaymentRepository payments;
    private final OutboxPublisher outbox;
    private final Inbox inbox;
    private final MeterRegistry meters;

    public PaymentService(PaymentRepository payments, OutboxPublisher outbox, Inbox inbox, MeterRegistry meters) {
        this.payments = payments;
        this.outbox = outbox;
        this.inbox = inbox;
        this.meters = meters;
    }

    /** tx 1: returns the payment for this order, creating it as PROCESSING if new. */
    @Transactional
    public Payment start(UUID orderId, UUID sagaId, String customerId, long amountMinor, String currency, Payment.Source source) {
        Optional<Payment> existing = payments.lockByOrderId(orderId);
        if (existing.isPresent()) {
            return existing.get();
        }
        return payments.saveAndFlush(Payment.processing(orderId, sagaId, customerId, amountMinor, currency, source));
    }

    /**
     * tx 2 of a saga charge: apply the provider result, record the inbox row and publish the reply.
     * Whoever moves the payment out of PROCESSING publishes the reply; a command that finds it already final
     * (a re-sent command) publishes the current answer again, because the saga may still be waiting for it.
     *
     * @param charge provider result, or null if the payment was already final before calling the provider
     * @return false if this command event was already processed (duplicate)
     */
    @Transactional
    public boolean completeCharge(UUID orderId, MockPaymentProvider.Charge charge, String consumer, EventEnvelope cause) {
        if (!inbox.markProcessed(consumer, cause.eventId(), cause.eventType())) {
            return false;
        }
        Payment payment = payments.lockByOrderId(orderId).orElseThrow();
        boolean wasFinal = payment.isFinal();
        boolean transitioned = charge != null && apply(payment, charge);
        if (transitioned || wasFinal) {
            publish(payment, chargeAnswer(payment, sagaOf(cause, payment)), cause.eventId().toString(), sagaOf(cause, payment));
        }
        return true;
    }

    /** API payments (no saga): apply the provider result synchronously. */
    @Transactional
    public Payment completeApiCharge(UUID orderId, MockPaymentProvider.Charge charge) {
        Payment payment = payments.lockByOrderId(orderId).orElseThrow();
        apply(payment, charge);
        return payment;
    }

    /** Webhook / reconciler: settle a PROCESSING payment and publish the reply exactly when it transitions. */
    @Transactional
    public boolean settle(UUID orderId, MockPaymentProvider.Charge charge, String causationId) {
        Optional<Payment> locked = payments.lockByOrderId(orderId);
        if (locked.isEmpty()) {
            return false;
        }
        Payment payment = locked.get();
        boolean changed = apply(payment, charge);
        if (changed) {
            publish(payment, chargeAnswer(payment, payment.getSagaId()), causationId, payment.getSagaId());
        }
        return changed;
    }

    /**
     * tx 1 of a refund. Answers immediately whenever no money has to move: no payment yet (tombstone),
     * failed payment, or already refunded. Otherwise the caller calls the provider and then {@link #completeRefund}.
     */
    @Transactional
    public RefundStep startRefund(UUID orderId, UUID sagaId, String reason, String consumer, EventEnvelope cause) {
        Optional<Payment> locked = payments.lockByOrderId(orderId);
        if (locked.isPresent() && locked.get().getStatus() == Payment.Status.SUCCEEDED) {
            return RefundStep.NEEDS_PROVIDER_REFUND;
        }
        if (locked.isPresent() && locked.get().getStatus() == Payment.Status.PROCESSING) {
            return RefundStep.STILL_PROCESSING;
        }
        if (!inbox.markProcessed(consumer, cause.eventId(), cause.eventType())) {
            return RefundStep.DUPLICATE;
        }
        Payment payment = locked.orElseGet(() -> payments.saveAndFlush(Payment.cancelledTombstone(orderId, sagaId, reason)));
        publish(payment, refundAnswer(payment, sagaId), cause.eventId().toString(), sagaId);
        return RefundStep.ANSWERED;
    }

    /** tx 2 of a refund, after the provider refunded. */
    @Transactional
    public boolean completeRefund(UUID orderId, UUID sagaId, String consumer, EventEnvelope cause) {
        if (!inbox.markProcessed(consumer, cause.eventId(), cause.eventType())) {
            return false;
        }
        Payment payment = payments.lockByOrderId(orderId).orElseThrow();
        if (payment.getStatus() == Payment.Status.SUCCEEDED) {
            payment.markRefunded();
            payments.saveAndFlush(payment);
            meters.counter("ledgerflow.payment.refunds").increment();
        }
        publish(payment, refundAnswer(payment, sagaId), cause.eventId().toString(), sagaId);
        return true;
    }

    /** Applies a provider state to a PROCESSING payment. Returns true if it became final now. */
    private boolean apply(Payment payment, MockPaymentProvider.Charge charge) {
        if (payment.isFinal()) {
            return false;
        }
        if (payment.getProviderChargeId() == null) {
            payment.attachCharge(charge.id());
        }
        boolean changed = switch (charge.status()) {
            case "SUCCEEDED" -> payment.succeed(charge.id());
            case "FAILED" -> payment.fail(charge.failureReason() == null ? "declined" : charge.failureReason());
            default -> false; // PENDING: the webhook (or the reconciler) will finish it
        };
        payments.saveAndFlush(payment);
        if (changed) {
            meters.counter("ledgerflow.payment.charges", "status", payment.getStatus().name()).increment();
        }
        return changed;
    }

    /** Answer to a ChargePayment command for the payment's current state (null while PROCESSING). */
    static Object chargeAnswer(Payment p, UUID saga) {
        return switch (p.getStatus()) {
            case SUCCEEDED -> new PaymentSucceeded(saga, p.getOrderId(), p.getId(), p.getProviderChargeId(),
                    p.getAmountMinor(), p.getCurrency());
            case FAILED -> new PaymentFailed(saga, p.getOrderId(), p.getFailureReason());
            case CANCELLED -> new PaymentFailed(saga, p.getOrderId(), "PAYMENT_CANCELLED");
            case REFUNDED -> new PaymentFailed(saga, p.getOrderId(), "PAYMENT_ALREADY_REFUNDED");
            case PROCESSING -> null;
        };
    }

    /** Answer to a RefundPayment command: always a PaymentRefunded, with 0 when no money had moved. */
    static Object refundAnswer(Payment p, UUID saga) {
        return switch (p.getStatus()) {
            case REFUNDED -> new PaymentRefunded(saga, p.getOrderId(), p.getId(), p.getRefundedMinor(), p.getCurrency());
            case FAILED -> new PaymentRefunded(saga, p.getOrderId(), p.getId(), 0, p.getCurrency());
            case CANCELLED -> new PaymentRefunded(saga, p.getOrderId(), null, 0, null);
            case SUCCEEDED, PROCESSING -> null;
        };
    }

    /**
     * Replies are correlated to the saga that SENT the command being answered (a refund saga is a different saga
     * from the charge saga). Only webhook/reconciler settlements answer the saga stored on the payment.
     */
    private void publish(Payment p, Object payload, String causationId, UUID saga) {
        if (payload == null || p.getSource() != Payment.Source.ORDER) {
            return; // API payments have no saga waiting for an answer
        }
        outbox.publish("Payment", p.getOrderId().toString(), 0, payload, saga == null ? null : saga.toString(), causationId);
    }

    private static UUID sagaOf(EventEnvelope cause, Payment p) {
        try {
            return cause.correlationId() == null ? p.getSagaId() : UUID.fromString(cause.correlationId());
        } catch (IllegalArgumentException e) {
            return p.getSagaId();
        }
    }
}
