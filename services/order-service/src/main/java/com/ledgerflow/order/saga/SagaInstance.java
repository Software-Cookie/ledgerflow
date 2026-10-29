package com.ledgerflow.order.saga;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import org.springframework.data.domain.Persistable;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/** The persisted state of one running saga. All mutation goes through {@link SagaOrchestrator}. */
@Entity
@Table(name = "saga_instance")
public class SagaInstance implements Persistable<UUID> {

    @Id
    private UUID id;
    @Column(name = "saga_type")
    private String type;
    @Column(name = "aggregate_id")
    private String aggregateId;
    @Enumerated(EnumType.STRING)
    private SagaState state;
    @Column(name = "step_index")
    private int stepIndex;
    @Column(name = "step_name")
    private String stepName;
    private int attempts;
    @Column(name = "deadline_at")
    private Instant deadlineAt;
    @Column(name = "failure_reason")
    private String failureReason;
    private boolean irreversible;
    @Column(name = "created_at")
    private Instant createdAt;
    @Column(name = "updated_at")
    private Instant updatedAt;
    @Column(name = "completed_at")
    private Instant completedAt;
    @Transient
    private boolean isNew;

    protected SagaInstance() {
    }

    static SagaInstance start(UUID id, String type, String aggregateId, String firstStep, Instant now) {
        SagaInstance s = new SagaInstance();
        s.id = id;
        s.type = type;
        s.aggregateId = aggregateId;
        s.state = SagaState.RUNNING;
        s.stepIndex = 0;
        s.stepName = firstStep;
        s.attempts = 0;
        s.createdAt = now;
        s.updatedAt = now;
        s.isNew = true;
        return s;
    }

    void moveTo(SagaState state, int stepIndex, String stepName, Instant now) {
        this.state = state;
        this.stepIndex = stepIndex;
        this.stepName = stepName;
        this.attempts = 0;
        this.updatedAt = now;
    }

    void sent(Instant now, Duration timeout) {
        this.attempts++;
        this.deadlineAt = now.plus(timeout);
        this.updatedAt = now;
    }

    void finish(SagaState terminal, Instant now) {
        this.state = terminal;
        this.deadlineAt = null;
        this.completedAt = now;
        this.updatedAt = now;
    }

    void fail(String reason) {
        if (this.failureReason == null) {
            this.failureReason = reason;
        }
    }

    void markIrreversible() {
        this.irreversible = true;
    }

    public Duration elapsed(Instant now) {
        return Duration.between(createdAt, now);
    }

    @Override
    public UUID getId() { return id; }

    @Override
    public boolean isNew() { return isNew; }

    public String getType() { return type; }
    public String getAggregateId() { return aggregateId; }
    public SagaState getState() { return state; }
    public int getStepIndex() { return stepIndex; }
    public String getStepName() { return stepName; }
    public int getAttempts() { return attempts; }
    public Instant getDeadlineAt() { return deadlineAt; }
    public String getFailureReason() { return failureReason; }
    public boolean isIrreversible() { return irreversible; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public Instant getCompletedAt() { return completedAt; }
}
