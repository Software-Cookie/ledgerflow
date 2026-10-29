package com.ledgerflow.inventory.domain;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProductTest {

    @Test
    void allocateAndDeallocateMoveUnitsBetweenBuckets() {
        Product p = new Product("S", "n", "m", 100, "USD", 5);
        assertThat(p.canAllocate(5)).isTrue();
        assertThat(p.canAllocate(6)).isFalse();
        assertThat(p.canAllocate(0)).isFalse();
        p.allocate(3);
        assertThat(p.getAvailable()).isEqualTo(2);
        assertThat(p.getAllocated()).isEqualTo(3);
        p.deallocate(2);
        assertThat(p.getAvailable()).isEqualTo(4);
        assertThat(p.getAllocated()).isEqualTo(1);
        p.restock(10);
        assertThat(p.getAvailable()).isEqualTo(14);
    }

    @Test
    void refusesImpossibleMoves() {
        Product p = new Product("S", "n", "m", 100, "USD", 1);
        assertThatThrownBy(() -> p.allocate(2)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> p.deallocate(1)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> p.restock(0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void reservationLifecycle() {
        UUID order = UUID.randomUUID();
        Reservation r = Reservation.reserved(order, UUID.randomUUID(), List.of(new Reservation.Line("S", 1)));
        assertThat(r.isNew()).isTrue();
        assertThat(r.getId()).isEqualTo(order);
        r.markReleased("cancelled");
        assertThat(r.getStatus()).isEqualTo(Reservation.Status.RELEASED);
        assertThatThrownBy(() -> r.markReleased("again")).isInstanceOf(IllegalStateException.class);
        assertThat(Reservation.tombstone(order, null, "timeout").getReason()).contains("released before reserve");
        assertThat(Reservation.rejected(order, null, "OUT_OF_STOCK").getLines()).isEmpty();
    }
}
