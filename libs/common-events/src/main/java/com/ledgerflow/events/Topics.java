package com.ledgerflow.events;

import java.util.List;

/** Kafka topic names. Commands go to the service that owns the work; events are published by their owner. */
public final class Topics {

    public static final String INVENTORY_COMMANDS = "ledgerflow.inventory.commands";
    public static final String INVENTORY_EVENTS = "ledgerflow.inventory.events";
    public static final String PAYMENT_COMMANDS = "ledgerflow.payment.commands";
    public static final String PAYMENT_EVENTS = "ledgerflow.payment.events";
    public static final String LEDGER_COMMANDS = "ledgerflow.ledger.commands";
    public static final String LEDGER_EVENTS = "ledgerflow.ledger.events";
    public static final String ORDER_EVENTS = "ledgerflow.order.events";

    public static final List<String> ALL = List.of(
            INVENTORY_COMMANDS, INVENTORY_EVENTS,
            PAYMENT_COMMANDS, PAYMENT_EVENTS,
            LEDGER_COMMANDS, LEDGER_EVENTS,
            ORDER_EVENTS);

    /** Delayed retry topic owned by one consumer (each consumer fails independently). */
    public static String retry(String consumer, int level) {
        return "ledgerflow.retry." + consumer + "." + level;
    }

    /** Dead letter topic owned by one consumer. */
    public static String deadLetter(String consumer) {
        return "ledgerflow.dlq." + consumer;
    }

    private Topics() {
    }
}
