package com.ledgerflow.payment.application;

import com.ledgerflow.payment.domain.Payment;
import com.ledgerflow.payment.domain.PaymentRepository;
import com.ledgerflow.payment.provider.MockPaymentProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.util.List;

/**
 * Webhooks can be lost (our pod was down, the provider gave up). Payments stuck in PROCESSING are therefore
 * polled at the provider and settled from its answer - the "pull" safety net under the "push" webhooks.
 */
@Component
public class PaymentReconciler {

    private static final Logger log = LoggerFactory.getLogger(PaymentReconciler.class);

    private final PaymentRepository payments;
    private final PaymentService service;
    private final MockPaymentProvider provider;
    private final Clock clock;
    private final Duration stuckAfter;

    public PaymentReconciler(PaymentRepository payments, PaymentService service, MockPaymentProvider provider, Clock clock,
                             @Value("${ledgerflow.payment.reconcile-processing-after:PT10S}") Duration stuckAfter) {
        this.payments = payments;
        this.service = service;
        this.provider = provider;
        this.clock = clock;
        this.stuckAfter = stuckAfter;
    }

    @Scheduled(fixedDelayString = "${ledgerflow.payment.reconcile-interval:PT5S}")
    public int reconcile() {
        int settled = 0;
        List<Payment> stuck = payments.findByStatusAndUpdatedAtBefore(Payment.Status.PROCESSING, clock.instant().minus(stuckAfter));
        for (Payment p : stuck) {
            try {
                var charge = provider.retrieve(p.chargeKey());
                if (charge.isPresent() && charge.get().isFinal() && service.settle(p.getOrderId(), charge.get(), "reconciler")) {
                    settled++;
                    log.info("Reconciler settled payment {} for order {} as {}", p.getId(), p.getOrderId(), charge.get().status());
                }
            } catch (RuntimeException e) {
                log.warn("Could not reconcile payment {}: {}", p.getId(), e.getMessage());
            }
        }
        return settled;
    }
}
