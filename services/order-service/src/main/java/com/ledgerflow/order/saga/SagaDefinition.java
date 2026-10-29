package com.ledgerflow.order.saga;

import com.ledgerflow.events.EventEnvelope;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Declarative description of a saga: an ordered list of steps, each with a command, the reply types that mean
 * success or failure, an optional compensating command, a timeout and a retry budget.
 * Built once at startup; the orchestrator interprets it against the persisted {@link SagaInstance}.
 */
public record SagaDefinition(String type, List<Step> steps, Consumer<SagaContext> onCompleted,
                             Consumer<SagaContext> onCompensated, Consumer<SagaContext> onFailed) {

    public SagaDefinition {
        Objects.requireNonNull(type);
        steps = List.copyOf(steps);
        if (steps.isEmpty()) {
            throw new IllegalArgumentException("a saga needs at least one step");
        }
    }

    /**
     * @param action          builds the command to send (re-built on every retry; must be idempotent at the receiver)
     * @param successEvents   reply types that complete the step
     * @param failureEvents   reply types that fail the step (start compensation)
     * @param compensation    builds the compensating command, or null if the step cannot be undone
     * @param compensatedEvents reply types that confirm the compensation
     * @param onSuccess       local effect in the same transaction (e.g. order -> PAID)
     * @param timeout         how long to wait for a reply before re-sending
     * @param maxAttempts     sends before giving up and compensating (use Integer.MAX_VALUE to retry forever)
     */
    public record Step(String name, Function<SagaContext, Object> action, Set<String> successEvents,
                       Set<String> failureEvents, Function<SagaContext, Object> compensation,
                       Set<String> compensatedEvents, BiConsumer<SagaContext, EventEnvelope> onSuccess,
                       Duration timeout, int maxAttempts) {

        public Step {
            Objects.requireNonNull(name);
            Objects.requireNonNull(action);
            successEvents = Set.copyOf(successEvents);
            failureEvents = Set.copyOf(failureEvents);
            compensatedEvents = Set.copyOf(compensatedEvents);
            if (compensation != null && compensatedEvents.isEmpty()) {
                throw new IllegalArgumentException("step " + name + " has a compensation but no completion event");
            }
            if (maxAttempts < 1) {
                throw new IllegalArgumentException("maxAttempts must be >= 1");
            }
        }

        public boolean compensable() {
            return compensation != null;
        }

        public static Builder named(String name) {
            return new Builder(name);
        }
    }

    /** Fluent builder so saga definitions read like the business process. */
    public static final class Builder {
        private final String name;
        private Function<SagaContext, Object> action;
        private Set<String> success = Set.of();
        private Set<String> failure = Set.of();
        private Function<SagaContext, Object> compensation;
        private Set<String> compensated = Set.of();
        private BiConsumer<SagaContext, EventEnvelope> onSuccess = (ctx, e) -> {
        };
        private Duration timeout = Duration.ofSeconds(30);
        private int maxAttempts = 3;

        private Builder(String name) {
            this.name = name;
        }

        public Builder send(Function<SagaContext, Object> command) {
            this.action = command;
            return this;
        }

        public Builder succeedsOn(String... eventTypes) {
            this.success = Set.of(eventTypes);
            return this;
        }

        public Builder failsOn(String... eventTypes) {
            this.failure = Set.of(eventTypes);
            return this;
        }

        public Builder compensateWith(Function<SagaContext, Object> command, String... completionEvents) {
            this.compensation = command;
            this.compensated = Set.of(completionEvents);
            return this;
        }

        public Builder onSuccess(BiConsumer<SagaContext, EventEnvelope> effect) {
            this.onSuccess = effect;
            return this;
        }

        public Builder timeout(Duration timeout, int maxAttempts) {
            this.timeout = timeout;
            this.maxAttempts = maxAttempts;
            return this;
        }

        public Step build() {
            return new Step(name, action, success, failure, compensation, compensated, onSuccess, timeout, maxAttempts);
        }
    }
}
