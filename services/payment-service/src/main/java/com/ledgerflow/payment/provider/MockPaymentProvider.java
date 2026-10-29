package com.ledgerflow.payment.provider;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A stand-in for Stripe/Adyen. Behaves like a real PSP in the ways that matter for correctness:
 * <ul>
 *   <li>charges are deduplicated by idempotency key (same key -> same charge, never a second one)</li>
 *   <li>its state is durable and independent of our transactions (written with REQUIRES_NEW)</li>
 *   <li>it can decline, time out <em>after</em> charging, settle asynchronously and send duplicate webhooks</li>
 * </ul>
 */
@Component
public class MockPaymentProvider {

    public record Charge(String id, String idempotencyKey, String orderRef, String status, String failureReason,
                         long amountMinor, String currency, long refundedMinor, Instant settleAt) {
        public boolean isFinal() {
            return !"PENDING".equals(status);
        }
    }

    public record Refund(String id, String chargeId, long amountMinor) {
    }

    private static final Logger log = LoggerFactory.getLogger(MockPaymentProvider.class);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate requiresNew;
    private final AtomicReference<ProviderSettings> settings;
    private final Clock clock;

    public MockPaymentProvider(JdbcTemplate jdbc, PlatformTransactionManager txManager, ProviderProperties properties, Clock clock) {
        this.jdbc = jdbc;
        this.requiresNew = new TransactionTemplate(txManager);
        this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.settings = new AtomicReference<>(properties.toSettings());
        this.clock = clock;
    }

    public ProviderSettings settings() {
        return settings.get();
    }

    public void update(ProviderSettings next) {
        settings.set(next);
        log.warn("Mock provider settings changed: {}", next);
    }

    public Charge charge(String idempotencyKey, String orderRef, String customerId, long amountMinor, String currency) {
        ProviderSettings s = settings.get();
        sleep(s.latencyMs());
        Charge charge = requiresNew.execute(status -> {
            Optional<Charge> existing = find(idempotencyKey);
            if (existing.isPresent()) {
                return existing.get(); // idempotent replay: no new charge
            }
            ThreadLocalRandom rnd = ThreadLocalRandom.current();
            boolean declined = rnd.nextInt(100) < s.failurePercent();
            boolean async = rnd.nextInt(100) < s.asyncPercent();
            String finalStatus = declined ? "FAILED" : "SUCCEEDED";
            Instant now = clock.instant();
            Instant settleAt = async ? now.plusMillis(s.asyncDelayMs()) : now;
            String id = "ch_" + UUID.randomUUID().toString().replace("-", "").substring(0, 24);
            int inserted = jdbc.update("""
                            INSERT INTO provider_charge (id, idempotency_key, order_ref, customer_id, amount_minor, currency, status,
                                                         final_status, failure_reason, settle_at, webhooks_to_send, created_at)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (idempotency_key) DO NOTHING""",
                    id, idempotencyKey, orderRef, customerId, amountMinor, currency, async ? "PENDING" : finalStatus,
                    finalStatus, declined ? "card_declined" : null, Timestamp.from(settleAt), 1 + s.duplicateWebhooks(),
                    Timestamp.from(now));
            return find(idempotencyKey).orElseThrow(() -> new IllegalStateException("charge vanished, inserted=" + inserted));
        });
        if (ThreadLocalRandom.current().nextInt(100) < s.timeoutPercent()) {
            // The worst case for a payment system: the money moved, but we never hear about it.
            throw new ProviderTimeoutException("provider timed out (charge " + charge.id() + " was recorded)");
        }
        return charge;
    }

    /** Looks up a charge, settling it first if its async delay has passed. */
    public Optional<Charge> retrieve(String idempotencyKey) {
        sleep(settings.get().latencyMs());
        return requiresNew.execute(status -> {
            settleDue(idempotencyKey);
            return find(idempotencyKey);
        });
    }

    public Refund refund(String idempotencyKey, String chargeId, long amountMinor) {
        sleep(settings.get().latencyMs());
        return requiresNew.execute(status -> {
            List<Refund> existing = jdbc.query("SELECT id, charge_id, amount_minor FROM provider_refund WHERE idempotency_key = ?",
                    (rs, i) -> new Refund(rs.getString(1), rs.getString(2), rs.getLong(3)), idempotencyKey);
            if (!existing.isEmpty()) {
                return existing.get(0);
            }
            Charge charge = jdbc.query("SELECT * FROM provider_charge WHERE id = ? FOR UPDATE", CHARGE, chargeId).stream()
                    .findFirst().orElseThrow(() -> new IllegalArgumentException("no such charge " + chargeId));
            if (!"SUCCEEDED".equals(charge.status())) {
                throw new IllegalStateException("charge " + chargeId + " is " + charge.status() + ", cannot refund");
            }
            if (charge.refundedMinor() + amountMinor > charge.amountMinor()) {
                throw new IllegalStateException("refund exceeds charge " + chargeId);
            }
            String id = "re_" + UUID.randomUUID().toString().replace("-", "").substring(0, 24);
            jdbc.update("INSERT INTO provider_refund (id, idempotency_key, charge_id, amount_minor) VALUES (?, ?, ?, ?)",
                    id, idempotencyKey, chargeId, amountMinor);
            jdbc.update("UPDATE provider_charge SET refunded_minor = refunded_minor + ? WHERE id = ?", amountMinor, chargeId);
            return new Refund(id, chargeId, amountMinor);
        });
    }

    /** Settles every PENDING charge whose time has come (called by the webhook dispatcher). */
    public int settleDue() {
        return jdbc.update("UPDATE provider_charge SET status = final_status WHERE status = 'PENDING' AND settle_at <= ?",
                Timestamp.from(clock.instant()));
    }

    private void settleDue(String idempotencyKey) {
        jdbc.update("UPDATE provider_charge SET status = final_status WHERE idempotency_key = ? AND status = 'PENDING' AND settle_at <= ?",
                idempotencyKey, Timestamp.from(clock.instant()));
    }

    private Optional<Charge> find(String idempotencyKey) {
        return jdbc.query("SELECT * FROM provider_charge WHERE idempotency_key = ?", CHARGE, idempotencyKey).stream().findFirst();
    }

    static final RowMapper<Charge> CHARGE = (rs, i) -> new Charge(rs.getString("id"), rs.getString("idempotency_key"),
            rs.getString("order_ref"), rs.getString("status"), rs.getString("failure_reason"), rs.getLong("amount_minor"),
            rs.getString("currency"), rs.getLong("refunded_minor"), rs.getTimestamp("settle_at").toInstant());

    private static void sleep(int ms) {
        if (ms <= 0) {
            return;
        }
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ProviderTimeoutException("interrupted");
        }
    }
}
