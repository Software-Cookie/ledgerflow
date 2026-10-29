package com.ledgerflow.order.domain;

import com.ledgerflow.order.saga.SagaDefinition;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OrderTest {

    private final Instant now = Instant.parse("2026-10-29T10:00:00Z");

    private Order order() {
        return Order.place(UUID.randomUUID(), "alice", "alice@example.com", "acme", "USD",
                List.of(new Order.Item("A", 2, 1_000), new Order.Item("B", 1, 499)), now);
    }

    @Test
    void totalIsComputedInMinorUnits() {
        Order o = order();
        assertThat(o.getAmountMinor()).isEqualTo(2_499);
        assertThat(o.amount().format()).isEqualTo("USD 24.99");
        assertThat(o.getStatus()).isEqualTo(OrderStatus.PENDING);
        assertThat(o.getVersion()).isEqualTo(1);
        assertThat(o.isNew()).isTrue();
    }

    @Test
    void happyPathTransitionsBumpTheVersion() {
        Order o = order();
        assertThat(o.markStockReserved(now)).isEqualTo(new Order.Transition(OrderStatus.PENDING, OrderStatus.STOCK_RESERVED));
        o.markPaid(now);
        o.confirm(now);
        assertThat(o.getStatus()).isEqualTo(OrderStatus.CONFIRMED);
        assertThat(o.getVersion()).isEqualTo(4);
        o.markRefunded(now);
        assertThat(o.getStatus()).isEqualTo(OrderStatus.REFUNDED);
        assertThat(o.getVersion()).isEqualTo(5);
    }

    @Test
    void illegalTransitionsAreRefused() {
        Order o = order();
        assertThatThrownBy(() -> o.confirm(now)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> o.markRefunded(now)).isInstanceOf(IllegalStateException.class);
        o.cancel("payment declined", now);
        assertThat(o.getStatusReason()).isEqualTo("payment declined");
        assertThatThrownBy(() -> o.markStockReserved(now)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> o.cancel("again", now)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void invalidOrdersCannotBeCreated() {
        assertThatThrownBy(() -> Order.place(UUID.randomUUID(), "a", null, "m", "USD", List.of(), now))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Order.place(UUID.randomUUID(), "a", null, "m", "USD", List.of(new Order.Item("X", 1, 0)), now))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("positive");
        assertThatThrownBy(() -> new Order.Item("X", 0, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Order.Item("X", 1, -1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Order.place(UUID.randomUUID(), "a", null, "m", "ZZZ", List.of(new Order.Item("X", 1, 1)), now))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void statusMachine() {
        assertThat(OrderStatus.PENDING.canMoveTo(OrderStatus.CANCELLED)).isTrue();
        assertThat(OrderStatus.CONFIRMED.canMoveTo(OrderStatus.CANCELLED)).isFalse();
        assertThat(OrderStatus.CANCELLED.next()).isEmpty();
        assertThat(OrderStatus.CONFIRMED.isFinal()).isTrue();
        assertThat(OrderStatus.PAID.isFinal()).isFalse();
    }

    @Test
    void sagaDefinitionValidation() {
        assertThatThrownBy(() -> new SagaDefinition("X", List.of(), c -> { }, c -> { }, c -> { }))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SagaDefinition.Step.named("S").send(c -> "cmd").compensateWith(c -> "undo").build())
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("completion event");
        assertThatThrownBy(() -> SagaDefinition.Step.named("S").send(c -> "cmd").timeout(Duration.ofSeconds(1), 0).build())
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(SagaDefinition.Step.named("S").send(c -> "cmd").build().compensable()).isFalse();
    }
}
