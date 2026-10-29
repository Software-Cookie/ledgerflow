package com.ledgerflow.inventory;

import com.ledgerflow.events.messages.InventoryMessages.ReserveStock;
import com.ledgerflow.events.messages.InventoryMessages.StockLine;
import com.ledgerflow.inventory.application.ReservationService;
import com.ledgerflow.inventory.application.ReservationService.Outcome;
import com.ledgerflow.inventory.domain.Product;
import com.ledgerflow.inventory.domain.Reservation;
import com.ledgerflow.inventory.domain.ReservationRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReservationIT extends InventoryTestBase {

    @Autowired ReservationService service;
    @Autowired ReservationRepository reservations;
    @Autowired PlatformTransactionManager txManager;

    @Test
    void reserveIsIdempotentPerOrder() {
        Product p = product(10, 500);
        UUID order = UUID.randomUUID();
        ReserveStock cmd = reserve(order, new StockLine(p.getSku(), 3, 500));
        assertThat(tx(() -> service.reserve(cmd))).isEqualTo(new Outcome.Reserved());
        assertThat(tx(() -> service.reserve(cmd))).isEqualTo(new Outcome.Reserved()); // retried command
        assertThat(products.findById(p.getSku()).orElseThrow().getAvailable()).isEqualTo(7);
    }

    @Test
    void allOrNothingAcrossLines() {
        Product a = product(10, 100);
        Product b = product(1, 200);
        UUID order = UUID.randomUUID();
        Outcome outcome = tx(() -> service.reserve(reserve(order, new StockLine(a.getSku(), 2, 100), new StockLine(b.getSku(), 5, 200))));
        assertThat(outcome).isEqualTo(new Outcome.Rejected("OUT_OF_STOCK:" + b.getSku()));
        assertThat(products.findById(a.getSku()).orElseThrow().getAvailable()).isEqualTo(10); // untouched
        assertThat(reservations.findById(order).orElseThrow().getStatus()).isEqualTo(Reservation.Status.REJECTED);
        // a rejected order stays rejected even if retried
        assertThat(tx(() -> service.reserve(reserve(order, new StockLine(a.getSku(), 1, 100)))))
                .isEqualTo(new Outcome.Rejected("OUT_OF_STOCK:" + b.getSku()));
    }

    @Test
    void duplicateSkuLinesAreMerged() {
        Product p = product(5, 100);
        UUID order = UUID.randomUUID();
        assertThat(tx(() -> service.reserve(reserve(order, new StockLine(p.getSku(), 2, 100), new StockLine(p.getSku(), 2, 100)))))
                .isEqualTo(new Outcome.Reserved());
        assertThat(products.findById(p.getSku()).orElseThrow().getAvailable()).isEqualTo(1);
        assertThat(reservations.findById(order).orElseThrow().getLines()).containsExactly(new Reservation.Line(p.getSku(), 4));
    }

    @Test
    void rejectsUnknownSkuWrongPriceAndWrongCurrency() {
        Product p = product(5, 100);
        assertThat(tx(() -> service.reserve(reserve(UUID.randomUUID(), new StockLine("NOPE", 1, 1)))))
                .isEqualTo(new Outcome.Rejected("UNKNOWN_SKU:NOPE"));
        assertThat(tx(() -> service.reserve(reserve(UUID.randomUUID(), new StockLine(p.getSku(), 1, 99)))))
                .isEqualTo(new Outcome.Rejected("PRICE_MISMATCH:" + p.getSku()));
        assertThat(tx(() -> service.reserve(new ReserveStock(UUID.randomUUID(), UUID.randomUUID(), "EUR",
                List.of(new StockLine(p.getSku(), 1, 100))))))
                .isEqualTo(new Outcome.Rejected("CURRENCY_MISMATCH:" + p.getSku()));
    }

    @Test
    void releaseReturnsStockAndIsIdempotent() {
        Product p = product(10, 100);
        UUID order = UUID.randomUUID();
        tx(() -> service.reserve(reserve(order, new StockLine(p.getSku(), 4, 100))));
        assertThat(tx(() -> service.release(order, UUID.randomUUID(), "payment failed"))).isTrue();
        assertThat(tx(() -> service.release(order, UUID.randomUUID(), "payment failed"))).isFalse();
        Product after = products.findById(p.getSku()).orElseThrow();
        assertThat(after.getAvailable()).isEqualTo(10);
        assertThat(after.getAllocated()).isZero();
    }

    @Test
    void releaseBeforeReserveBlocksTheLateReserve() {
        Product p = product(10, 100);
        UUID order = UUID.randomUUID();
        assertThat(tx(() -> service.release(order, UUID.randomUUID(), "saga timeout"))).isFalse(); // tombstone
        assertThat(tx(() -> service.reserve(reserve(order, new StockLine(p.getSku(), 1, 100)))))
                .isEqualTo(new Outcome.Rejected("RESERVATION_ALREADY_RELEASED"));
        assertThat(products.findById(p.getSku()).orElseThrow().getAvailable()).isEqualTo(10);
    }

    @Test
    void reservingOutsideATransactionIsRejected() {
        assertThatThrownBy(() -> service.reserve(reserve(UUID.randomUUID(), new StockLine("X", 1, 1))))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    private <T> T tx(Supplier<T> work) {
        return new TransactionTemplate(txManager).execute(s -> work.get());
    }
}
