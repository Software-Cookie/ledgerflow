package com.ledgerflow.order.web;

import com.ledgerflow.money.Money;
import com.ledgerflow.order.application.OrderService;
import com.ledgerflow.order.application.OrderService.RefundRequest;
import com.ledgerflow.order.domain.Order;
import com.ledgerflow.order.domain.OrderRepository;
import com.ledgerflow.order.domain.OrderStatus;
import com.ledgerflow.order.saga.SagaInstance;
import com.ledgerflow.order.saga.SagaInstanceRepository;
import com.ledgerflow.order.saga.SagaState;
import com.ledgerflow.order.saga.SagaStepLog;
import com.ledgerflow.order.saga.SagaStepLogRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Orders API. Identity comes from headers set by the API gateway after JWT validation
 * ({@code X-Customer-Id}, {@code X-Customer-Email}, {@code X-User-Roles}); the gateway strips any client-supplied copies.
 */
@RestController
@RequestMapping("/orders")
public class OrderController {

    public record ItemRequest(@NotBlank @Size(max = 64) String sku, @Min(1) @Max(100) int quantity,
                              @Min(0) @Max(100_000_000) long unitPriceMinor) {
    }

    public record CreateOrderRequest(@NotBlank @Size(max = 64) String merchantId,
                                     @NotBlank @Pattern(regexp = "[A-Z]{3}") String currency,
                                     @NotEmpty @Size(max = 50) List<@Valid ItemRequest> items) {
    }

    public record TimelineEntry(String step, String action, String detail, Instant at) {
    }

    public record SagaView(UUID id, String type, String state, String step, int attempts, Instant deadlineAt,
                           String failureReason, Instant createdAt, Instant completedAt, List<TimelineEntry> timeline) {
    }

    public record OrderView(UUID id, String customerId, String merchantId, String status, String statusReason,
                            long amountMinor, String currency, String amount, List<Order.Item> items, long version,
                            Instant createdAt, Instant updatedAt, List<SagaView> sagas) {
    }

    private final OrderService service;
    private final OrderRepository orders;
    private final SagaInstanceRepository sagas;
    private final SagaStepLogRepository timeline;

    public OrderController(OrderService service, OrderRepository orders, SagaInstanceRepository sagas, SagaStepLogRepository timeline) {
        this.service = service;
        this.orders = orders;
        this.sagas = sagas;
        this.timeline = timeline;
    }

    @PostMapping
    public ResponseEntity<OrderView> create(@RequestHeader(value = "X-Customer-Id", required = false) String customerId,
                                            @RequestHeader(value = "X-Customer-Email", required = false) String email,
                                            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
                                            @Valid @RequestBody CreateOrderRequest request) {
        if (customerId == null || customerId.isBlank()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        OrderService.Placed placed = service.place(new OrderService.PlaceOrder(customerId, email, request.merchantId(),
                request.currency(), request.items().stream().map(i -> new Order.Item(i.sku(), i.quantity(), i.unitPriceMinor())).toList(),
                idempotencyKey));
        OrderView view = view(placed.order(), true);
        if (!placed.created()) {
            return ResponseEntity.ok(view);
        }
        // 202: the saga has started; the client polls GET /orders/{id} (or watches the query service)
        return ResponseEntity.accepted().location(URI.create("/orders/" + placed.order().getId())).body(view);
    }

    @GetMapping("/{id}")
    public ResponseEntity<OrderView> get(@PathVariable UUID id,
                                         @RequestHeader(value = "X-Customer-Id", required = false) String customerId,
                                         @RequestHeader(value = "X-User-Roles", required = false) String roles) {
        Optional<Order> order = orders.findById(id);
        if (order.isEmpty() || !canSee(order.get(), customerId, roles)) {
            return ResponseEntity.notFound().build(); // 404, not 403: do not reveal that someone else's order exists
        }
        return ResponseEntity.ok(view(order.get(), true));
    }

    @GetMapping
    public List<OrderView> list(@RequestHeader(value = "X-Customer-Id", required = false) String customerId,
                                @RequestHeader(value = "X-User-Roles", required = false) String roles,
                                @RequestParam(defaultValue = "25") int limit) {
        PageRequest page = PageRequest.of(0, Math.min(Math.max(limit, 1), 200));
        List<Order> found = isAdmin(roles) ? orders.findAllByOrderByCreatedAtDesc(page)
                : orders.findByCustomerIdOrderByCreatedAtDesc(customerId == null ? "" : customerId, page);
        return found.stream().map(o -> view(o, false)).toList();
    }

    @PostMapping("/{id}/refund")
    public ResponseEntity<?> refund(@PathVariable UUID id,
                                    @RequestHeader(value = "X-Customer-Id", required = false) String customerId,
                                    @RequestHeader(value = "X-User-Roles", required = false) String roles) {
        Optional<Order> order = orders.findById(id);
        if (order.isEmpty() || !canSee(order.get(), customerId, roles)) {
            return ResponseEntity.notFound().build();
        }
        RefundRequest result = service.requestRefund(id);
        return switch (result) {
            case RefundRequest.Started s -> ResponseEntity.accepted().body(sagaView(s.saga(), false));
            case RefundRequest.AlreadyRequested a -> ResponseEntity.ok(sagaView(a.saga(), false));
            case RefundRequest.NotRefundable n -> ResponseEntity.status(HttpStatus.CONFLICT).body(ProblemDetail.forStatusAndDetail(
                    HttpStatus.CONFLICT, "Only CONFIRMED orders can be refunded; this order is " + n.status()));
            case RefundRequest.NotFound f -> ResponseEntity.notFound().build();
        };
    }

    @GetMapping("/stats")
    public Map<String, Object> stats() {
        Map<String, Long> byStatus = new LinkedHashMap<>();
        for (OrderStatus s : OrderStatus.values()) {
            byStatus.put(s.name(), 0L);
        }
        orders.countByStatus().forEach(r -> byStatus.put(((OrderStatus) r[0]).name(), (Long) r[1]));
        Map<String, Long> bySaga = new LinkedHashMap<>();
        for (SagaState s : SagaState.values()) {
            bySaga.put(s.name(), 0L);
        }
        sagas.countByState().forEach(r -> bySaga.put(((SagaState) r[0]).name(), (Long) r[1]));
        return Map.of("orders", byStatus, "sagas", bySaga);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ProblemDetail> badRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage()));
    }

    private OrderView view(Order o, boolean withSagas) {
        List<SagaView> sagaViews = withSagas
                ? sagas.findByAggregateIdOrderByCreatedAt(o.getId().toString()).stream().map(s -> sagaView(s, true)).toList()
                : List.of();
        return new OrderView(o.getId(), o.getCustomerId(), o.getMerchantId(), o.getStatus().name(), o.getStatusReason(),
                o.getAmountMinor(), o.getCurrency(), Money.of(o.getAmountMinor(), o.getCurrency()).format(), o.getItems(),
                o.getVersion(), o.getCreatedAt(), o.getUpdatedAt(), sagaViews);
    }

    private SagaView sagaView(SagaInstance s, boolean withTimeline) {
        List<TimelineEntry> entries = withTimeline
                ? timeline.findBySagaIdOrderById(s.getId()).stream()
                .map((SagaStepLog l) -> new TimelineEntry(l.getStepName(), l.getAction(), l.getDetail(), l.getCreatedAt())).toList()
                : List.of();
        return new SagaView(s.getId(), s.getType(), s.getState().name(), s.getStepName(), s.getAttempts(), s.getDeadlineAt(),
                s.getFailureReason(), s.getCreatedAt(), s.getCompletedAt(), entries);
    }

    private static boolean canSee(Order order, String customerId, String roles) {
        return isAdmin(roles) || order.getCustomerId().equals(customerId);
    }

    private static boolean isAdmin(String roles) {
        return roles != null && List.of(roles.split(",")).contains("ADMIN");
    }
}
