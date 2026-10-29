package com.ledgerflow.order.domain;

import com.ledgerflow.money.Money;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embeddable;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OrderColumn;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import org.springframework.data.domain.Persistable;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * The order aggregate. Status changes only through the methods below, which enforce {@link OrderStatus} rules
 * and bump {@link #version} (sent in every OrderStatusChanged event so read models can drop stale events).
 */
@Entity
@Table(name = "orders")
public class Order implements Persistable<UUID> {

    @Embeddable
    public record Item(String sku, int quantity, @Column(name = "unit_price_minor") long unitPriceMinor) {
        public Item {
            Objects.requireNonNull(sku);
            if (quantity <= 0) {
                throw new IllegalArgumentException("quantity must be positive");
            }
            if (unitPriceMinor < 0) {
                throw new IllegalArgumentException("price must not be negative");
            }
        }
    }

    /** A status change, ready to be published. */
    public record Transition(OrderStatus from, OrderStatus to) {
    }

    @Id
    private UUID id;
    @Column(name = "customer_id")
    private String customerId;
    @Column(name = "customer_email")
    private String customerEmail;
    @Column(name = "merchant_id")
    private String merchantId;
    private String currency;
    @Column(name = "amount_minor")
    private long amountMinor;
    @Enumerated(EnumType.STRING)
    private OrderStatus status;
    @Column(name = "status_reason")
    private String statusReason;
    private long version;
    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "order_item", joinColumns = @JoinColumn(name = "order_id"))
    @OrderColumn(name = "line_no")
    private List<Item> items = new ArrayList<>();
    @Column(name = "created_at")
    private Instant createdAt;
    @Column(name = "updated_at")
    private Instant updatedAt;
    @Transient
    private boolean isNew;

    protected Order() {
    }

    public static Order place(UUID id, String customerId, String customerEmail, String merchantId, String currency,
                              List<Item> items, Instant now) {
        if (items == null || items.isEmpty()) {
            throw new IllegalArgumentException("an order needs at least one item");
        }
        Order o = new Order();
        o.id = id;
        o.customerId = Objects.requireNonNull(customerId);
        o.customerEmail = customerEmail;
        o.merchantId = Objects.requireNonNull(merchantId);
        o.currency = currency;
        o.items = new ArrayList<>(items);
        Money total = Money.zero(currency);
        for (Item item : items) {
            total = total.plus(Money.of(item.unitPriceMinor(), currency).times(item.quantity()));
        }
        if (!total.isPositive()) {
            throw new IllegalArgumentException("order total must be positive");
        }
        o.amountMinor = total.amountMinor();
        o.status = OrderStatus.PENDING;
        o.version = 1;
        o.createdAt = now;
        o.updatedAt = now;
        o.isNew = true;
        return o;
    }

    public Transition markStockReserved(Instant now) {
        return move(OrderStatus.STOCK_RESERVED, null, now);
    }

    public Transition markPaid(Instant now) {
        return move(OrderStatus.PAID, null, now);
    }

    public Transition confirm(Instant now) {
        return move(OrderStatus.CONFIRMED, null, now);
    }

    public Transition cancel(String reason, Instant now) {
        return move(OrderStatus.CANCELLED, reason, now);
    }

    public Transition markRefunded(Instant now) {
        return move(OrderStatus.REFUNDED, "refunded", now);
    }

    public void note(String reason, Instant now) {
        this.statusReason = reason;
        this.updatedAt = now;
    }

    private Transition move(OrderStatus target, String reason, Instant now) {
        if (!status.canMoveTo(target)) {
            throw new IllegalStateException("Order " + id + " cannot move from " + status + " to " + target);
        }
        OrderStatus from = status;
        status = target;
        statusReason = reason;
        version++;
        updatedAt = now;
        return new Transition(from, target);
    }

    public Money amount() {
        return Money.of(amountMinor, currency);
    }

    @Override
    public UUID getId() { return id; }

    @Override
    public boolean isNew() { return isNew; }

    public String getCustomerId() { return customerId; }
    public String getCustomerEmail() { return customerEmail; }
    public String getMerchantId() { return merchantId; }
    public String getCurrency() { return currency; }
    public long getAmountMinor() { return amountMinor; }
    public OrderStatus getStatus() { return status; }
    public String getStatusReason() { return statusReason; }
    public long getVersion() { return version; }
    public List<Item> getItems() { return List.copyOf(items); }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
