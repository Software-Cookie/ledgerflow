package com.ledgerflow.events.messages;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Commands handled by inventory-service and the events it publishes. */
public final class InventoryMessages {

    public record StockLine(String sku, int quantity, long unitPriceMinor) {
    }

    /** Command: reserve every line or nothing (all-or-nothing). */
    public record ReserveStock(UUID sagaId, UUID orderId, String currency, List<StockLine> items) {
    }

    /** Command (compensation or refund restock). Safe to send even if nothing was reserved. */
    public record ReleaseStock(UUID sagaId, UUID orderId, String reason) {
    }

    public record StockReserved(UUID sagaId, UUID orderId, Instant reservedAt) {
    }

    public record StockRejected(UUID sagaId, UUID orderId, String reason) {
    }

    /** {@code released=false} means there was nothing to release (a tombstone now blocks a late reserve). */
    public record StockReleased(UUID sagaId, UUID orderId, boolean released) {
    }

    private InventoryMessages() {
    }
}
