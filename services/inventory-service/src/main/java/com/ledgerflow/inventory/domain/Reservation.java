package com.ledgerflow.inventory.domain;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import org.springframework.data.domain.Persistable;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * One reservation per order (the order id is the primary key, which makes reserve idempotent).
 * A RELEASED reservation with no lines is a tombstone: the release arrived before the reserve.
 */
@Entity
@Table(name = "reservation")
public class Reservation implements Persistable<UUID> {

    public enum Status { RESERVED, RELEASED, REJECTED }

    @Embeddable
    public record Line(String sku, int quantity) {
    }

    @Id
    @Column(name = "order_id")
    private UUID orderId;
    @Column(name = "saga_id")
    private UUID sagaId;
    @Enumerated(EnumType.STRING)
    private Status status;
    private String reason;
    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "reservation_line", joinColumns = @JoinColumn(name = "order_id"))
    private List<Line> lines = new ArrayList<>();
    @Column(name = "created_at")
    private Instant createdAt;
    @Column(name = "updated_at")
    private Instant updatedAt;
    @Transient
    private boolean isNew;

    protected Reservation() {
    }

    private Reservation(UUID orderId, UUID sagaId, Status status, String reason, List<Line> lines) {
        this.orderId = orderId;
        this.sagaId = sagaId;
        this.status = status;
        this.reason = reason;
        this.lines = new ArrayList<>(lines);
        this.createdAt = Instant.now();
        this.updatedAt = createdAt;
        this.isNew = true;
    }

    public static Reservation reserved(UUID orderId, UUID sagaId, List<Line> lines) {
        return new Reservation(orderId, sagaId, Status.RESERVED, null, lines);
    }

    public static Reservation rejected(UUID orderId, UUID sagaId, String reason) {
        return new Reservation(orderId, sagaId, Status.REJECTED, reason, List.of());
    }

    public static Reservation tombstone(UUID orderId, UUID sagaId, String reason) {
        return new Reservation(orderId, sagaId, Status.RELEASED, "released before reserve: " + reason, List.of());
    }

    public void markReleased(String why) {
        if (status != Status.RESERVED) {
            throw new IllegalStateException("Only a RESERVED reservation can be released, was " + status);
        }
        status = Status.RELEASED;
        reason = why;
        updatedAt = Instant.now();
    }

    @Override
    public UUID getId() {
        return orderId;
    }

    @Override
    public boolean isNew() {
        return isNew;
    }

    public UUID getOrderId() { return orderId; }
    public UUID getSagaId() { return sagaId; }
    public Status getStatus() { return status; }
    public String getReason() { return reason; }
    public List<Line> getLines() { return List.copyOf(lines); }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
