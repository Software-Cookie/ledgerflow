package com.ledgerflow.ledger.domain;

public enum EntryKind {
    /** Customer paid: money in, owed to merchant minus our fee. */
    CAPTURE,
    /** Customer refunded after the order was confirmed. */
    REFUND,
    /** Exact mirror of a CAPTURE, used by saga compensation. The ledger is never edited, only reversed. */
    REVERSAL
}
