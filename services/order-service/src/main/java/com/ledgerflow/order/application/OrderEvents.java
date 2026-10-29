package com.ledgerflow.order.application;

import com.ledgerflow.events.messages.OrderMessages.OrderItem;
import com.ledgerflow.events.messages.OrderMessages.OrderStatusChanged;
import com.ledgerflow.order.domain.Order;
import com.ledgerflow.outbox.OutboxPublisher;
import org.springframework.stereotype.Component;

/** Publishes the full order snapshot after every status change (event-carried state transfer). */
@Component
public class OrderEvents {

    private final OutboxPublisher outbox;

    public OrderEvents(OutboxPublisher outbox) {
        this.outbox = outbox;
    }

    public void statusChanged(Order order, Order.Transition transition, String correlationId) {
        OrderStatusChanged event = new OrderStatusChanged(order.getId(), order.getCustomerId(), order.getCustomerEmail(),
                order.getMerchantId(), transition.to().name(), transition.from() == null ? null : transition.from().name(),
                order.getAmountMinor(), order.getCurrency(),
                order.getItems().stream().map(i -> new OrderItem(i.sku(), i.quantity(), i.unitPriceMinor())).toList(),
                order.getStatusReason());
        outbox.publish("Order", order.getId().toString(), order.getVersion(), event, correlationId, null);
    }
}
