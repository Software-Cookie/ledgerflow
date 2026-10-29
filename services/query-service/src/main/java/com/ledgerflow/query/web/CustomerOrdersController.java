package com.ledgerflow.query.web;

import com.ledgerflow.query.application.OrderProjection;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The query side of CQRS. Reads never touch order-service; they may lag the write side by a few milliseconds
 * (eventual consistency), which the UI makes visible.
 */
@RestController
public class CustomerOrdersController {

    private final OrderProjection projection;

    public CustomerOrdersController(OrderProjection projection) {
        this.projection = projection;
    }

    @GetMapping("/customers/{customerId}/orders")
    public ResponseEntity<List<OrderProjection.OrderView>> orders(@PathVariable String customerId,
                                                                 @RequestParam(defaultValue = "20") int limit,
                                                                 @RequestParam(defaultValue = "0") int offset,
                                                                 @RequestHeader(value = "X-Customer-Id", required = false) String caller,
                                                                 @RequestHeader(value = "X-User-Roles", required = false) String roles) {
        if (!allowed(customerId, caller, roles)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        return ResponseEntity.ok(projection.ordersOf(customerId, Math.min(Math.max(limit, 1), 100), Math.max(offset, 0)));
    }

    @GetMapping("/customers/{customerId}/summary")
    public ResponseEntity<OrderProjection.Summary> summary(@PathVariable String customerId,
                                                           @RequestHeader(value = "X-Customer-Id", required = false) String caller,
                                                           @RequestHeader(value = "X-User-Roles", required = false) String roles) {
        if (!allowed(customerId, caller, roles)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        return ResponseEntity.ok(projection.summary(customerId));
    }

    @GetMapping("/order-views/{orderId}")
    public ResponseEntity<Map<String, Object>> order(@PathVariable UUID orderId,
                                                     @RequestHeader(value = "X-Customer-Id", required = false) String caller,
                                                     @RequestHeader(value = "X-User-Roles", required = false) String roles) {
        return projection.order(orderId)
                .filter(v -> allowed(v.customerId(), caller, roles))
                .map(v -> ResponseEntity.ok(Map.<String, Object>of("order", v, "history", projection.history(orderId))))
                .orElse(ResponseEntity.notFound().build());
    }

    private static boolean allowed(String owner, String caller, String roles) {
        boolean admin = roles != null && List.of(roles.split(",")).contains("ADMIN");
        return admin || owner.equals(caller);
    }
}
