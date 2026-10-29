package com.ledgerflow.payment.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;
import java.util.UUID;

/**
 * Our record of a payment and its state machine:
 * <pre>
 *   PROCESSING --provider ok--> SUCCEEDED --refund--> REFUNDED
 *       \--provider declined--> FAILED
 *   (no payment) --refund first--> CANCELLED (tombstone: a late charge is refused)
 * </pre>
 */
@Entity
@Table(name = "payment")
public class Payment {

    public enum Status { PROCESSING, SUCCEEDED, FAILED, REFUNDED, CANCELLED }

    public enum Source { ORDER, API }

    @Id
    private UUID id;
    @Column(name = "order_id")
    private UUID orderId;
    @Column(name = "saga_id")
    private UUID sagaId;
    @Column(name = "customer_id")
    private String customerId;
    @Column(name = "amount_minor")
    private long amountMinor;
    private String currency;
    @Enumerated(EnumType.STRING)
    private Status status;
    @Enumerated(EnumType.STRING)
    private Source source;
    @Column(name = "provider_charge_id")
    private String providerChargeId;
    @Column(name = "failure_reason")
    private String failureReason;
    @Column(name = "refunded_minor")
    private long refundedMinor;
    @Version
    private long version;
    @Column(name = "created_at")
    private Instant createdAt;
    @Column(name = "updated_at")
    private Instant updatedAt;

    protected Payment() {
    }

    private Payment(UUID orderId, UUID sagaId, String customerId, long amountMinor, String currency, Status status, Source source) {
        this.id = UUID.randomUUID();
        this.orderId = orderId;
        this.sagaId = sagaId;
        this.customerId = customerId;
        this.amountMinor = amountMinor;
        this.currency = currency;
        this.status = status;
        this.source = source;
        this.createdAt = Instant.now();
        this.updatedAt = createdAt;
    }

    public static Payment processing(UUID orderId, UUID sagaId, String customerId, long amountMinor, String currency, Source source) {
        if (amountMinor <= 0) {
            throw new IllegalArgumentException("amount must be positive");
        }
        return new Payment(orderId, sagaId, customerId, amountMinor, currency, Status.PROCESSING, source);
    }

    public static Payment cancelledTombstone(UUID orderId, UUID sagaId, String reason) {
        Payment p = new Payment(orderId, sagaId, "unknown", 0, "USD", Status.CANCELLED, Source.ORDER);
        p.failureReason = "refund before charge: " + reason;
        return p;
    }

    /** Provider idempotency key derived from the order (not from this row): no retry path can create a second charge. */
    public String chargeKey() {
        return "order:" + orderId + ":charge";
    }

    public String refundKey() {
        return "order:" + orderId + ":refund";
    }

    public void attachCharge(String chargeId) {
        this.providerChargeId = chargeId;
        touch();
    }

    public boolean succeed(String chargeId) {
        if (status != Status.PROCESSING) {
            return false;
        }
        status = Status.SUCCEEDED;
        providerChargeId = chargeId;
        touch();
        return true;
    }

    public boolean fail(String reason) {
        if (status != Status.PROCESSING) {
            return false;
        }
        status = Status.FAILED;
        failureReason = reason;
        touch();
        return true;
    }

    public void markRefunded() {
        if (status != Status.SUCCEEDED) {
            throw new IllegalStateException("Only a SUCCEEDED payment can be refunded, was " + status);
        }
        status = Status.REFUNDED;
        refundedMinor = amountMinor;
        touch();
    }

    public boolean isFinal() {
        return status != Status.PROCESSING;
    }

    private void touch() {
        updatedAt = Instant.now();
    }

    public UUID getId() { return id; }
    public UUID getOrderId() { return orderId; }
    public UUID getSagaId() { return sagaId; }
    public String getCustomerId() { return customerId; }
    public long getAmountMinor() { return amountMinor; }
    public String getCurrency() { return currency; }
    public Status getStatus() { return status; }
    public Source getSource() { return source; }
    public String getProviderChargeId() { return providerChargeId; }
    public String getFailureReason() { return failureReason; }
    public long getRefundedMinor() { return refundedMinor; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
