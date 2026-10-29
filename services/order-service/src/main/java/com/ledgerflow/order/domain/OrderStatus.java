package com.ledgerflow.order.domain;

import java.util.EnumSet;
import java.util.Set;

/**
 * Order status machine:
 * <pre>
 * PENDING -> STOCK_RESERVED -> PAID -> CONFIRMED -> REFUNDED
 *    \______________\___________\--> CANCELLED
 * </pre>
 */
public enum OrderStatus {
    PENDING, STOCK_RESERVED, PAID, CONFIRMED, CANCELLED, REFUNDED;

    public Set<OrderStatus> next() {
        return switch (this) {
            case PENDING -> EnumSet.of(STOCK_RESERVED, CANCELLED);
            case STOCK_RESERVED -> EnumSet.of(PAID, CANCELLED);
            case PAID -> EnumSet.of(CONFIRMED, CANCELLED);
            case CONFIRMED -> EnumSet.of(REFUNDED);
            case CANCELLED, REFUNDED -> EnumSet.noneOf(OrderStatus.class);
        };
    }

    public boolean canMoveTo(OrderStatus target) {
        return next().contains(target);
    }

    public boolean isFinal() {
        return this == CONFIRMED || this == CANCELLED || this == REFUNDED;
    }
}
