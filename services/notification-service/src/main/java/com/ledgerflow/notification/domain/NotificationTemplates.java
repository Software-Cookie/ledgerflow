package com.ledgerflow.notification.domain;

import com.ledgerflow.events.messages.OrderMessages.OrderStatusChanged;
import com.ledgerflow.money.Money;

import java.util.Optional;

/** Which order outcomes produce an e-mail, and what it says. Pure functions. */
public final class NotificationTemplates {

    public record Message(String recipient, String subject, String body) {
    }

    /** v2 events carry the e-mail; for v1 events (no field) fall back to a deterministic placeholder address. */
    public static String recipient(OrderStatusChanged e) {
        return e.customerEmail() == null || e.customerEmail().isBlank()
                ? e.customerId() + "@customers.ledgerflow.local"
                : e.customerEmail();
    }

    public static Optional<Message> forEvent(OrderStatusChanged e) {
        String ref = e.orderId().toString().substring(0, 8).toUpperCase();
        String amount = Money.of(e.amountMinor(), e.currency()).format();
        return switch (e.status()) {
            case "CONFIRMED" -> Optional.of(new Message(recipient(e), "Order " + ref + " confirmed - " + amount,
                    "Hi " + e.customerId() + ",\n\nYour order " + ref + " (" + amount + ") is confirmed and paid.\n\n- LedgerFlow"));
            case "CANCELLED" -> Optional.of(new Message(recipient(e), "Order " + ref + " was cancelled",
                    "Hi " + e.customerId() + ",\n\nWe could not complete order " + ref + " (" + amount + ").\nReason: "
                            + (e.reason() == null ? "unknown" : e.reason())
                            + "\nYou have not been charged (or any charge was refunded).\n\n- LedgerFlow"));
            case "REFUNDED" -> Optional.of(new Message(recipient(e), "Refund issued for order " + ref,
                    "Hi " + e.customerId() + ",\n\nWe refunded " + amount + " for order " + ref + ".\n\n- LedgerFlow"));
            default -> Optional.empty();
        };
    }

    private NotificationTemplates() {
    }
}
