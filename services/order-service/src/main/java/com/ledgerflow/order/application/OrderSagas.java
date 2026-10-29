package com.ledgerflow.order.application;

import com.ledgerflow.events.messages.InventoryMessages.ReleaseStock;
import com.ledgerflow.events.messages.InventoryMessages.ReserveStock;
import com.ledgerflow.events.messages.InventoryMessages.StockLine;
import com.ledgerflow.events.messages.LedgerMessages;
import com.ledgerflow.events.messages.LedgerMessages.PostLedgerEntry;
import com.ledgerflow.events.messages.LedgerMessages.ReverseLedgerEntry;
import com.ledgerflow.events.messages.PaymentMessages.ChargePayment;
import com.ledgerflow.events.messages.PaymentMessages.RefundPayment;
import com.ledgerflow.order.domain.Order;
import com.ledgerflow.order.domain.OrderRepository;
import com.ledgerflow.order.saga.SagaContext;
import com.ledgerflow.order.saga.SagaDefinition;
import com.ledgerflow.order.saga.SagaDefinition.Step;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;
import java.util.function.BiFunction;

/**
 * The two business processes, written as data.
 *
 * <pre>
 * ORDER_FULFILLMENT:  ReserveStock --> ChargePayment --> PostLedger(CAPTURE) --> (order CONFIRMED)
 *       compensations: ReleaseStock <-- RefundPayment <-- ReverseLedger
 *
 * ORDER_REFUND:       RefundPayment --> PostLedger(REFUND) --> ReleaseStock (restock) --> (order REFUNDED)
 *                     (money already went back: nothing here can be "un-refunded", so steps retry until done)
 * </pre>
 */
@Configuration
public class OrderSagas {

    public static final String FULFILLMENT = "ORDER_FULFILLMENT";
    public static final String REFUND = "ORDER_REFUND";

    private static final Logger log = LoggerFactory.getLogger(OrderSagas.class);

    private final OrderRepository orders;
    private final OrderEvents events;

    public OrderSagas(OrderRepository orders, OrderEvents events) {
        this.orders = orders;
        this.events = events;
    }

    @Bean
    public SagaDefinition fulfillmentSaga(SagaProperties props) {
        return new SagaDefinition(FULFILLMENT, List.of(
                Step.named("RESERVE_STOCK")
                        .send(ctx -> withOrder(ctx, (o, c) -> new ReserveStock(c.sagaId(), o.getId(), o.getCurrency(),
                                o.getItems().stream().map(i -> new StockLine(i.sku(), i.quantity(), i.unitPriceMinor())).toList())))
                        .succeedsOn("StockReserved")
                        .failsOn("StockRejected")
                        .compensateWith(ctx -> new ReleaseStock(ctx.sagaId(), ctx.aggregateUuid(), ctx.failureReason()), "StockReleased")
                        .onSuccess((ctx, reply) -> transition(ctx, o -> o.markStockReserved(ctx.now())))
                        .timeout(props.reserveTimeout(), props.maxAttempts())
                        .build(),
                Step.named("CHARGE_PAYMENT")
                        .send(ctx -> withOrder(ctx, (o, c) -> new ChargePayment(c.sagaId(), o.getId(), o.getCustomerId(),
                                o.getAmountMinor(), o.getCurrency())))
                        .succeedsOn("PaymentSucceeded")
                        .failsOn("PaymentFailed")
                        .compensateWith(ctx -> new RefundPayment(ctx.sagaId(), ctx.aggregateUuid(), ctx.failureReason()), "PaymentRefunded")
                        .onSuccess((ctx, reply) -> transition(ctx, o -> o.markPaid(ctx.now())))
                        .timeout(props.chargeTimeout(), props.maxAttempts())
                        .build(),
                Step.named("POST_LEDGER")
                        .send(ctx -> withOrder(ctx, (o, c) -> new PostLedgerEntry(c.sagaId(), o.getId(), LedgerMessages.KIND_CAPTURE,
                                o.getCustomerId(), o.getMerchantId(), o.getAmountMinor(), o.getCurrency())))
                        .succeedsOn("LedgerEntryPosted")
                        .failsOn("LedgerEntryRejected")
                        .compensateWith(ctx -> new ReverseLedgerEntry(ctx.sagaId(), ctx.aggregateUuid(), ctx.failureReason()), "LedgerEntryReversed")
                        // ConfirmOrder is the local last step: it happens in the same transaction as this reply.
                        .onSuccess((ctx, reply) -> transition(ctx, o -> o.confirm(ctx.now())))
                        .timeout(props.ledgerTimeout(), props.maxAttempts())
                        .build()),
                ctx -> log.debug("Order {} confirmed", ctx.aggregateId()),
                ctx -> transition(ctx, o -> o.cancel(ctx.failureReason(), ctx.now())),
                ctx -> transition(ctx, o -> o.cancel("FAILED: " + ctx.failureReason(), ctx.now())));
    }

    @Bean
    public SagaDefinition refundSaga(SagaProperties props) {
        return new SagaDefinition(REFUND, List.of(
                Step.named("REFUND_PAYMENT")
                        .send(ctx -> new RefundPayment(ctx.sagaId(), ctx.aggregateUuid(), "customer refund"))
                        .succeedsOn("PaymentRefunded")
                        .timeout(props.chargeTimeout(), Integer.MAX_VALUE)
                        .build(),
                Step.named("POST_REFUND_LEDGER")
                        .send(ctx -> withOrder(ctx, (o, c) -> new PostLedgerEntry(c.sagaId(), o.getId(), LedgerMessages.KIND_REFUND,
                                o.getCustomerId(), o.getMerchantId(), o.getAmountMinor(), o.getCurrency())))
                        .succeedsOn("LedgerEntryPosted")
                        .failsOn("LedgerEntryRejected")
                        .timeout(props.ledgerTimeout(), Integer.MAX_VALUE)
                        .build(),
                Step.named("RESTOCK")
                        .send(ctx -> new ReleaseStock(ctx.sagaId(), ctx.aggregateUuid(), "refund restock"))
                        .succeedsOn("StockReleased")
                        .timeout(props.reserveTimeout(), Integer.MAX_VALUE)
                        .build()),
                ctx -> transition(ctx, o -> o.markRefunded(ctx.now())),
                ctx -> log.warn("Refund saga for order {} compensated without effect", ctx.aggregateId()),
                ctx -> withOrderDo(ctx, o -> o.note("refund failed, needs manual review: " + ctx.failureReason(), ctx.now())));
    }

    private Object withOrder(SagaContext ctx, BiFunction<Order, SagaContext, Object> build) {
        return build.apply(orders.findById(ctx.aggregateUuid()).orElseThrow(), ctx);
    }

    private void withOrderDo(SagaContext ctx, java.util.function.Consumer<Order> change) {
        Order order = orders.lockById(ctx.aggregateUuid()).orElseThrow();
        change.accept(order);
        orders.save(order);
    }

    private void transition(SagaContext ctx, java.util.function.Function<Order, Order.Transition> change) {
        Order order = orders.lockById(ctx.aggregateUuid()).orElseThrow();
        Order.Transition t = change.apply(order);
        orders.save(order);
        events.statusChanged(order, t, ctx.sagaId().toString());
    }
}
