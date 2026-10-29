package com.ledgerflow.inventory;

import com.ledgerflow.events.EventEnvelope;
import com.ledgerflow.events.messages.InventoryMessages.StockLine;
import com.ledgerflow.inbox.EventDispatcher;
import com.ledgerflow.inventory.domain.Product;
import com.ledgerflow.inventory.domain.Reservation;
import com.ledgerflow.inventory.domain.ReservationRepository;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * NFR: "1000 concurrent orders for 100 items -> exactly 100 succeed".
 *
 * <p>Each order goes through the real production path - EventDispatcher (inbox) -> ReservationService (optimistic
 * lock) -> outbox reply - from 64 threads released at the same instant. A lost optimistic-lock race re-runs the
 * transaction; a request that still loses after the quick retries is retried again by the test, exactly like the
 * retry topic would do in production.</p>
 */
class OversellingIT extends InventoryTestBase {

    private static final int ORDERS = 1000;
    private static final int STOCK = 100;

    @Autowired EventDispatcher dispatcher;
    @Autowired ReservationRepository reservations;
    @Autowired JdbcTemplate jdbc;
    @Autowired MeterRegistry meters;

    @Test
    void thousandConcurrentOrdersForHundredUnitsReserveExactlyHundred() throws Exception {
        Product limited = product(STOCK, 2_900);
        List<UUID> orders = new ArrayList<>();
        for (int i = 0; i < ORDERS; i++) {
            orders.add(UUID.randomUUID());
        }
        double conflictsBefore = conflicts();

        ExecutorService pool = Executors.newFixedThreadPool(64);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger escalatedToRetryTopic = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();
        for (UUID order : orders) {
            EventEnvelope command = envelope("ReserveStock", order, reserve(order, new StockLine(limited.getSku(), 1, 2_900)));
            futures.add(pool.submit(() -> {
                start.await();
                while (true) {
                    try {
                        dispatcher.dispatch(command);
                        return null;
                    } catch (RuntimeException e) {
                        escalatedToRetryTopic.incrementAndGet(); // production: retry topic redelivers later
                    }
                }
            }));
        }
        long t0 = System.nanoTime();
        start.countDown();
        for (Future<?> f : futures) {
            f.get(5, TimeUnit.MINUTES);
        }
        long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
        pool.shutdown();

        Map<Reservation.Status, Long> byStatus = reservations.findAllById(orders).stream()
                .collect(Collectors.groupingBy(Reservation::getStatus, Collectors.counting()));
        Product after = products.findById(limited.getSku()).orElseThrow();

        System.out.printf("Overselling test: %d orders in %d ms, %s, optimistic conflicts re-run=%.0f, escalated=%d%n",
                ORDERS, ms, byStatus, conflicts() - conflictsBefore, escalatedToRetryTopic.get());

        assertThat(byStatus.get(Reservation.Status.RESERVED)).isEqualTo(STOCK);
        assertThat(byStatus.get(Reservation.Status.REJECTED)).isEqualTo(ORDERS - STOCK);
        assertThat(after.getAvailable()).isZero();
        assertThat(after.getAllocated()).isEqualTo(STOCK);
        assertThat(after.getVersion()).as("one version bump per successful reservation").isEqualTo(STOCK);

        // every order got exactly one reply event in the outbox, written in the same transaction
        Long replies = jdbc.queryForObject("SELECT count(*) FROM outbox_event WHERE aggregate_id IN (SELECT order_id::text FROM reservation WHERE order_id = ANY(?))",
                Long.class, (Object) orders.toArray(UUID[]::new));
        assertThat(replies).isEqualTo(ORDERS);
        Long reservedEvents = jdbc.queryForObject("SELECT count(*) FROM outbox_event WHERE event_type = 'StockReserved' AND aggregate_id = ANY(?)",
                Long.class, (Object) orders.stream().map(UUID::toString).toArray(String[]::new));
        assertThat(reservedEvents).isEqualTo(STOCK);
        assertThat(conflicts() - conflictsBefore).as("the optimistic lock really was contended").isPositive();
    }

    private double conflicts() {
        var counter = meters.find("ledgerflow.consumer.conflicts").counter();
        return counter == null ? 0 : counter.count();
    }
}
