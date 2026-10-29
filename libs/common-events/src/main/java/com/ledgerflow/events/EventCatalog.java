package com.ledgerflow.events;

import com.ledgerflow.events.messages.InventoryMessages;
import com.ledgerflow.events.messages.LedgerMessages;
import com.ledgerflow.events.messages.OrderMessages;
import com.ledgerflow.events.messages.PaymentMessages;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The single source of truth for "which payload goes to which topic, under which name and schema version".
 * Producers look up by payload class so they cannot send a message to the wrong topic by accident.
 */
public final class EventCatalog {

    public record Entry(String eventType, String topic, int schemaVersion, Class<?> payloadType) {
        public String schemaResource() {
            return "schemas/" + eventType + ".v" + schemaVersion + ".json";
        }
    }

    private static final List<Entry> ENTRIES = List.of(
            entry(InventoryMessages.ReserveStock.class, Topics.INVENTORY_COMMANDS, 1),
            entry(InventoryMessages.ReleaseStock.class, Topics.INVENTORY_COMMANDS, 1),
            entry(InventoryMessages.StockReserved.class, Topics.INVENTORY_EVENTS, 1),
            entry(InventoryMessages.StockRejected.class, Topics.INVENTORY_EVENTS, 1),
            entry(InventoryMessages.StockReleased.class, Topics.INVENTORY_EVENTS, 1),

            entry(PaymentMessages.ChargePayment.class, Topics.PAYMENT_COMMANDS, 1),
            entry(PaymentMessages.RefundPayment.class, Topics.PAYMENT_COMMANDS, 1),
            entry(PaymentMessages.PaymentSucceeded.class, Topics.PAYMENT_EVENTS, 1),
            entry(PaymentMessages.PaymentFailed.class, Topics.PAYMENT_EVENTS, 1),
            entry(PaymentMessages.PaymentRefunded.class, Topics.PAYMENT_EVENTS, 1),

            entry(LedgerMessages.PostLedgerEntry.class, Topics.LEDGER_COMMANDS, 1),
            entry(LedgerMessages.ReverseLedgerEntry.class, Topics.LEDGER_COMMANDS, 1),
            entry(LedgerMessages.LedgerEntryPosted.class, Topics.LEDGER_EVENTS, 1),
            entry(LedgerMessages.LedgerEntryRejected.class, Topics.LEDGER_EVENTS, 1),
            entry(LedgerMessages.LedgerEntryReversed.class, Topics.LEDGER_EVENTS, 1),

            // v2: added optional customerEmail
            entry(OrderMessages.OrderStatusChanged.class, Topics.ORDER_EVENTS, 2));

    private static final Map<Class<?>, Entry> BY_CLASS =
            ENTRIES.stream().collect(Collectors.toUnmodifiableMap(Entry::payloadType, Function.identity()));
    private static final Map<String, Entry> BY_TYPE =
            ENTRIES.stream().collect(Collectors.toUnmodifiableMap(Entry::eventType, Function.identity()));

    private static Entry entry(Class<?> type, String topic, int version) {
        return new Entry(type.getSimpleName(), topic, version, type);
    }

    public static Entry forPayload(Class<?> payloadType) {
        Entry entry = BY_CLASS.get(payloadType);
        if (entry == null) {
            throw new IllegalArgumentException("Not a registered event payload: " + payloadType.getName());
        }
        return entry;
    }

    public static Optional<Entry> forType(String eventType) {
        return Optional.ofNullable(BY_TYPE.get(eventType));
    }

    public static List<Entry> all() {
        return ENTRIES;
    }

    private EventCatalog() {
    }
}
