package com.ledgerflow.ledger.messaging;

import com.ledgerflow.events.EventEnvelope;
import com.ledgerflow.events.messages.LedgerMessages;
import com.ledgerflow.events.messages.LedgerMessages.LedgerEntryPosted;
import com.ledgerflow.events.messages.LedgerMessages.LedgerEntryRejected;
import com.ledgerflow.events.messages.LedgerMessages.LedgerEntryReversed;
import com.ledgerflow.events.messages.LedgerMessages.PostLedgerEntry;
import com.ledgerflow.events.messages.LedgerMessages.ReverseLedgerEntry;
import com.ledgerflow.inbox.EventHandler;
import com.ledgerflow.inbox.NonRetryableEventException;
import com.ledgerflow.ledger.application.LedgerService;
import com.ledgerflow.ledger.application.PostingResult;
import com.ledgerflow.money.Money;
import com.ledgerflow.outbox.OutboxPublisher;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.UUID;

/**
 * Handles saga commands. Runs inside the inbox transaction: the posting, the inbox row and the reply event
 * (outbox row) commit atomically - either all three happen or none.
 */
@Component
public class LedgerCommandHandler implements EventHandler {

    private final LedgerService ledger;
    private final OutboxPublisher outbox;

    public LedgerCommandHandler(LedgerService ledger, OutboxPublisher outbox) {
        this.ledger = ledger;
        this.outbox = outbox;
    }

    @Override
    public Set<String> eventTypes() {
        return Set.of("PostLedgerEntry", "ReverseLedgerEntry");
    }

    @Override
    public void handle(EventEnvelope event) {
        switch (event.eventType()) {
            case "PostLedgerEntry" -> post(event, event.payloadAs(PostLedgerEntry.class));
            case "ReverseLedgerEntry" -> reverse(event, event.payloadAs(ReverseLedgerEntry.class));
            default -> throw new NonRetryableEventException("unexpected " + event.eventType());
        }
    }

    private void post(EventEnvelope event, PostLedgerEntry cmd) {
        PostingResult result = switch (cmd.kind()) {
            case LedgerMessages.KIND_CAPTURE -> ledger.postCapture(cmd.orderId(), cmd.merchantId(), Money.of(cmd.amountMinor(), cmd.currency()));
            case LedgerMessages.KIND_REFUND -> ledger.postRefund(cmd.orderId());
            default -> throw new NonRetryableEventException("unknown ledger kind " + cmd.kind());
        };
        Object reply = switch (result) {
            case PostingResult.Posted p -> new LedgerEntryPosted(cmd.sagaId(), cmd.orderId(), p.entryId(), cmd.kind());
            case PostingResult.Rejected r -> new LedgerEntryRejected(cmd.sagaId(), cmd.orderId(), cmd.kind(), r.reason());
            case PostingResult.Reversed r -> throw new IllegalStateException("unexpected reversal result");
        };
        reply(event, cmd.orderId(), reply);
    }

    private void reverse(EventEnvelope event, ReverseLedgerEntry cmd) {
        PostingResult result = ledger.reverseCapture(cmd.orderId(), cmd.reason());
        UUID reversalId = result instanceof PostingResult.Reversed r ? r.reversalEntryId() : null;
        reply(event, cmd.orderId(), new LedgerEntryReversed(cmd.sagaId(), cmd.orderId(), reversalId));
    }

    private void reply(EventEnvelope cause, UUID orderId, Object payload) {
        outbox.publish("Ledger", orderId.toString(), 0, payload, cause.correlationId(), cause.eventId().toString());
    }
}
