package com.ledgerflow.events;

import com.ledgerflow.events.messages.InventoryMessages.ReleaseStock;
import com.ledgerflow.events.messages.InventoryMessages.ReserveStock;
import com.ledgerflow.events.messages.InventoryMessages.StockLine;
import com.ledgerflow.events.messages.InventoryMessages.StockRejected;
import com.ledgerflow.events.messages.InventoryMessages.StockReleased;
import com.ledgerflow.events.messages.InventoryMessages.StockReserved;
import com.ledgerflow.events.messages.LedgerMessages;
import com.ledgerflow.events.messages.LedgerMessages.LedgerEntryPosted;
import com.ledgerflow.events.messages.LedgerMessages.LedgerEntryRejected;
import com.ledgerflow.events.messages.LedgerMessages.LedgerEntryReversed;
import com.ledgerflow.events.messages.LedgerMessages.PostLedgerEntry;
import com.ledgerflow.events.messages.LedgerMessages.ReverseLedgerEntry;
import com.ledgerflow.events.messages.OrderMessages.OrderItem;
import com.ledgerflow.events.messages.OrderMessages.OrderStatusChanged;
import com.ledgerflow.events.messages.PaymentMessages.ChargePayment;
import com.ledgerflow.events.messages.PaymentMessages.PaymentFailed;
import com.ledgerflow.events.messages.PaymentMessages.PaymentRefunded;
import com.ledgerflow.events.messages.PaymentMessages.PaymentSucceeded;
import com.ledgerflow.events.messages.PaymentMessages.RefundPayment;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** One realistic instance of every message type, used by the contract tests. */
final class SamplePayloads {

    static final UUID SAGA = UUID.fromString("11111111-1111-1111-1111-111111111111");
    static final UUID ORDER = UUID.fromString("22222222-2222-2222-2222-222222222222");
    static final UUID PAYMENT = UUID.fromString("33333333-3333-3333-3333-333333333333");

    static Map<Class<?>, Object> all() {
        return Map.ofEntries(
                Map.entry(ReserveStock.class, new ReserveStock(SAGA, ORDER, "USD", List.of(new StockLine("SKU-1", 2, 1999)))),
                Map.entry(ReleaseStock.class, new ReleaseStock(SAGA, ORDER, "payment failed")),
                Map.entry(StockReserved.class, new StockReserved(SAGA, ORDER, Instant.parse("2026-01-01T10:00:00Z"))),
                Map.entry(StockRejected.class, new StockRejected(SAGA, ORDER, "OUT_OF_STOCK")),
                Map.entry(StockReleased.class, new StockReleased(SAGA, ORDER, true)),
                Map.entry(ChargePayment.class, new ChargePayment(SAGA, ORDER, "alice", 3998, "USD")),
                Map.entry(RefundPayment.class, new RefundPayment(SAGA, ORDER, "customer request")),
                Map.entry(PaymentSucceeded.class, new PaymentSucceeded(SAGA, ORDER, PAYMENT, "ch_123", 3998, "USD")),
                Map.entry(PaymentFailed.class, new PaymentFailed(SAGA, ORDER, "card_declined")),
                Map.entry(PaymentRefunded.class, new PaymentRefunded(SAGA, ORDER, null, 0, null)),
                Map.entry(PostLedgerEntry.class, new PostLedgerEntry(SAGA, ORDER, LedgerMessages.KIND_CAPTURE, "alice", "acme", 3998, "USD")),
                Map.entry(ReverseLedgerEntry.class, new ReverseLedgerEntry(SAGA, ORDER, "timeout")),
                Map.entry(LedgerEntryPosted.class, new LedgerEntryPosted(SAGA, ORDER, PAYMENT, LedgerMessages.KIND_CAPTURE)),
                Map.entry(LedgerEntryRejected.class, new LedgerEntryRejected(SAGA, ORDER, LedgerMessages.KIND_CAPTURE, "MERCHANT_ACCOUNT_FROZEN")),
                Map.entry(LedgerEntryReversed.class, new LedgerEntryReversed(SAGA, ORDER, null)),
                Map.entry(OrderStatusChanged.class, new OrderStatusChanged(ORDER, "alice", "alice@example.com", "acme",
                        "CONFIRMED", "PAID", 3998, "USD", List.of(new OrderItem("SKU-1", 2, 1999)), null)));
    }

    private SamplePayloads() {
    }
}
