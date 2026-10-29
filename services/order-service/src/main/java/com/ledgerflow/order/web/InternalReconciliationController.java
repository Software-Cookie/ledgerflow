package com.ledgerflow.order.web;

import com.ledgerflow.events.internal.ReconciliationSnapshots.OrderSnapshot;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** Snapshot for ledger-service's reconciliation job. Internal only (not routed by the gateway). */
@RestController
public class InternalReconciliationController {

    private final JdbcTemplate jdbc;

    public InternalReconciliationController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/internal/reconciliation/orders")
    public List<OrderSnapshot> orders() {
        return jdbc.query("SELECT id, status, amount_minor, currency, updated_at FROM orders",
                (rs, i) -> new OrderSnapshot(rs.getObject("id", UUID.class), rs.getString("status"),
                        rs.getLong("amount_minor"), rs.getString("currency"), rs.getTimestamp("updated_at").toInstant()));
    }
}
