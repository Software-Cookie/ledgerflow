package com.ledgerflow.ledger.application;

import java.util.UUID;

public sealed interface PostingResult {

    /** {@code created=false}: the entry already existed (idempotent retry). */
    record Posted(UUID entryId, boolean created) implements PostingResult {
    }

    record Rejected(String reason) implements PostingResult {
    }

    /** {@code reversalEntryId=null}: nothing to reverse; a tombstone now blocks a late capture. */
    record Reversed(UUID reversalEntryId) implements PostingResult {
    }
}
