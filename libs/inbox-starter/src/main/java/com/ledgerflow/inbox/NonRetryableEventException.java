package com.ledgerflow.inbox;

/** Throw from a handler when retrying cannot help (invalid data). The message goes straight to the DLQ. */
public class NonRetryableEventException extends RuntimeException {
    public NonRetryableEventException(String message) {
        super(message);
    }

    public NonRetryableEventException(String message, Throwable cause) {
        super(message, cause);
    }
}
