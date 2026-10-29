package com.ledgerflow.order.messaging;

import com.ledgerflow.events.EventEnvelope;
import com.ledgerflow.inbox.EventHandler;
import com.ledgerflow.order.saga.SagaOrchestrator;
import org.springframework.stereotype.Component;

import java.util.Set;

/** Feeds participants' replies into the orchestrator (inside the inbox transaction). */
@Component
public class SagaReplyHandler implements EventHandler {

    private final SagaOrchestrator orchestrator;

    public SagaReplyHandler(SagaOrchestrator orchestrator) {
        this.orchestrator = orchestrator;
    }

    @Override
    public Set<String> eventTypes() {
        return Set.of("StockReserved", "StockRejected", "StockReleased",
                "PaymentSucceeded", "PaymentFailed", "PaymentRefunded",
                "LedgerEntryPosted", "LedgerEntryRejected", "LedgerEntryReversed");
    }

    @Override
    public void handle(EventEnvelope event) {
        orchestrator.onReply(event);
    }
}
