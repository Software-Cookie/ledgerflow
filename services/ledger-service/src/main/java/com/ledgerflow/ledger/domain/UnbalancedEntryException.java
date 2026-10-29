package com.ledgerflow.ledger.domain;

/** A journal entry that would break the double-entry invariant. This is always a programming error. */
public class UnbalancedEntryException extends IllegalArgumentException {
    public UnbalancedEntryException(String message) {
        super(message);
    }
}
