package com.ledgerflow.payment.web;

import com.ledgerflow.events.internal.ReconciliationSnapshots.PaymentSnapshot;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Snapshot for ledger-service's reconciliation job. Combines our payments with what the provider says really
 * happened (provider_charge / provider_refund), which is how a double charge would be caught.
 * Internal only: the gateway does not route /internal/**.
 */
@RestController
public class InternalReconciliationController {

    private final JdbcTemplate jdbc;

    public InternalReconciliationController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/internal/reconciliation/payments")
    public List<PaymentSnapshot> payments() {
        return jdbc.query("""
                SELECT p.order_id, p.currency,
                       CASE WHEN p.status IN ('SUCCEEDED', 'REFUNDED') THEN p.amount_minor ELSE 0 END AS captured,
                       p.refunded_minor,
                       COALESCE(c.charges, 0) AS provider_charges,
                       COALESCE(c.net, 0)     AS provider_net
                FROM payment p
                LEFT JOIN (
                    SELECT order_ref,
                           count(*) FILTER (WHERE status = 'SUCCEEDED') AS charges,
                           COALESCE(sum(amount_minor - refunded_minor) FILTER (WHERE status = 'SUCCEEDED'), 0) AS net
                    FROM provider_charge GROUP BY order_ref
                ) c ON c.order_ref = p.order_id::text
                WHERE p.source = 'ORDER'""", (rs, i) -> new PaymentSnapshot(rs.getObject("order_id", UUID.class),
                rs.getLong("captured"), rs.getLong("refunded_minor"), rs.getInt("provider_charges"),
                rs.getLong("provider_net"), rs.getString("currency")));
    }
}
