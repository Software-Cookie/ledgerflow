package com.ledgerflow.ledger.application;

import com.fasterxml.jackson.core.type.TypeReference;
import com.ledgerflow.events.EventJson;
import com.ledgerflow.events.internal.ReconciliationSnapshots.OrderSnapshot;
import com.ledgerflow.events.internal.ReconciliationSnapshots.PaymentSnapshot;
import com.ledgerflow.ledger.persistence.LedgerRepository;
import com.ledgerflow.ledger.persistence.LedgerRepository.OrderPostings;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The proof. Runs on a schedule (and on demand) and checks:
 * <ol>
 *   <li>every journal entry is balanced; the trial balance is zero per currency</li>
 *   <li>every account's running total equals the sum of its lines</li>
 *   <li>CONFIRMED orders: charged exactly once for the full amount, captured in the ledger, not reversed</li>
 *   <li>CANCELLED orders: no money kept (net charge 0) and no net ledger effect</li>
 *   <li>REFUNDED orders: charged and refunded in full, refund entry posted</li>
 *   <li>the provider never charged an order twice (no double charges)</li>
 *   <li>no order is stuck in a non-final state for too long</li>
 * </ol>
 */
@Service
public class ReconciliationService {

    public enum Status { OK, DISCREPANCIES, ERROR }

    public record Discrepancy(String type, UUID orderId, String detail) {
    }

    public record Report(UUID id, Instant startedAt, Instant finishedAt, Status status, Map<String, Object> summary,
                         List<Discrepancy> discrepancies) {
    }

    private static final Logger log = LoggerFactory.getLogger(ReconciliationService.class);
    private static final Set<String> FINAL = Set.of("CONFIRMED", "CANCELLED", "REFUNDED");

    private final LedgerRepository ledger;
    private final SnapshotSources.Orders orders;
    private final SnapshotSources.Payments payments;
    private final JdbcTemplate jdbc;
    private final LedgerProperties.Reconciliation config;
    private final Clock clock;
    private final AtomicLong lastDiscrepancies = new AtomicLong();

    public ReconciliationService(LedgerRepository ledger, SnapshotSources.Orders orders, SnapshotSources.Payments payments,
                                 JdbcTemplate jdbc, LedgerProperties properties, Clock clock, MeterRegistry meters) {
        this.ledger = ledger;
        this.orders = orders;
        this.payments = payments;
        this.jdbc = jdbc;
        this.config = properties.reconciliation();
        this.clock = clock;
        meters.gauge("ledgerflow.reconciliation.discrepancies", lastDiscrepancies);
    }

    @Scheduled(fixedDelayString = "${ledgerflow.ledger.reconciliation.interval:PT5M}",
            initialDelayString = "${ledgerflow.ledger.reconciliation.initial-delay:PT1M}")
    public void scheduled() {
        if (config.enabled()) {
            run();
        }
    }

    public Report run() {
        Instant started = clock.instant();
        List<Discrepancy> found = new ArrayList<>();
        Map<String, Object> summary = new LinkedHashMap<>();
        Status status;
        try {
            checkLedger(found, summary);
            checkAgainstServices(found, summary, started);
            status = found.isEmpty() ? Status.OK : Status.DISCREPANCIES;
        } catch (RuntimeException e) {
            log.error("Reconciliation could not complete", e);
            summary.put("error", e.getClass().getSimpleName() + ": " + e.getMessage());
            status = Status.ERROR;
        }
        Report report = new Report(UUID.randomUUID(), started, clock.instant(), status, summary, found);
        save(report);
        lastDiscrepancies.set(found.size());
        if (status == Status.OK) {
            log.info("Reconciliation OK: {}", summary);
        } else {
            log.warn("Reconciliation {}: {} discrepancies, summary {}", status, found.size(), summary);
        }
        return report;
    }

    private void checkLedger(List<Discrepancy> found, Map<String, Object> summary) {
        List<UUID> unbalanced = ledger.unbalancedEntries();
        unbalanced.forEach(id -> found.add(new Discrepancy("UNBALANCED_ENTRY", null, "entry " + id)));
        ledger.balanceDrift().forEach(d -> found.add(new Discrepancy("BALANCE_DRIFT", null,
                d.code() + ": stored balance " + d.storedBalance() + " but lines give " + d.expectedBalance())));
        List<LedgerRepository.TrialBalance> trial = ledger.trialBalance();
        trial.stream().filter(t -> !t.balanced()).forEach(t -> found.add(new Discrepancy("TRIAL_BALANCE", null,
                t.currency() + " debits " + t.debits() + " != credits " + t.credits())));
        summary.put("trialBalance", trial);
        summary.put("unbalancedEntries", unbalanced.size());
    }

    private void checkAgainstServices(List<Discrepancy> found, Map<String, Object> summary, Instant now) {
        List<OrderSnapshot> orderList = orders.orders();
        Map<UUID, PaymentSnapshot> paymentsByOrder = payments.payments().stream()
                .collect(Collectors.toMap(PaymentSnapshot::orderId, Function.identity(), (a, b) -> a));
        Map<UUID, OrderPostings> postings = ledger.postingsByOrder();
        Map<String, Integer> byStatus = new HashMap<>();
        int checked = 0;

        for (OrderSnapshot o : orderList) {
            byStatus.merge(o.status(), 1, Integer::sum);
            boolean inFlight = o.updatedAt() != null && o.updatedAt().isAfter(now.minus(config.grace()));
            PaymentSnapshot p = paymentsByOrder.get(o.orderId());
            OrderPostings l = postings.get(o.orderId());
            long charged = p == null ? 0 : p.capturedMinor();
            long refunded = p == null ? 0 : p.refundedMinor();
            long providerNet = p == null ? 0 : p.providerNetMinor();
            int providerCharges = p == null ? 0 : p.providerCharges();
            long captured = l == null ? 0 : l.capturedMinor();
            boolean reversed = l != null && l.captureReversed();
            long ledgerRefunded = l == null ? 0 : l.refundedMinor();

            if (providerCharges > 1) {
                found.add(new Discrepancy("DOUBLE_CHARGE", o.orderId(), "provider charged " + providerCharges + " times"));
            }
            if (!FINAL.contains(o.status())) {
                if (o.updatedAt() != null && o.updatedAt().isBefore(now.minus(config.stuckThreshold()))) {
                    found.add(new Discrepancy("STUCK_ORDER", o.orderId(), o.status() + " since " + o.updatedAt()));
                }
                continue;
            }
            if (inFlight) {
                continue;
            }
            checked++;
            switch (o.status()) {
                case "CONFIRMED" -> {
                    expect(found, o, charged == o.amountMinor(), "PAYMENT_MISMATCH", "charged " + charged + " expected " + o.amountMinor());
                    expect(found, o, refunded == 0, "UNEXPECTED_REFUND", "refunded " + refunded);
                    expect(found, o, providerNet == o.amountMinor(), "PROVIDER_MISMATCH", "provider net " + providerNet);
                    expect(found, o, captured == o.amountMinor() && !reversed, "LEDGER_MISMATCH",
                            "ledger captured " + captured + (reversed ? " (reversed)" : ""));
                }
                case "CANCELLED" -> {
                    expect(found, o, charged - refunded == 0, "MONEY_KEPT_ON_CANCEL", "charged " + charged + " refunded " + refunded);
                    expect(found, o, providerNet == 0, "PROVIDER_MISMATCH", "provider net " + providerNet);
                    expect(found, o, captured == 0 || reversed, "LEDGER_NOT_REVERSED", "ledger captured " + captured);
                }
                case "REFUNDED" -> {
                    expect(found, o, charged == o.amountMinor() && refunded == o.amountMinor(), "REFUND_MISMATCH",
                            "charged " + charged + " refunded " + refunded);
                    expect(found, o, providerNet == 0, "PROVIDER_MISMATCH", "provider net " + providerNet);
                    expect(found, o, captured == o.amountMinor() && ledgerRefunded == o.amountMinor(), "LEDGER_REFUND_MISMATCH",
                            "ledger captured " + captured + " refunded " + ledgerRefunded);
                }
                default -> {
                    // not reachable: FINAL contains only the three cases above
                }
            }
        }
        Set<UUID> known = orderList.stream().map(OrderSnapshot::orderId).collect(Collectors.toSet());
        paymentsByOrder.values().stream().filter(p -> !known.contains(p.orderId()) && p.providerNetMinor() != 0)
                .forEach(p -> found.add(new Discrepancy("ORPHAN_PAYMENT", p.orderId(), "provider net " + p.providerNetMinor())));
        postings.values().stream().filter(l -> !known.contains(l.orderId()))
                .forEach(l -> found.add(new Discrepancy("ORPHAN_LEDGER_ENTRY", l.orderId(), "captured " + l.capturedMinor())));

        summary.put("orders", orderList.size());
        summary.put("ordersByStatus", byStatus);
        summary.put("ordersChecked", checked);
        summary.put("paymentsSeen", paymentsByOrder.size());
        summary.put("ordersWithLedgerEntries", postings.size());
    }

    private static void expect(List<Discrepancy> found, OrderSnapshot o, boolean ok, String type, String detail) {
        if (!ok) {
            found.add(new Discrepancy(type, o.orderId(), o.status() + " order " + o.amountMinor() + " " + o.currency() + ": " + detail));
        }
    }

    private void save(Report r) {
        jdbc.update("INSERT INTO reconciliation_run (id, started_at, finished_at, status, summary, discrepancies) VALUES (?, ?, ?, ?, ?, ?)",
                r.id(), Timestamp.from(r.startedAt()), Timestamp.from(r.finishedAt()), r.status().name(),
                EventJson.write(r.summary()), EventJson.write(r.discrepancies()));
    }

    public Optional<Report> latest() {
        return runs(1).stream().findFirst();
    }

    public List<Report> runs(int limit) {
        return jdbc.query("SELECT * FROM reconciliation_run ORDER BY started_at DESC LIMIT ?", (rs, i) -> new Report(
                rs.getObject("id", UUID.class), rs.getTimestamp("started_at").toInstant(), rs.getTimestamp("finished_at").toInstant(),
                Status.valueOf(rs.getString("status")), readMap(rs.getString("summary")), readList(rs.getString("discrepancies"))), limit);
    }

    private static Map<String, Object> readMap(String json) {
        try {
            return EventJson.mapper().readValue(json, new TypeReference<>() {
            });
        } catch (Exception e) {
            return Map.of();
        }
    }

    private static List<Discrepancy> readList(String json) {
        try {
            return EventJson.mapper().readValue(json, new TypeReference<>() {
            });
        } catch (Exception e) {
            return List.of();
        }
    }
}
