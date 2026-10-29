package com.ledgerflow.order.application;

import com.ledgerflow.order.domain.Order;
import com.ledgerflow.order.domain.OrderRepository;
import com.ledgerflow.order.domain.OrderStatus;
import com.ledgerflow.order.saga.SagaInstance;
import com.ledgerflow.order.saga.SagaInstanceRepository;
import com.ledgerflow.order.saga.SagaOrchestrator;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class OrderService {

    public record PlaceOrder(String customerId, String customerEmail, String merchantId, String currency,
                             List<Order.Item> items, String idempotencyKey) {
    }

    public record Placed(Order order, boolean created) {
    }

    public sealed interface RefundRequest {
        record Started(SagaInstance saga) implements RefundRequest {
        }

        record AlreadyRequested(SagaInstance saga) implements RefundRequest {
        }

        record NotRefundable(OrderStatus status) implements RefundRequest {
        }

        record NotFound() implements RefundRequest {
        }
    }

    private final OrderRepository orders;
    private final SagaInstanceRepository sagas;
    private final SagaOrchestrator orchestrator;
    private final OrderEvents events;
    private final Clock clock;
    private final MeterRegistry meters;

    public OrderService(OrderRepository orders, SagaInstanceRepository sagas, SagaOrchestrator orchestrator,
                        OrderEvents events, Clock clock, MeterRegistry meters) {
        this.orders = orders;
        this.sagas = sagas;
        this.orchestrator = orchestrator;
        this.events = events;
        this.clock = clock;
        this.meters = meters;
    }

    /**
     * Order row + saga row + first command (outbox) + OrderStatusChanged (outbox): one transaction.
     * With an Idempotency-Key the order id is derived from it, so a double-clicked "Pay" creates one order.
     */
    @Transactional
    public Placed place(PlaceOrder cmd) {
        UUID id = cmd.idempotencyKey() == null || cmd.idempotencyKey().isBlank()
                ? UUID.randomUUID()
                : UUID.nameUUIDFromBytes(("order:" + cmd.customerId() + ":" + cmd.idempotencyKey()).getBytes(StandardCharsets.UTF_8));
        Optional<Order> existing = orders.findById(id);
        if (existing.isPresent()) {
            return new Placed(existing.get(), false);
        }
        Order order = orders.saveAndFlush(Order.place(id, cmd.customerId(), cmd.customerEmail(), cmd.merchantId(),
                cmd.currency(), cmd.items(), clock.instant()));
        SagaInstance saga = orchestrator.start(OrderSagas.FULFILLMENT, order.getId().toString());
        events.statusChanged(order, new Order.Transition(null, OrderStatus.PENDING), saga.getId().toString());
        meters.counter("ledgerflow.orders.created", "currency", order.getCurrency()).increment();
        return new Placed(order, true);
    }

    @Transactional
    public RefundRequest requestRefund(UUID orderId) {
        Optional<Order> order = orders.lockById(orderId);
        if (order.isEmpty()) {
            return new RefundRequest.NotFound();
        }
        Optional<SagaInstance> existing = sagas.findByAggregateIdAndType(orderId.toString(), OrderSagas.REFUND);
        if (existing.isPresent()) {
            return new RefundRequest.AlreadyRequested(existing.get());
        }
        if (order.get().getStatus() != OrderStatus.CONFIRMED) {
            return new RefundRequest.NotRefundable(order.get().getStatus());
        }
        return new RefundRequest.Started(orchestrator.start(OrderSagas.REFUND, orderId.toString()));
    }
}
