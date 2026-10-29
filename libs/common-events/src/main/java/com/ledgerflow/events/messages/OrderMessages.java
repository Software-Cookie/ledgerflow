package com.ledgerflow.events.messages;

import java.util.List;
import java.util.UUID;

/** Events published by order-service for read models and notifications. */
public final class OrderMessages {

    public record OrderItem(String sku, int quantity, long unitPriceMinor) {
    }

    /**
     * Full snapshot of the order after every transition (event-carried state transfer), so a consumer never has
     * to call order-service. Ordering and duplicates are handled with the envelope's aggregateVersion.
     *
     * <p>Schema v2 added {@code customerEmail} (optional). v1 consumers ignore it; v2 consumers fall back to a
     * default when it is missing. That is backward AND forward compatible.</p>
     */
    public record OrderStatusChanged(
            UUID orderId,
            String customerId,
            String customerEmail,
            String merchantId,
            String status,
            String previousStatus,
            long amountMinor,
            String currency,
            List<OrderItem> items,
            String reason) {
    }

    private OrderMessages() {
    }
}
