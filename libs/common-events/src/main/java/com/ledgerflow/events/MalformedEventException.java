package com.ledgerflow.events;

/**
 * The message cannot be understood (bad JSON, schema violation). Retrying will never fix it, so consumers send
 * it straight to the dead letter topic instead of burning retries.
 */
public class MalformedEventException extends RuntimeException {
    public MalformedEventException(String message) {
        super(message);
    }

    public MalformedEventException(String message, Throwable cause) {
        super(message, cause);
    }
}
