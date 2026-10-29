package com.ledgerflow.payment.messaging;

import com.ledgerflow.events.EventEnvelope;
import com.ledgerflow.events.messages.PaymentMessages.ChargePayment;
import com.ledgerflow.events.messages.PaymentMessages.RefundPayment;
import com.ledgerflow.inbox.EventHandler;
import com.ledgerflow.inbox.InboxAutoConfiguration.ConsumerName;
import com.ledgerflow.payment.application.PaymentService;
import com.ledgerflow.payment.application.PaymentStillProcessingException;
import com.ledgerflow.payment.domain.Payment;
import com.ledgerflow.payment.domain.PaymentRepository;
import com.ledgerflow.payment.provider.MockPaymentProvider;
import org.springframework.stereotype.Component;

import java.util.Set;

/**
 * ChargePayment / RefundPayment. Not wrapped in one big transaction ({@link #transactional()} = false) because a
 * provider call must never run while a database transaction (and its connection and row locks) is held open.
 */
@Component
public class PaymentCommandHandler implements EventHandler {

    private final PaymentService service;
    private final PaymentRepository payments;
    private final MockPaymentProvider provider;
    private final String consumer;

    public PaymentCommandHandler(PaymentService service, PaymentRepository payments, MockPaymentProvider provider,
                                 ConsumerName consumerName) {
        this.service = service;
        this.payments = payments;
        this.provider = provider;
        this.consumer = consumerName.value();
    }

    @Override
    public Set<String> eventTypes() {
        return Set.of("ChargePayment", "RefundPayment");
    }

    @Override
    public boolean transactional() {
        return false;
    }

    @Override
    public void handle(EventEnvelope event) {
        if ("ChargePayment".equals(event.eventType())) {
            charge(event, event.payloadAs(ChargePayment.class));
        } else {
            refund(event, event.payloadAs(RefundPayment.class));
        }
    }

    private void charge(EventEnvelope event, ChargePayment cmd) {
        // tx 1
        Payment payment = service.start(cmd.orderId(), cmd.sagaId(), cmd.customerId(), cmd.amountMinor(), cmd.currency(),
                Payment.Source.ORDER);
        // provider call, outside any transaction; a timeout propagates -> retry topic -> same key next time
        MockPaymentProvider.Charge charge = payment.isFinal() ? null
                : provider.charge(payment.chargeKey(), cmd.orderId().toString(), cmd.customerId(), cmd.amountMinor(), cmd.currency());
        // tx 2
        service.completeCharge(cmd.orderId(), charge, consumer, event);
    }

    private void refund(EventEnvelope event, RefundPayment cmd) {
        PaymentService.RefundStep step = service.startRefund(cmd.orderId(), cmd.sagaId(), cmd.reason(), consumer, event);
        if (step == PaymentService.RefundStep.STILL_PROCESSING) {
            // try to settle it now; if the provider still says PENDING, let the retry topics come back later
            Payment p = payments.findByOrderId(cmd.orderId()).orElseThrow();
            provider.retrieve(p.chargeKey()).filter(MockPaymentProvider.Charge::isFinal)
                    .ifPresent(c -> service.settle(cmd.orderId(), c, event.eventId().toString()));
            throw new PaymentStillProcessingException("payment for order " + cmd.orderId() + " still processing");
        }
        if (step == PaymentService.RefundStep.NEEDS_PROVIDER_REFUND) {
            Payment p = payments.findByOrderId(cmd.orderId()).orElseThrow();
            provider.refund(p.refundKey(), p.getProviderChargeId(), p.getAmountMinor());
            service.completeRefund(cmd.orderId(), cmd.sagaId(), consumer, event);
        }
    }
}
