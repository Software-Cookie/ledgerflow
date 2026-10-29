package com.ledgerflow.query.messaging;

import com.ledgerflow.events.EventEnvelope;
import com.ledgerflow.inbox.EventHandler;
import com.ledgerflow.query.application.OrderProjection;
import org.springframework.stereotype.Component;

import java.util.Set;

@Component
public class OrderEventsProjector implements EventHandler {

    private final OrderProjection projection;

    public OrderEventsProjector(OrderProjection projection) {
        this.projection = projection;
    }

    @Override
    public Set<String> eventTypes() {
        return Set.of("OrderStatusChanged");
    }

    /** Version-guarded upserts are idempotent by themselves; no inbox row needed. */
    @Override
    public boolean useInbox() {
        return false;
    }

    @Override
    public void handle(EventEnvelope event) {
        projection.apply(event);
    }
}
