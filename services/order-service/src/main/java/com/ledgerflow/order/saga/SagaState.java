package com.ledgerflow.order.saga;

public enum SagaState {
    /** Executing forward steps; {@code stepIndex} is the step whose reply we are waiting for. */
    RUNNING,
    /** Undoing completed steps in reverse; {@code stepIndex} is the step being compensated. */
    COMPENSATING,
    /** All steps succeeded. */
    COMPLETED,
    /** A step failed and every completed step was compensated: the world is back to "nothing happened". */
    COMPENSATED,
    /** A step failed after an irreversible step: needs a human (alerted). */
    FAILED;

    public boolean isTerminal() {
        return this == COMPLETED || this == COMPENSATED || this == FAILED;
    }
}
