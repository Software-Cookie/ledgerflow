package com.ledgerflow.events.internal;

import java.time.Instant;
import java.util.UUID;

/**
 * Internal HTTP contracts used by the reconciliation job (ledger-service) to compare its books with the
 * order and payment services. Served under {@code /internal/reconciliation/...}, never exposed by the gateway.
 */
public final class ReconciliationSnapshots {

    public record OrderSnapshot(UUID orderId, String status, long amountMinor, String currency, Instant updatedAt) {
    }

    /**
     * @param capturedMinor        sum of successful charges recorded by payment-service
     * @param refundedMinor        sum of successful refunds
     * @param providerCharges      number of charges the provider actually made for this order (must be 0 or 1)
     * @param providerNetMinor     provider-side charged minus refunded (the money that really moved)
     */
    public record PaymentSnapshot(UUID orderId, long capturedMinor, long refundedMinor, int providerCharges,
                                  long providerNetMinor, String currency) {
    }

    private ReconciliationSnapshots() {
    }
}
