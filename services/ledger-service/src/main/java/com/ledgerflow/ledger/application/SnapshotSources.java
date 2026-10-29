package com.ledgerflow.ledger.application;

import com.ledgerflow.events.internal.ReconciliationSnapshots.OrderSnapshot;
import com.ledgerflow.events.internal.ReconciliationSnapshots.PaymentSnapshot;

import java.util.List;

/** Ports for the data reconciliation compares against. HTTP adapters live in the integration package. */
public final class SnapshotSources {

    public interface Orders {
        List<OrderSnapshot> orders();
    }

    public interface Payments {
        List<PaymentSnapshot> payments();
    }

    private SnapshotSources() {
    }
}
