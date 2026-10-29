package com.ledgerflow.payment.web;

import com.ledgerflow.payment.application.PaymentService;
import com.ledgerflow.payment.domain.Payment;
import com.ledgerflow.payment.domain.PaymentRepository;
import com.ledgerflow.payment.provider.MockPaymentProvider;
import com.ledgerflow.payment.provider.ProviderTimeoutException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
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

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/payments")
public class PaymentController {

    public record ChargeRequest(@Min(1) @Max(100_000_000) long amountMinor,
                                @NotBlank @Pattern(regexp = "[A-Z]{3}") String currency,
                                String description) {
    }

    public record PaymentView(UUID id, UUID orderId, String customerId, long amountMinor, String currency, String status,
                              String source, String providerChargeId, String failureReason, long refundedMinor,
                              Instant createdAt, Instant updatedAt) {
        static PaymentView of(Payment p) {
            return new PaymentView(p.getId(), p.getOrderId(), p.getCustomerId(), p.getAmountMinor(), p.getCurrency(),
                    p.getStatus().name(), p.getSource().name(), p.getProviderChargeId(), p.getFailureReason(),
                    p.getRefundedMinor(), p.getCreatedAt(), p.getUpdatedAt());
        }
    }

    private final PaymentService service;
    private final PaymentRepository payments;
    private final MockPaymentProvider provider;

    public PaymentController(PaymentService service, PaymentRepository payments, MockPaymentProvider provider) {
        this.service = service;
        this.payments = payments;
        this.provider = provider;
    }

    /**
     * Direct charge (public API, protected by {@link IdempotencyKeyFilter}). The payment reference is derived from
     * the customer + Idempotency-Key, so even a retry that reaches this code again maps to the same payment and the
     * same provider key.
     */
    @PostMapping
    public ResponseEntity<PaymentView> charge(@RequestHeader(IdempotencyKeyFilter.HEADER) String idempotencyKey,
                                              @RequestHeader(value = "X-Customer-Id", defaultValue = "anonymous") String customerId,
                                              @Valid @RequestBody ChargeRequest request) {
        UUID reference = UUID.nameUUIDFromBytes((customerId + ":" + idempotencyKey).getBytes(StandardCharsets.UTF_8));
        Payment payment = service.start(reference, null, customerId, request.amountMinor(), request.currency(), Payment.Source.API);
        if (!payment.isFinal()) {
            MockPaymentProvider.Charge charge = provider.charge(payment.chargeKey(), reference.toString(), customerId,
                    request.amountMinor(), request.currency());
            payment = service.completeApiCharge(reference, charge);
        }
        HttpStatus status = switch (payment.getStatus()) {
            case SUCCEEDED, REFUNDED -> HttpStatus.CREATED;
            case FAILED, CANCELLED -> HttpStatus.PAYMENT_REQUIRED;
            case PROCESSING -> HttpStatus.ACCEPTED;
        };
        return ResponseEntity.status(status).body(PaymentView.of(payment));
    }

    @GetMapping("/{id}")
    public ResponseEntity<PaymentView> get(@PathVariable UUID id) {
        return ResponseEntity.of(payments.findById(id).map(PaymentView::of));
    }

    @GetMapping
    public List<PaymentView> list(@RequestParam(required = false) UUID orderId, @RequestParam(defaultValue = "50") int limit) {
        if (orderId != null) {
            return payments.findByOrderId(orderId).map(PaymentView::of).stream().toList();
        }
        return payments.findAllByOrderByCreatedAtDesc(PageRequest.of(0, Math.min(Math.max(limit, 1), 200)))
                .stream().map(PaymentView::of).toList();
    }

    @ExceptionHandler(ProviderTimeoutException.class)
    ResponseEntity<ProblemDetail> timeout(ProviderTimeoutException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
                "Payment provider timed out. Retry with the same Idempotency-Key; you will not be charged twice.");
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(problem);
    }
}
