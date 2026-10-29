package com.ledgerflow.events.messages;

import java.util.UUID;

/** Commands handled by ledger-service and the events it publishes. */
public final class LedgerMessages {

    public static final String KIND_CAPTURE = "CAPTURE";
    public static final String KIND_REFUND = "REFUND";

    /** Command: post a double-entry journal for an order. {@code kind} is CAPTURE or REFUND. */
    public record PostLedgerEntry(UUID sagaId, UUID orderId, String kind, String customerId, String merchantId,
                                  long amountMinor, String currency) {
    }

    /** Command (compensation): post a reversing entry for the order's CAPTURE. Safe if none exists. */
    public record ReverseLedgerEntry(UUID sagaId, UUID orderId, String reason) {
    }

    public record LedgerEntryPosted(UUID sagaId, UUID orderId, UUID entryId, String kind) {
    }

    public record LedgerEntryRejected(UUID sagaId, UUID orderId, String kind, String reason) {
    }

    /** {@code reversalEntryId = null} when there was nothing to reverse. */
    public record LedgerEntryReversed(UUID sagaId, UUID orderId, UUID reversalEntryId) {
    }

    private LedgerMessages() {
    }
}
