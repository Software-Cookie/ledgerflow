package com.ledgerflow.query.application;

import com.fasterxml.jackson.core.type.TypeReference;
import com.ledgerflow.events.EventEnvelope;
import com.ledgerflow.events.EventJson;
import com.ledgerflow.events.messages.OrderMessages.OrderItem;
import com.ledgerflow.events.messages.OrderMessages.OrderStatusChanged;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Projects OrderStatusChanged events into the read model.
 *
 * <p>Idempotent and order-independent by construction, using the aggregate version carried by every event:</p>
 * <ul>
 *   <li>the upsert only overwrites when {@code stored.version < incoming.version}, so a stale or duplicate event
 *       is a no-op and the view always reflects the newest state;</li>
 *   <li>history rows are keyed by (order, version), so a duplicate collapses and a late event fills its gap.</li>
 * </ul>
 * No inbox table is needed: applying the same event twice gives the same result.
 */
@Service
public class OrderProjection {

    public enum Applied { NEWER, STALE_OR_DUPLICATE }

    public record OrderView(UUID orderId, String customerId, String merchantId, String status, String reason,
                            long amountMinor, String currency, List<OrderItem> items, int itemCount, long version,
                            Instant createdAt, Instant updatedAt) {
    }

    public record HistoryEntry(long version, String status, String reason, Instant occurredAt) {
    }

    private static final TypeReference<List<OrderItem>> ITEMS = new TypeReference<>() {
    };

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final MeterRegistry meters;

    public OrderProjection(JdbcTemplate jdbc, Clock clock, MeterRegistry meters) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.meters = meters;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Applied apply(EventEnvelope event) {
        OrderStatusChanged e = event.payloadAs(OrderStatusChanged.class);
        Timestamp at = Timestamp.from(event.occurredAt());
        int itemCount = e.items() == null ? 0 : e.items().stream().mapToInt(OrderItem::quantity).sum();

        jdbc.update("""
                        INSERT INTO order_view_history (order_id, version, status, reason, occurred_at, event_id)
                        VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (order_id, version) DO NOTHING""",
                e.orderId(), event.aggregateVersion(), e.status(), e.reason(), at, event.eventId());

        int changed = jdbc.update("""
                        INSERT INTO order_view (order_id, customer_id, merchant_id, status, reason, amount_minor, currency,
                                                items, item_count, version, last_event_id, created_at, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        ON CONFLICT (order_id) DO UPDATE SET
                            status = EXCLUDED.status, reason = EXCLUDED.reason, version = EXCLUDED.version,
                            last_event_id = EXCLUDED.last_event_id, updated_at = EXCLUDED.updated_at,
                            created_at = LEAST(order_view.created_at, EXCLUDED.created_at)
                        WHERE order_view.version < EXCLUDED.version""",
                e.orderId(), e.customerId(), e.merchantId(), e.status(), e.reason(), e.amountMinor(), e.currency(),
                EventJson.write(e.items() == null ? List.of() : e.items()), itemCount, event.aggregateVersion(),
                event.eventId(), at, at);
        if (changed == 0) {
            // stale event: still remember the earliest time we saw the order (creation may arrive late)
            jdbc.update("UPDATE order_view SET created_at = LEAST(created_at, ?) WHERE order_id = ?", at, e.orderId());
        }
        meters.timer("ledgerflow.projection.lag").record(Duration.between(event.occurredAt(), clock.instant()).abs());
        Applied result = changed == 1 ? Applied.NEWER : Applied.STALE_OR_DUPLICATE;
        meters.counter("ledgerflow.projection.events", "result", result.name().toLowerCase()).increment();
        return result;
    }

    @Transactional(readOnly = true)
    public List<OrderView> ordersOf(String customerId, int limit, int offset) {
        return jdbc.query("SELECT * FROM order_view WHERE customer_id = ? ORDER BY created_at DESC, order_id LIMIT ? OFFSET ?",
                (rs, i) -> view(rs), customerId, limit, offset);
    }

    @Transactional(readOnly = true)
    public Optional<OrderView> order(UUID orderId) {
        return jdbc.query("SELECT * FROM order_view WHERE order_id = ?", (rs, i) -> view(rs), orderId).stream().findFirst();
    }

    @Transactional(readOnly = true)
    public List<HistoryEntry> history(UUID orderId) {
        return jdbc.query("SELECT version, status, reason, occurred_at FROM order_view_history WHERE order_id = ? ORDER BY version",
                (rs, i) -> new HistoryEntry(rs.getLong("version"), rs.getString("status"), rs.getString("reason"),
                        rs.getTimestamp("occurred_at").toInstant()), orderId);
    }

    public record Summary(String customerId, long orders, long confirmed, long spentMinor, String currency) {
    }

    @Transactional(readOnly = true)
    public Summary summary(String customerId) {
        return jdbc.queryForObject("""
                SELECT count(*) AS orders,
                       count(*) FILTER (WHERE status = 'CONFIRMED') AS confirmed,
                       COALESCE(sum(amount_minor) FILTER (WHERE status = 'CONFIRMED'), 0) AS spent,
                       COALESCE(min(currency), 'USD') AS currency
                FROM order_view WHERE customer_id = ?""", (rs, i) -> new Summary(customerId, rs.getLong("orders"),
                rs.getLong("confirmed"), rs.getLong("spent"), rs.getString("currency")), customerId);
    }

    private static OrderView view(java.sql.ResultSet rs) throws java.sql.SQLException {
        List<OrderItem> items;
        try {
            items = EventJson.mapper().readValue(rs.getString("items"), ITEMS);
        } catch (Exception ex) {
            items = List.of();
        }
        return new OrderView(rs.getObject("order_id", UUID.class), rs.getString("customer_id"), rs.getString("merchant_id"),
                rs.getString("status"), rs.getString("reason"), rs.getLong("amount_minor"), rs.getString("currency"), items,
                rs.getInt("item_count"), rs.getLong("version"), rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant());
    }
}
