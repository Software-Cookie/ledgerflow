package com.ledgerflow.order;

import com.ledgerflow.events.EventEnvelope;
import com.ledgerflow.events.messages.InventoryMessages.StockRejected;
import com.ledgerflow.events.messages.InventoryMessages.StockReleased;
import com.ledgerflow.events.messages.InventoryMessages.StockReserved;
import com.ledgerflow.events.messages.LedgerMessages.LedgerEntryPosted;
import com.ledgerflow.events.messages.LedgerMessages.LedgerEntryRejected;
import com.ledgerflow.events.messages.LedgerMessages.LedgerEntryReversed;
import com.ledgerflow.events.messages.PaymentMessages.PaymentFailed;
import com.ledgerflow.events.messages.PaymentMessages.PaymentRefunded;
import com.ledgerflow.events.messages.PaymentMessages.PaymentSucceeded;
import com.ledgerflow.inbox.EventDispatcher;
import com.ledgerflow.order.application.OrderSagas;
import com.ledgerflow.order.application.OrderService;
import com.ledgerflow.order.domain.Order;
import com.ledgerflow.order.saga.SagaOrchestrator;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static com.ledgerflow.order.application.OrderSagas.FULFILLMENT;
import static com.ledgerflow.order.application.OrderSagas.REFUND;
import static org.assertj.core.api.Assertions.assertThat;

class SagaOrchestratorIT extends OrderTestBase {

    @Autowired SagaOrchestrator orchestrator;

    private final UUID saga = UUID.randomUUID(); // payload sagaId field (correlation comes from the envelope)

    @Test
    void happyPathReservesChargesPostsAndConfirms() {
        UUID id = place().getId();
        assertThat(commands(id)).containsExactly("ReserveStock");
        assertThat(lastCommand(id).get("items").get(0).get("sku").asText()).isEqualTo("ACME-MUG");

        reply(id, FULFILLMENT, "StockReserved", new StockReserved(saga, id, Instant.now()));
        assertThat(orderStatus(id)).isEqualTo("STOCK_RESERVED");
        assertThat(commands(id)).containsExactly("ReserveStock", "ChargePayment");
        assertThat(lastCommand(id).get("amountMinor").asLong()).isEqualTo(2_400);

        reply(id, FULFILLMENT, "PaymentSucceeded", new PaymentSucceeded(saga, id, UUID.randomUUID(), "ch_1", 2_400, "USD"));
        assertThat(orderStatus(id)).isEqualTo("PAID");
        assertThat(lastCommand(id).get("kind").asText()).isEqualTo("CAPTURE");

        reply(id, FULFILLMENT, "LedgerEntryPosted", new LedgerEntryPosted(saga, id, UUID.randomUUID(), "CAPTURE"));
        assertThat(orderStatus(id)).isEqualTo("CONFIRMED");
        assertThat(sagaState(id, FULFILLMENT)).isEqualTo("COMPLETED");
        assertThat(commands(id)).containsExactly("ReserveStock", "ChargePayment", "PostLedgerEntry");

        // one OrderStatusChanged per transition, versions 1..4, for the read model
        assertThat(jdbc.queryForList("SELECT aggregate_version FROM outbox_event WHERE aggregate_id = ? AND event_type = 'OrderStatusChanged' ORDER BY id",
                Long.class, id.toString())).containsExactly(1L, 2L, 3L, 4L);
        assertThat(jdbc.queryForList("SELECT action FROM saga_step_log WHERE saga_id = ?::uuid ORDER BY id", String.class,
                sagaId(id, FULFILLMENT))).contains("STARTED", "COMMAND_SENT", "SUCCEEDED", "COMPLETED");
    }

    @Test
    void outOfStockCancelsWithoutAnyCompensation() {
        UUID id = place().getId();
        reply(id, FULFILLMENT, "StockRejected", new StockRejected(saga, id, "OUT_OF_STOCK:ACME-MUG"));
        assertThat(sagaState(id, FULFILLMENT)).isEqualTo("COMPENSATED");
        assertThat(orderStatus(id)).isEqualTo("CANCELLED");
        assertThat(commands(id)).containsExactly("ReserveStock"); // nothing was reserved, nothing to release
        assertThat(jdbc.queryForObject("SELECT status_reason FROM orders WHERE id = ?", String.class, id)).contains("OUT_OF_STOCK");
    }

    @Test
    void paymentDeclinedReleasesStock() {
        UUID id = place().getId();
        reply(id, FULFILLMENT, "StockReserved", new StockReserved(saga, id, Instant.now()));
        reply(id, FULFILLMENT, "PaymentFailed", new PaymentFailed(saga, id, "card_declined"));
        assertThat(sagaState(id, FULFILLMENT)).isEqualTo("COMPENSATING");
        assertThat(commands(id)).containsExactly("ReserveStock", "ChargePayment", "ReleaseStock");

        reply(id, FULFILLMENT, "StockReleased", new StockReleased(saga, id, true));
        assertThat(sagaState(id, FULFILLMENT)).isEqualTo("COMPENSATED");
        assertThat(orderStatus(id)).isEqualTo("CANCELLED");
    }

    @Test
    void ledgerRejectedRefundsThenReleasesInReverseOrder() {
        UUID id = place().getId();
        reply(id, FULFILLMENT, "StockReserved", new StockReserved(saga, id, Instant.now()));
        reply(id, FULFILLMENT, "PaymentSucceeded", new PaymentSucceeded(saga, id, UUID.randomUUID(), "ch", 2_400, "USD"));
        reply(id, FULFILLMENT, "LedgerEntryRejected", new LedgerEntryRejected(saga, id, "CAPTURE", "MERCHANT_ACCOUNT_FROZEN"));
        assertThat(commands(id)).endsWith("RefundPayment");
        assertThat(lastCommand(id).get("reason").asText()).contains("MERCHANT_ACCOUNT_FROZEN");

        reply(id, FULFILLMENT, "PaymentRefunded", new PaymentRefunded(saga, id, UUID.randomUUID(), 2_400, "USD"));
        assertThat(commands(id)).endsWith("RefundPayment", "ReleaseStock");
        reply(id, FULFILLMENT, "StockReleased", new StockReleased(saga, id, true));
        assertThat(sagaState(id, FULFILLMENT)).isEqualTo("COMPENSATED");
        assertThat(orderStatus(id)).isEqualTo("CANCELLED");
    }

    @Test
    void duplicateReplyIsSkippedByTheInbox() {
        UUID id = place().getId();
        EventEnvelope first = reply(id, FULFILLMENT, "StockReserved", new StockReserved(saga, id, Instant.now()));
        assertThat(dispatcher.dispatch(first)).isEqualTo(EventDispatcher.Outcome.DUPLICATE);
        assertThat(commands(id)).containsExactly("ReserveStock", "ChargePayment");
    }

    @Test
    void staleOrUnexpectedRepliesAreIgnored() {
        UUID id = place().getId();
        // a payment reply while we are still reserving stock (out of order / foreign)
        reply(id, FULFILLMENT, "PaymentSucceeded", new PaymentSucceeded(saga, id, UUID.randomUUID(), "ch", 2_400, "USD"));
        assertThat(orderStatus(id)).isEqualTo("PENDING");
        assertThat(commands(id)).containsExactly("ReserveStock");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM saga_step_log WHERE saga_id = ?::uuid AND action = 'IGNORED'",
                Integer.class, sagaId(id, FULFILLMENT))).isEqualTo(1);
    }

    @Test
    void timeoutResendsTheSameIdempotentCommand() {
        UUID id = place().getId();
        expireDeadline(id, FULFILLMENT);
        assertThat(orchestrator.processTimeouts(100)).isPositive();
        assertThat(commands(id)).containsExactly("ReserveStock", "ReserveStock");
        assertThat(jdbc.queryForObject("SELECT attempts FROM saga_instance WHERE aggregate_id = ?", Integer.class, id.toString())).isEqualTo(2);
        // the reply to either copy completes the step
        reply(id, FULFILLMENT, "StockReserved", new StockReserved(saga, id, Instant.now()));
        assertThat(orderStatus(id)).isEqualTo("STOCK_RESERVED");
    }

    @Test
    void exhaustedTimeoutCompensatesIncludingTheTimedOutStep() {
        UUID id = place().getId();
        reply(id, FULFILLMENT, "StockReserved", new StockReserved(saga, id, Instant.now()));
        reply(id, FULFILLMENT, "PaymentSucceeded", new PaymentSucceeded(saga, id, UUID.randomUUID(), "ch", 2_400, "USD"));
        for (int i = 0; i < 2; i++) { // max-attempts=2 in tests
            expireDeadline(id, FULFILLMENT);
            orchestrator.processTimeouts(100);
        }
        // the ledger may have posted and only the reply was lost -> reverse it first (tombstone if it never posted)
        assertThat(commands(id)).endsWith("PostLedgerEntry", "PostLedgerEntry", "ReverseLedgerEntry");
        assertThat(sagaState(id, FULFILLMENT)).isEqualTo("COMPENSATING");

        // a late success for the abandoned step must not resurrect it
        reply(id, FULFILLMENT, "LedgerEntryPosted", new LedgerEntryPosted(saga, id, UUID.randomUUID(), "CAPTURE"));
        assertThat(orderStatus(id)).isEqualTo("PAID");

        reply(id, FULFILLMENT, "LedgerEntryReversed", new LedgerEntryReversed(saga, id, UUID.randomUUID()));
        reply(id, FULFILLMENT, "PaymentRefunded", new PaymentRefunded(saga, id, UUID.randomUUID(), 2_400, "USD"));
        reply(id, FULFILLMENT, "StockReleased", new StockReleased(saga, id, true));
        assertThat(commands(id)).endsWith("ReverseLedgerEntry", "RefundPayment", "ReleaseStock");
        assertThat(sagaState(id, FULFILLMENT)).isEqualTo("COMPENSATED");
        assertThat(orderStatus(id)).isEqualTo("CANCELLED");
    }

    @Test
    void compensationsAreRetriedForeverWithBackoff() {
        UUID id = place().getId();
        reply(id, FULFILLMENT, "StockReserved", new StockReserved(saga, id, Instant.now()));
        reply(id, FULFILLMENT, "PaymentFailed", new PaymentFailed(saga, id, "card_declined"));
        for (int i = 0; i < 4; i++) {
            expireDeadline(id, FULFILLMENT);
            orchestrator.processTimeouts(100);
        }
        assertThat(commands(id).stream().filter("ReleaseStock"::equals)).hasSize(5);
        assertThat(sagaState(id, FULFILLMENT)).isEqualTo("COMPENSATING");
        Long secondsAhead = jdbc.queryForObject("SELECT EXTRACT(EPOCH FROM deadline_at - now())::bigint FROM saga_instance WHERE aggregate_id = ?",
                Long.class, id.toString());
        assertThat(secondsAhead).as("backoff grows with attempts").isGreaterThan(15);
    }

    @Test
    void refundSagaRefundsBooksAndRestocks() {
        UUID id = confirmedOrder();
        assertThat(orders.requestRefund(id)).isInstanceOf(OrderService.RefundRequest.Started.class);
        assertThat(orders.requestRefund(id)).isInstanceOf(OrderService.RefundRequest.AlreadyRequested.class);
        assertThat(commands(id)).endsWith("RefundPayment");

        reply(id, REFUND, "PaymentRefunded", new PaymentRefunded(saga, id, UUID.randomUUID(), 2_400, "USD"));
        assertThat(lastCommand(id).get("kind").asText()).isEqualTo("REFUND");
        reply(id, REFUND, "LedgerEntryPosted", new LedgerEntryPosted(saga, id, UUID.randomUUID(), "REFUND"));
        assertThat(commands(id)).endsWith("ReleaseStock");
        reply(id, REFUND, "StockReleased", new StockReleased(saga, id, true));

        assertThat(sagaState(id, REFUND)).isEqualTo("COMPLETED");
        assertThat(orderStatus(id)).isEqualTo("REFUNDED");
    }

    @Test
    void refundRejectedByLedgerAfterMoneyMovedIsFailedForManualReview() {
        UUID id = confirmedOrder();
        orders.requestRefund(id);
        reply(id, REFUND, "PaymentRefunded", new PaymentRefunded(saga, id, UUID.randomUUID(), 2_400, "USD"));
        reply(id, REFUND, "LedgerEntryRejected", new LedgerEntryRejected(saga, id, "REFUND", "NO_CAPTURE_TO_REFUND"));
        assertThat(sagaState(id, REFUND)).isEqualTo("FAILED"); // the refund cannot be un-refunded
        assertThat(orderStatus(id)).isEqualTo("CONFIRMED");
        assertThat(jdbc.queryForObject("SELECT status_reason FROM orders WHERE id = ?", String.class, id)).contains("manual review");
    }

    @Test
    void onlyConfirmedOrdersCanBeRefunded() {
        UUID id = place().getId();
        assertThat(orders.requestRefund(id)).isEqualTo(new OrderService.RefundRequest.NotRefundable(com.ledgerflow.order.domain.OrderStatus.PENDING));
        assertThat(orders.requestRefund(UUID.randomUUID())).isInstanceOf(OrderService.RefundRequest.NotFound.class);
    }

    @Test
    void idempotencyKeyMakesOrderCreationSafeToRetry() {
        var cmd = new OrderService.PlaceOrder("bob", null, "acme", "USD", List.of(new Order.Item("ACME-MUG", 1, 1_200)), "click-42");
        OrderService.Placed first = orders.place(cmd);
        OrderService.Placed second = orders.place(cmd);
        assertThat(first.created()).isTrue();
        assertThat(second.created()).isFalse();
        assertThat(second.order().getId()).isEqualTo(first.order().getId());
        assertThat(commands(first.order().getId())).containsExactly("ReserveStock");
    }

    @Test
    void replyAndTimeoutRacingOnOneSagaNeverDoubleAdvance() throws Exception {
        for (int round = 0; round < 10; round++) {
            UUID id = place().getId();
            expireDeadline(id, FULFILLMENT);
            String sagaId = sagaId(id, FULFILLMENT);
            EventEnvelope reserved = new EventEnvelope(UUID.randomUUID(), "StockReserved", 1, "X", id.toString(), 0, Instant.now(),
                    sagaId, null, com.ledgerflow.events.EventJson.mapper().valueToTree(new StockReserved(saga, id, Instant.now())));
            ExecutorService pool = Executors.newFixedThreadPool(2);
            CountDownLatch go = new CountDownLatch(1);
            Future<?> a = pool.submit(() -> {
                go.await();
                return dispatcher.dispatch(reserved);
            });
            Future<?> b = pool.submit(() -> {
                go.await();
                return orchestrator.processTimeouts(100);
            });
            go.countDown();
            a.get();
            b.get();
            pool.shutdown();
            assertThat(commands(id).stream().filter("ChargePayment"::equals)).as("round " + round).hasSize(1);
            assertThat(orderStatus(id)).isEqualTo("STOCK_RESERVED");
        }
    }

    @Test
    void replyForUnknownSagaIsDroppedSafely() {
        EventEnvelope orphan = new EventEnvelope(UUID.randomUUID(), "StockReserved", 1, "X", "x", 0, Instant.now(),
                UUID.randomUUID().toString(), null, com.ledgerflow.events.EventJson.mapper().createObjectNode());
        assertThat(dispatcher.dispatch(orphan)).isEqualTo(EventDispatcher.Outcome.PROCESSED);
        EventEnvelope noCorrelation = new EventEnvelope(UUID.randomUUID(), "StockReserved", 1, "X", "x", 0, Instant.now(),
                null, null, com.ledgerflow.events.EventJson.mapper().createObjectNode().put("sagaId", "not-a-uuid"));
        assertThat(dispatcher.dispatch(noCorrelation)).isEqualTo(EventDispatcher.Outcome.PROCESSED);
    }

    @Test
    void repliesAfterTheSagaFinishedAreIgnored() {
        UUID id = place().getId();
        reply(id, FULFILLMENT, "StockRejected", new StockRejected(saga, id, "OUT_OF_STOCK"));
        reply(id, FULFILLMENT, "StockReserved", new StockReserved(saga, id, Instant.now()));
        assertThat(orderStatus(id)).isEqualTo("CANCELLED");
        assertThat(commands(id)).containsExactly("ReserveStock");
    }

    private UUID confirmedOrder() {
        UUID id = place().getId();
        reply(id, FULFILLMENT, "StockReserved", new StockReserved(saga, id, Instant.now()));
        reply(id, FULFILLMENT, "PaymentSucceeded", new PaymentSucceeded(saga, id, UUID.randomUUID(), "ch", 2_400, "USD"));
        reply(id, FULFILLMENT, "LedgerEntryPosted", new LedgerEntryPosted(saga, id, UUID.randomUUID(), "CAPTURE"));
        assertThat(orderStatus(id)).isEqualTo("CONFIRMED");
        return id;
    }

    static List<String> sagaTypes() {
        return List.of(OrderSagas.FULFILLMENT, OrderSagas.REFUND);
    }
}
