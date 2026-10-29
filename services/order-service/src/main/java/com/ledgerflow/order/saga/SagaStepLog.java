package com.ledgerflow.order.saga;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** One line of a saga's human-readable timeline. */
@Entity
@Table(name = "saga_step_log")
public class SagaStepLog {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "saga_id")
    private UUID sagaId;
    @Column(name = "step_name")
    private String stepName;
    private String action;
    private String detail;
    @Column(name = "created_at")
    private Instant createdAt;

    protected SagaStepLog() {
    }

    public SagaStepLog(UUID sagaId, String stepName, String action, String detail, Instant createdAt) {
        this.sagaId = sagaId;
        this.stepName = stepName;
        this.action = action;
        this.detail = detail;
        this.createdAt = createdAt;
    }

    public Long getId() { return id; }
    public UUID getSagaId() { return sagaId; }
    public String getStepName() { return stepName; }
    public String getAction() { return action; }
    public String getDetail() { return detail; }
    public Instant getCreatedAt() { return createdAt; }
}
