package com.ledgerflow.order.saga;

import com.fasterxml.jackson.databind.JsonNode;
import com.ledgerflow.events.EventEnvelope;
import com.ledgerflow.observability.CrashPoints;
import com.ledgerflow.outbox.OutboxPublisher;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Interprets {@link SagaDefinition}s against persisted {@link SagaInstance}s. Built from scratch, no framework.
 *
 * <p><b>Crash safety.</b> Every transition (new state + the next command in the outbox + the timeline entry) is
 * written in the caller's single local transaction. The JVM can die at any instruction: either the whole transition
 * committed (the relay will publish the command) or none of it did (the reply is redelivered and handled again).</p>
 *
 * <p><b>Concurrency.</b> A reply locks its saga row ({@code SELECT ... FOR UPDATE}); the timeout scheduler uses
 * {@code FOR UPDATE SKIP LOCKED}. So a reply and a timeout for the same saga are never applied at the same time.</p>
 *
 * <p><b>Idempotence.</b> Duplicates are already removed by the inbox. Replies that do not match what the saga is
 * waiting for right now (late, stale, from an earlier attempt) are ignored and logged.</p>
 */
@Component
public class SagaOrchestrator {

    /** Crash points: kill the JVM right before / after a saga transition commits (see CrashPoints). */
    public static final String CRASH_START_BEFORE_COMMIT = "saga.start.before-commit";
    public static final String CRASH_START_AFTER_COMMIT = "saga.start.after-commit";
    public static final String CRASH_REPLY_BEFORE_COMMIT = "saga.reply.before-commit";
    public static final String CRASH_REPLY_AFTER_COMMIT = "saga.reply.after-commit";

    private static final Logger log = LoggerFactory.getLogger(SagaOrchestrator.class);
    private static final Duration MAX_COMPENSATION_BACKOFF = Duration.ofMinutes(5);

    private final Map<String, SagaDefinition> definitions = new HashMap<>();
    private final SagaInstanceRepository sagas;
    private final SagaStepLogRepository timeline;
    private final OutboxPublisher outbox;
    private final Clock clock;
    private final MeterRegistry meters;

    public SagaOrchestrator(List<SagaDefinition> definitions, SagaInstanceRepository sagas, SagaStepLogRepository timeline,
                            OutboxPublisher outbox, Clock clock, MeterRegistry meters) {
        definitions.forEach(d -> this.definitions.put(d.type(), d));
        this.sagas = sagas;
        this.timeline = timeline;
        this.outbox = outbox;
        this.clock = clock;
        this.meters = meters;
    }

    /** Starts a saga and sends its first command, in the caller's transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public SagaInstance start(String type, String aggregateId) {
        SagaDefinition def = definition(type);
        Instant now = clock.instant();
        SagaInstance saga = sagas.saveAndFlush(SagaInstance.start(UUID.randomUUID(), type, aggregateId, def.steps().get(0).name(), now));
        log(saga, def.steps().get(0).name(), "STARTED", "saga " + type);
        send(def, saga, def.steps().get(0), false, null, now);
        crashPoints(CRASH_START_BEFORE_COMMIT, CRASH_START_AFTER_COMMIT);
        return saga;
    }

    /** Applies a participant's reply. Called inside the inbox transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void onReply(EventEnvelope reply) {
        Optional<UUID> sagaId = sagaIdOf(reply);
        Optional<SagaInstance> locked = sagaId.flatMap(sagas::lockById);
        if (locked.isEmpty()) {
            log.warn("Reply {} ({}) does not belong to a known saga (correlation {})", reply.eventId(), reply.eventType(), reply.correlationId());
            return;
        }
        SagaInstance saga = locked.get();
        SagaDefinition def = definition(saga.getType());
        Instant now = clock.instant();
        if (saga.getState().isTerminal()) {
            log(saga, saga.getStepName(), "IGNORED", reply.eventType() + " after saga " + saga.getState());
            return;
        }
        SagaDefinition.Step step = def.steps().get(saga.getStepIndex());
        String type = reply.eventType();
        SagaContext ctx = new SagaContext(saga, now);

        if (saga.getState() == SagaState.RUNNING && step.successEvents().contains(type)) {
            log(saga, step.name(), "SUCCEEDED", type);
            step.onSuccess().accept(ctx, reply);
            advance(def, saga, reply, now);
        } else if (saga.getState() == SagaState.RUNNING && step.failureEvents().contains(type)) {
            String reason = step.name() + " failed: " + reasonOf(reply);
            log(saga, step.name(), "FAILED", reason);
            // the step did not take effect, so compensation starts at the previous step
            compensate(def, saga, saga.getStepIndex() - 1, reason, reply, now);
        } else if (saga.getState() == SagaState.COMPENSATING && step.compensatedEvents().contains(type)) {
            log(saga, step.name(), "COMPENSATED", type);
            nextCompensation(def, saga, saga.getStepIndex() - 1, reply, now);
        } else {
            log(saga, step.name(), "IGNORED", type + " while " + saga.getState() + " at " + step.name());
            return;
        }
        sagas.save(saga);
        crashPoints(CRASH_REPLY_BEFORE_COMMIT, CRASH_REPLY_AFTER_COMMIT);
    }

    /**
     * Handles sagas whose reply did not arrive in time: re-send the (idempotent) command, or - when the retry budget
     * is spent - compensate, INCLUDING the timed-out step, because it may have happened and only the reply was lost.
     */
    @Transactional
    public int processTimeouts(int limit) {
        Instant now = clock.instant();
        List<SagaInstance> due = sagas.lockDue(now, limit);
        for (SagaInstance saga : due) {
            SagaDefinition def = definition(saga.getType());
            SagaDefinition.Step step = def.steps().get(saga.getStepIndex());
            meters.counter("ledgerflow.saga.timeouts", "saga", saga.getType(), "step", step.name()).increment();
            if (saga.getState() == SagaState.COMPENSATING) {
                log(saga, step.name(), "RETRY", "compensation attempt " + (saga.getAttempts() + 1));
                send(def, saga, step, true, null, now);
            } else if (saga.getAttempts() < step.maxAttempts()) {
                log(saga, step.name(), "RETRY", "no reply after " + step.timeout().toSeconds() + "s, attempt " + (saga.getAttempts() + 1));
                send(def, saga, step, false, null, now);
            } else {
                String reason = step.name() + " timed out after " + saga.getAttempts() + " attempts";
                log(saga, step.name(), "TIMED_OUT", reason);
                compensate(def, saga, saga.getStepIndex(), reason, null, now);
            }
            sagas.save(saga);
        }
        return due.size();
    }

    private void advance(SagaDefinition def, SagaInstance saga, EventEnvelope cause, Instant now) {
        int next = saga.getStepIndex() + 1;
        if (next < def.steps().size()) {
            SagaDefinition.Step step = def.steps().get(next);
            saga.moveTo(SagaState.RUNNING, next, step.name(), now);
            send(def, saga, step, false, cause, now);
            return;
        }
        saga.finish(SagaState.COMPLETED, now);
        log(saga, saga.getStepName(), "COMPLETED", "in " + saga.elapsed(now).toMillis() + " ms");
        def.onCompleted().accept(new SagaContext(saga, now));
        recordDuration(saga, "completed", now);
    }

    private void compensate(SagaDefinition def, SagaInstance saga, int fromIndex, String reason, EventEnvelope cause, Instant now) {
        saga.fail(reason);
        meters.counter("ledgerflow.saga.compensations", "saga", saga.getType(), "step", saga.getStepName()).increment();
        nextCompensation(def, saga, fromIndex, cause, now);
    }

    /** Walks backwards from {@code fromIndex} to the next step that has a compensation, and sends it. */
    private void nextCompensation(SagaDefinition def, SagaInstance saga, int fromIndex, EventEnvelope cause, Instant now) {
        for (int i = fromIndex; i >= 0; i--) {
            SagaDefinition.Step step = def.steps().get(i);
            if (step.compensable()) {
                saga.moveTo(SagaState.COMPENSATING, i, step.name(), now);
                send(def, saga, step, true, cause, now);
                return;
            }
            saga.markIrreversible(); // a completed (or possibly completed) step that cannot be undone
        }
        SagaContext ctx = new SagaContext(saga, now);
        if (saga.isIrreversible()) {
            saga.finish(SagaState.FAILED, now);
            log(saga, saga.getStepName(), "SAGA_FAILED", "needs manual intervention: " + saga.getFailureReason());
            def.onFailed().accept(ctx);
            recordDuration(saga, "failed", now);
        } else {
            saga.finish(SagaState.COMPENSATED, now);
            log(saga, saga.getStepName(), "SAGA_COMPENSATED", saga.getFailureReason());
            def.onCompensated().accept(ctx);
            recordDuration(saga, "compensated", now);
        }
    }

    private void send(SagaDefinition def, SagaInstance saga, SagaDefinition.Step step, boolean compensation,
                      EventEnvelope cause, Instant now) {
        SagaContext ctx = new SagaContext(saga, now);
        Object command = compensation ? step.compensation().apply(ctx) : step.action().apply(ctx);
        Duration timeout = step.timeout();
        if (compensation && saga.getAttempts() > 0) {
            // compensations never give up, but back off so a dead participant is not flooded
            long factor = Math.min(saga.getAttempts() + 1L, 10L);
            timeout = timeout.multipliedBy(factor);
            if (timeout.compareTo(MAX_COMPENSATION_BACKOFF) > 0) {
                timeout = MAX_COMPENSATION_BACKOFF;
            }
        }
        saga.sent(now, timeout);
        outbox.publish("Order", saga.getAggregateId(), 0, command, saga.getId().toString(),
                cause == null ? null : cause.eventId().toString());
        log(saga, step.name(), compensation ? "COMPENSATE_SENT" : "COMMAND_SENT",
                command.getClass().getSimpleName() + " (attempt " + saga.getAttempts() + ")");
    }

    private void recordDuration(SagaInstance saga, String outcome, Instant now) {
        Timer.builder("ledgerflow.saga.duration").tag("saga", saga.getType()).tag("outcome", outcome)
                .publishPercentileHistogram().register(meters).record(saga.elapsed(now));
    }

    private void log(SagaInstance saga, String step, String action, String detail) {
        timeline.save(new SagaStepLog(saga.getId(), step, action, detail, clock.instant()));
    }

    private void crashPoints(String beforeCommit, String afterCommit) {
        CrashPoints.hit(beforeCommit);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    CrashPoints.hit(afterCommit);
                }
            });
        }
    }

    private SagaDefinition definition(String type) {
        SagaDefinition def = definitions.get(type);
        if (def == null) {
            throw new IllegalStateException("Unknown saga type " + type);
        }
        return def;
    }

    static Optional<UUID> sagaIdOf(EventEnvelope reply) {
        String raw = reply.correlationId();
        if (raw == null) {
            JsonNode node = reply.payload().get("sagaId");
            raw = node == null ? null : node.asText();
        }
        try {
            return raw == null ? Optional.empty() : Optional.of(UUID.fromString(raw));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static String reasonOf(EventEnvelope reply) {
        JsonNode reason = reply.payload().get("reason");
        return reason == null || reason.isNull() ? reply.eventType() : reason.asText();
    }
}
