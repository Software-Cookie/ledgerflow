package com.ledgerflow.ledger;

import com.ledgerflow.events.internal.ReconciliationSnapshots.OrderSnapshot;
import com.ledgerflow.events.internal.ReconciliationSnapshots.PaymentSnapshot;
import com.ledgerflow.ledger.application.LedgerService;
import com.ledgerflow.ledger.application.ReconciliationService;
import com.ledgerflow.ledger.application.ReconciliationService.Discrepancy;
import com.ledgerflow.money.Money;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Own context (own database) so the global checks only see this class's data. Its Kafka consumer is off so it
 * does not join the consumer group of the shared context.
 */
@TestPropertySource(properties = "ledgerflow.consumer.enabled=false")
class ReconciliationIT extends LedgerTestBase {

    @Autowired ReconciliationService reconciliation;
    @Autowired LedgerService ledger;
    @Autowired FakeSnapshots fake;
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;

    private final Instant old = Instant.parse("2026-01-01T00:00:00Z");

    @BeforeEach
    void reset() {
        fake.orders.clear();
        fake.payments.clear();
        fake.failing = false;
    }

    @Test
    void consistentWorldIsOk() throws Exception {
        UUID confirmed = UUID.randomUUID();
        ledger.postCapture(confirmed, "r-acme", Money.of(1_000, "USD"));
        fake.orders.add(new OrderSnapshot(confirmed, "CONFIRMED", 1_000, "USD", old));
        fake.payments.add(new PaymentSnapshot(confirmed, 1_000, 0, 1, 1_000, "USD"));

        UUID cancelled = UUID.randomUUID();
        ledger.postCapture(cancelled, "r-acme", Money.of(400, "USD"));
        ledger.reverseCapture(cancelled, "ledger timeout");
        fake.orders.add(new OrderSnapshot(cancelled, "CANCELLED", 400, "USD", old));
        fake.payments.add(new PaymentSnapshot(cancelled, 400, 400, 1, 0, "USD"));

        UUID refunded = UUID.randomUUID();
        ledger.postCapture(refunded, "r-acme", Money.of(800, "USD"));
        ledger.postRefund(refunded);
        fake.orders.add(new OrderSnapshot(refunded, "REFUNDED", 800, "USD", old));
        fake.payments.add(new PaymentSnapshot(refunded, 800, 800, 1, 0, "USD"));

        fake.orders.add(new OrderSnapshot(UUID.randomUUID(), "PENDING", 10, "USD", Instant.now())); // in flight

        ReconciliationService.Report report = reconciliation.run();
        assertThat(report.discrepancies()).isEmpty();
        assertThat(report.status()).isEqualTo(ReconciliationService.Status.OK);
        assertThat(report.summary()).containsEntry("ordersChecked", 3);

        mvc.perform(get("/ledger/reconciliation/runs/latest")).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("OK"));
    }

    @Test
    void detectsDoubleChargeMissingLedgerAndStuckOrders() {
        UUID doubleCharged = UUID.randomUUID();
        ledger.postCapture(doubleCharged, "r-acme", Money.of(500, "USD"));
        fake.orders.add(new OrderSnapshot(doubleCharged, "CONFIRMED", 500, "USD", old));
        fake.payments.add(new PaymentSnapshot(doubleCharged, 500, 0, 2, 1_000, "USD"));

        UUID notBooked = UUID.randomUUID();
        fake.orders.add(new OrderSnapshot(notBooked, "CONFIRMED", 300, "USD", old));
        fake.payments.add(new PaymentSnapshot(notBooked, 300, 0, 1, 300, "USD"));

        UUID kept = UUID.randomUUID();
        fake.orders.add(new OrderSnapshot(kept, "CANCELLED", 200, "USD", old));
        fake.payments.add(new PaymentSnapshot(kept, 200, 0, 1, 200, "USD"));

        UUID stuck = UUID.randomUUID();
        fake.orders.add(new OrderSnapshot(stuck, "PAID", 100, "USD", old));

        ReconciliationService.Report report = reconciliation.run();
        assertThat(report.status()).isEqualTo(ReconciliationService.Status.DISCREPANCIES);
        assertThat(report.discrepancies()).extracting(Discrepancy::type)
                .contains("DOUBLE_CHARGE", "PROVIDER_MISMATCH", "LEDGER_MISMATCH", "MONEY_KEPT_ON_CANCEL", "STUCK_ORDER");
    }

    @Test
    void detectsTamperedRunningBalanceAndOrphans() {
        UUID order = UUID.randomUUID();
        ledger.postCapture(order, "tamper", Money.of(1_000, "USD"));
        jdbc.update("UPDATE account SET balance_minor = balance_minor + 1 WHERE code = 'merchant:tamper:USD'");
        // order unknown to order-service -> orphan entry; payment unknown -> orphan payment
        fake.payments.add(new PaymentSnapshot(UUID.randomUUID(), 50, 0, 1, 50, "USD"));

        ReconciliationService.Report report = reconciliation.run();
        assertThat(report.discrepancies()).extracting(Discrepancy::type)
                .contains("BALANCE_DRIFT", "ORPHAN_LEDGER_ENTRY", "ORPHAN_PAYMENT");
        jdbc.update("UPDATE account SET balance_minor = balance_minor - 1 WHERE code = 'merchant:tamper:USD'");
    }

    @Test
    void unreachableServiceGivesErrorStatusNotAFalseOk() throws Exception {
        fake.failing = true;
        assertThat(reconciliation.run().status()).isEqualTo(ReconciliationService.Status.ERROR);
        mvc.perform(post("/ledger/reconciliation/runs")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ERROR"));
        mvc.perform(get("/ledger/reconciliation/runs?limit=5")).andExpect(status().isOk());
    }
}
