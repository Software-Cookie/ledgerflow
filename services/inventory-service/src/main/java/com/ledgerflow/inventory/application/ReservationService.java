package com.ledgerflow.inventory.application;

import com.ledgerflow.events.messages.InventoryMessages.ReserveStock;
import com.ledgerflow.events.messages.InventoryMessages.StockLine;
import com.ledgerflow.inventory.domain.Product;
import com.ledgerflow.inventory.domain.ProductRepository;
import com.ledgerflow.inventory.domain.Reservation;
import com.ledgerflow.inventory.domain.ReservationRepository;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Reserves stock all-or-nothing. Runs inside the caller's (inbox) transaction. On a lost optimistic-lock race
 * the whole transaction fails and the dispatcher re-runs it; nothing is ever half-reserved.
 */
@Service
public class ReservationService {

    public sealed interface Outcome {
        record Reserved() implements Outcome {
        }

        record Rejected(String reason) implements Outcome {
        }
    }

    private final ProductRepository products;
    private final ReservationRepository reservations;
    private final MeterRegistry meters;

    public ReservationService(ProductRepository products, ReservationRepository reservations, MeterRegistry meters) {
        this.products = products;
        this.reservations = reservations;
        this.meters = meters;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Outcome reserve(ReserveStock cmd) {
        Optional<Reservation> existing = reservations.findById(cmd.orderId());
        if (existing.isPresent()) {
            return switch (existing.get().getStatus()) {
                case RESERVED -> new Outcome.Reserved(); // duplicate / retried command
                case RELEASED -> new Outcome.Rejected("RESERVATION_ALREADY_RELEASED");
                case REJECTED -> new Outcome.Rejected(existing.get().getReason());
            };
        }

        // Merge duplicate SKUs and lock products in a stable order.
        Map<String, Integer> wanted = new HashMap<>();
        Map<String, Long> prices = new HashMap<>();
        for (StockLine line : cmd.items()) {
            wanted.merge(line.sku(), line.quantity(), Math::addExact);
            prices.put(line.sku(), line.unitPriceMinor());
        }
        List<Product> touched = new ArrayList<>();
        List<String> skus = wanted.keySet().stream().sorted(Comparator.naturalOrder()).toList();
        for (String sku : skus) {
            Optional<Product> product = products.findById(sku);
            if (product.isEmpty()) {
                return reject(cmd, "UNKNOWN_SKU:" + sku);
            }
            Product p = product.get();
            if (!p.getCurrency().equals(cmd.currency())) {
                return reject(cmd, "CURRENCY_MISMATCH:" + sku);
            }
            if (p.getPriceMinor() != prices.get(sku)) {
                return reject(cmd, "PRICE_MISMATCH:" + sku);
            }
            if (!p.canAllocate(wanted.get(sku))) {
                return reject(cmd, "OUT_OF_STOCK:" + sku);
            }
            touched.add(p);
        }
        List<Reservation.Line> lines = new ArrayList<>();
        for (Product p : touched) {
            int quantity = wanted.get(p.getSku());
            p.allocate(quantity);
            lines.add(new Reservation.Line(p.getSku(), quantity));
        }
        // flush now so a version conflict surfaces here (inside the retry loop), not at commit
        products.saveAllAndFlush(touched);
        reservations.saveAndFlush(Reservation.reserved(cmd.orderId(), cmd.sagaId(), lines));
        meters.counter("ledgerflow.inventory.reservations", "outcome", "reserved").increment();
        return new Outcome.Reserved();
    }

    /** @return true if stock went back on the shelf, false if there was nothing to release (tombstone written). */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean release(UUID orderId, UUID sagaId, String reason) {
        Optional<Reservation> existing = reservations.findById(orderId);
        if (existing.isEmpty()) {
            reservations.saveAndFlush(Reservation.tombstone(orderId, sagaId, reason));
            return false;
        }
        Reservation reservation = existing.get();
        if (reservation.getStatus() != Reservation.Status.RESERVED) {
            return false; // already released or never reserved: idempotent no-op
        }
        List<Product> touched = new ArrayList<>();
        for (Reservation.Line line : reservation.getLines().stream().sorted(Comparator.comparing(Reservation.Line::sku)).toList()) {
            Product p = products.findById(line.sku()).orElseThrow();
            p.deallocate(line.quantity());
            touched.add(p);
        }
        products.saveAllAndFlush(touched);
        reservation.markReleased(reason);
        reservations.saveAndFlush(reservation);
        meters.counter("ledgerflow.inventory.reservations", "outcome", "released").increment();
        return true;
    }

    private Outcome reject(ReserveStock cmd, String reason) {
        reservations.saveAndFlush(Reservation.rejected(cmd.orderId(), cmd.sagaId(), reason));
        meters.counter("ledgerflow.inventory.reservations", "outcome", "rejected").increment();
        return new Outcome.Rejected(reason);
    }
}
