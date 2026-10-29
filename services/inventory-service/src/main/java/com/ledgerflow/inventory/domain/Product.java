package com.ledgerflow.inventory.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;

/**
 * A stock-keeping unit. {@link #version} enables optimistic locking: Hibernate issues
 * {@code UPDATE product SET ..., version = v+1 WHERE sku = ? AND version = v}. If another transaction changed
 * the row first, zero rows match and the commit fails with an optimistic lock exception instead of silently
 * overwriting (the "lost update" that causes overselling).
 */
@Entity
@Table(name = "product")
public class Product {

    @Id
    private String sku;
    private String name;
    private String description;
    @Column(name = "merchant_id")
    private String merchantId;
    @Column(name = "price_minor")
    private long priceMinor;
    private String currency;
    private int available;
    private int allocated;
    @Version
    private long version;
    @Column(name = "updated_at")
    private Instant updatedAt;

    protected Product() {
    }

    public Product(String sku, String name, String merchantId, long priceMinor, String currency, int available) {
        this.sku = sku;
        this.name = name;
        this.description = "";
        this.merchantId = merchantId;
        this.priceMinor = priceMinor;
        this.currency = currency;
        this.available = available;
        this.updatedAt = Instant.now();
    }

    public boolean canAllocate(int quantity) {
        return quantity > 0 && available >= quantity;
    }

    /** Moves units from available to allocated. Caller must check {@link #canAllocate} first. */
    public void allocate(int quantity) {
        if (!canAllocate(quantity)) {
            throw new IllegalStateException("Cannot allocate " + quantity + " of " + sku + " (available " + available + ")");
        }
        available -= quantity;
        allocated += quantity;
        updatedAt = Instant.now();
    }

    /** Returns allocated units to stock (release / refund restock). */
    public void deallocate(int quantity) {
        if (quantity <= 0 || quantity > allocated) {
            throw new IllegalStateException("Cannot release " + quantity + " of " + sku + " (allocated " + allocated + ")");
        }
        allocated -= quantity;
        available += quantity;
        updatedAt = Instant.now();
    }

    public void restock(int quantity) {
        if (quantity <= 0) {
            throw new IllegalArgumentException("restock quantity must be positive");
        }
        available = Math.addExact(available, quantity);
        updatedAt = Instant.now();
    }

    public String getSku() { return sku; }
    public String getName() { return name; }
    public String getDescription() { return description; }
    public String getMerchantId() { return merchantId; }
    public long getPriceMinor() { return priceMinor; }
    public String getCurrency() { return currency; }
    public int getAvailable() { return available; }
    public int getAllocated() { return allocated; }
    public long getVersion() { return version; }
    public Instant getUpdatedAt() { return updatedAt; }
}
