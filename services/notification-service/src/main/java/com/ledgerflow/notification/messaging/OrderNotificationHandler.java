package com.ledgerflow.notification.messaging;

import com.ledgerflow.events.EventEnvelope;
import com.ledgerflow.inbox.EventHandler;
import com.ledgerflow.notification.application.NotificationService;
import org.springframework.stereotype.Component;

import java.util.Set;

/** Choreography: nobody tells this service what to do; it reacts to order outcomes. */
@Component
public class OrderNotificationHandler implements EventHandler {

    private final NotificationService notifications;

    public OrderNotificationHandler(NotificationService notifications) {
        this.notifications = notifications;
    }

    @Override
    public Set<String> eventTypes() {
        return Set.of("OrderStatusChanged");
    }

    @Override
    public void handle(EventEnvelope event) {
        notifications.record(event);
    }
}
