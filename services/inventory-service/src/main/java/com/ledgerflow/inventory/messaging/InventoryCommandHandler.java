package com.ledgerflow.inventory.messaging;

import com.ledgerflow.events.EventEnvelope;
import com.ledgerflow.events.messages.InventoryMessages.ReleaseStock;
import com.ledgerflow.events.messages.InventoryMessages.ReserveStock;
import com.ledgerflow.events.messages.InventoryMessages.StockRejected;
import com.ledgerflow.events.messages.InventoryMessages.StockReleased;
import com.ledgerflow.events.messages.InventoryMessages.StockReserved;
import com.ledgerflow.inbox.EventHandler;
import com.ledgerflow.inventory.application.ReservationService;
import com.ledgerflow.outbox.OutboxPublisher;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.Set;
import java.util.UUID;

/** ReserveStock / ReleaseStock commands. Reservation + inbox row + reply event commit together. */
@Component
public class InventoryCommandHandler implements EventHandler {

    private final ReservationService reservations;
    private final OutboxPublisher outbox;
    private final Clock clock;

    public InventoryCommandHandler(ReservationService reservations, OutboxPublisher outbox, Clock clock) {
        this.reservations = reservations;
        this.outbox = outbox;
        this.clock = clock;
    }

    @Override
    public Set<String> eventTypes() {
        return Set.of("ReserveStock", "ReleaseStock");
    }

    @Override
    public void handle(EventEnvelope event) {
        if ("ReserveStock".equals(event.eventType())) {
            ReserveStock cmd = event.payloadAs(ReserveStock.class);
            Object reply = switch (reservations.reserve(cmd)) {
                case ReservationService.Outcome.Reserved r -> new StockReserved(cmd.sagaId(), cmd.orderId(), clock.instant());
                case ReservationService.Outcome.Rejected r -> new StockRejected(cmd.sagaId(), cmd.orderId(), r.reason());
            };
            reply(event, cmd.orderId(), reply);
        } else {
            ReleaseStock cmd = event.payloadAs(ReleaseStock.class);
            boolean released = reservations.release(cmd.orderId(), cmd.sagaId(), cmd.reason());
            reply(event, cmd.orderId(), new StockReleased(cmd.sagaId(), cmd.orderId(), released));
        }
    }

    private void reply(EventEnvelope cause, UUID orderId, Object payload) {
        outbox.publish("Inventory", orderId.toString(), 0, payload, cause.correlationId(), cause.eventId().toString());
    }
}
