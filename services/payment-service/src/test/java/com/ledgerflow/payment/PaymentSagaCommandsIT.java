package com.ledgerflow.payment;

import com.ledgerflow.events.EventEnvelope;
import com.ledgerflow.events.messages.PaymentMessages.ChargePayment;
import com.ledgerflow.events.messages.PaymentMessages.PaymentFailed;
import com.ledgerflow.events.messages.PaymentMessages.PaymentRefunded;
import com.ledgerflow.events.messages.PaymentMessages.PaymentSucceeded;
import com.ledgerflow.events.messages.PaymentMessages.RefundPayment;
import com.ledgerflow.payment.application.PaymentReconciler;
import com.ledgerflow.payment.application.PaymentService;
import com.ledgerflow.payment.domain.Payment;
import com.ledgerflow.payment.domain.PaymentRepository;
import com.ledgerflow.payment.provider.ProviderSettings;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** Saga-facing behaviour: every failure scenario of a charge or refund, proven over real Kafka. */
class PaymentSagaCommandsIT extends PaymentTestBase {

    @Autowired PaymentRepository payments;
    @Autowired PaymentService service;
    @Autowired PaymentReconciler reconciler;

    @Test
    void successfulChargeIsAnsweredOnceEvenIfTheCommandIsDuplicated() {
        UUID order = UUID.randomUUID();
        ChargePayment cmd = new ChargePayment(UUID.randomUUID(), order, "alice", 2_500, "USD");
        sendCommand("ChargePayment", order, cmd);
        List<EventEnvelope> got = awaitReplies(order, 1, Duration.ofSeconds(30));
        assertThat(got.get(0).eventType()).isEqualTo("PaymentSucceeded");
        assertThat(got.get(0).payloadAs(PaymentSucceeded.class).amountMinor()).isEqualTo(2_500);

        sendCommand("ChargePayment", order, cmd); // saga timeout re-sent the command (new event id)
        List<EventEnvelope> again = awaitReplies(order, 1, Duration.ofSeconds(30));
        assertThat(again.get(0).eventType()).isEqualTo("PaymentSucceeded"); // same answer again...
        assertThat(providerCharges(order)).isEqualTo(1);                   // ...but never a second charge
    }

    @Test
    void declineAnswersPaymentFailed() {
        provider.update(new ProviderSettings(100, 0, 0, 0, 0, 1_000));
        UUID order = UUID.randomUUID();
        sendCommand("ChargePayment", order, new ChargePayment(UUID.randomUUID(), order, "bob", 900, "USD"));
        EventEnvelope reply = awaitReplies(order, 1, Duration.ofSeconds(30)).get(0);
        assertThat(reply.eventType()).isEqualTo("PaymentFailed");
        assertThat(reply.payloadAs(PaymentFailed.class).reason()).isEqualTo("card_declined");
    }

    @Test
    void providerTimeoutAfterChargingIsRetriedWithoutADoubleCharge() {
        provider.update(new ProviderSettings(0, 100, 0, 0, 0, 1_000));
        UUID order = UUID.randomUUID();
        sendCommand("ChargePayment", order, new ChargePayment(UUID.randomUUID(), order, "carol", 1_234, "USD"));
        await().atMost(Duration.ofSeconds(20)).until(() -> providerCharges(order) == 1); // money moved, answer lost
        assertThat(payments.findByOrderId(order).orElseThrow().getStatus()).isEqualTo(Payment.Status.PROCESSING);

        provider.update(ProviderSettings.reliable()); // provider recovers; retry topic delivers the command again
        EventEnvelope reply = awaitReplies(order, 1, Duration.ofSeconds(30)).get(0);
        assertThat(reply.eventType()).isEqualTo("PaymentSucceeded");
        assertThat(providerCharges(order)).isEqualTo(1);
    }

    @Test
    void refundAfterChargeMovesMoneyBackOnceAndIsIdempotent() {
        UUID order = UUID.randomUUID();
        UUID saga = UUID.randomUUID();
        sendCommand("ChargePayment", order, new ChargePayment(saga, order, "dave", 3_000, "USD"));
        awaitReplies(order, 1, Duration.ofSeconds(30));

        sendCommand("RefundPayment", order, new RefundPayment(saga, order, "ledger rejected"));
        EventEnvelope refunded = awaitReplies(order, 1, Duration.ofSeconds(30)).get(0);
        assertThat(refunded.eventType()).isEqualTo("PaymentRefunded");
        assertThat(refunded.payloadAs(PaymentRefunded.class).amountMinor()).isEqualTo(3_000);

        sendCommand("RefundPayment", order, new RefundPayment(saga, order, "ledger rejected")); // re-sent compensation
        assertThat(awaitReplies(order, 1, Duration.ofSeconds(30)).get(0).payloadAs(PaymentRefunded.class).amountMinor()).isEqualTo(3_000);
        assertThat(providerRefunds(order)).isEqualTo(1);
        assertThat(payments.findByOrderId(order).orElseThrow().getStatus()).isEqualTo(Payment.Status.REFUNDED);
    }

    /** Regression: a refund saga is a different saga than the charge saga; its reply must correlate to it. */
    @Test
    void repliesCorrelateToTheSagaThatSentTheCommand() {
        UUID order = UUID.randomUUID();
        UUID chargeSaga = UUID.randomUUID();
        UUID refundSaga = UUID.randomUUID();
        sendCommand("ChargePayment", order, new ChargePayment(chargeSaga, order, "kim", 1_500, "USD"), chargeSaga);
        EventEnvelope charged = awaitReplies(order, 1, Duration.ofSeconds(30)).get(0);
        assertThat(charged.correlationId()).isEqualTo(chargeSaga.toString());

        sendCommand("RefundPayment", order, new RefundPayment(refundSaga, order, "customer refund"), refundSaga);
        EventEnvelope refunded = awaitReplies(order, 1, Duration.ofSeconds(30)).get(0);
        assertThat(refunded.correlationId()).isEqualTo(refundSaga.toString());
        assertThat(refunded.payloadAs(PaymentRefunded.class).sagaId()).isEqualTo(refundSaga);
    }

    @Test
    void refundBeforeChargeLeavesATombstoneAndTheLateChargeIsRefused() {
        UUID order = UUID.randomUUID();
        UUID saga = UUID.randomUUID();
        sendCommand("RefundPayment", order, new RefundPayment(saga, order, "saga timeout"));
        EventEnvelope refunded = awaitReplies(order, 1, Duration.ofSeconds(30)).get(0);
        assertThat(refunded.payloadAs(PaymentRefunded.class).amountMinor()).isZero();

        sendCommand("ChargePayment", order, new ChargePayment(saga, order, "erin", 500, "USD")); // arrives late
        EventEnvelope late = awaitReplies(order, 1, Duration.ofSeconds(30)).get(0);
        assertThat(late.eventType()).isEqualTo("PaymentFailed");
        assertThat(late.payloadAs(PaymentFailed.class).reason()).isEqualTo("PAYMENT_CANCELLED");
        assertThat(providerCharges(order)).isZero();
    }

    @Test
    void refundOfFailedPaymentAnswersZero() {
        provider.update(new ProviderSettings(100, 0, 0, 0, 0, 1_000));
        UUID order = UUID.randomUUID();
        UUID saga = UUID.randomUUID();
        sendCommand("ChargePayment", order, new ChargePayment(saga, order, "frank", 800, "USD"));
        awaitReplies(order, 1, Duration.ofSeconds(30));
        sendCommand("RefundPayment", order, new RefundPayment(saga, order, "compensation"));
        assertThat(awaitReplies(order, 1, Duration.ofSeconds(30)).get(0).payloadAs(PaymentRefunded.class).amountMinor()).isZero();
        assertThat(providerRefunds(order)).isZero();
    }

    @Test
    void asyncChargeIsCompletedByWebhookAndDuplicateWebhooksAreIgnored() {
        provider.update(new ProviderSettings(0, 0, 100, 2, 0, 800)); // pending, then 3 copies of the webhook
        UUID order = UUID.randomUUID();
        sendCommand("ChargePayment", order, new ChargePayment(UUID.randomUUID(), order, "gina", 1_100, "USD"));

        List<EventEnvelope> got = awaitReplies(order, 1, Duration.ofSeconds(30));
        assertThat(got.get(0).eventType()).isEqualTo("PaymentSucceeded");
        await().atMost(Duration.ofSeconds(15)).until(() ->
                jdbc.queryForObject("SELECT webhooks_sent FROM provider_charge WHERE order_ref = ?", Integer.class, order.toString()) == 3);
        assertThat(awaitReplies(order, 1, Duration.ofSeconds(3))).as("duplicates produce no extra reply").isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM webhook_event WHERE payload LIKE ?", Integer.class, "%" + order + "%")).isEqualTo(1);
    }

    @Test
    void refundWhileStillProcessingWaitsForSettlement() {
        provider.update(new ProviderSettings(0, 0, 100, 0, 0, 1_500));
        UUID order = UUID.randomUUID();
        UUID saga = UUID.randomUUID();
        sendCommand("ChargePayment", order, new ChargePayment(saga, order, "hank", 600, "USD"));
        await().atMost(Duration.ofSeconds(10)).until(() -> providerCharges(order) == 1);
        sendCommand("RefundPayment", order, new RefundPayment(saga, order, "customer changed mind"));

        List<EventEnvelope> got = awaitReplies(order, 2, Duration.ofSeconds(40));
        assertThat(got).extracting(EventEnvelope::eventType).containsExactly("PaymentSucceeded", "PaymentRefunded");
        assertThat(providerRefunds(order)).isEqualTo(1);
    }

    @Test
    void reconcilerSettlesPaymentsWhoseWebhookWasLost() {
        provider.update(new ProviderSettings(0, 0, 100, 0, 0, 300));
        UUID order = UUID.randomUUID();
        Payment p = service.start(order, UUID.randomUUID(), "ivan", 999, "USD", Payment.Source.ORDER);
        var charge = provider.charge(p.chargeKey(), order.toString(), "ivan", 999, "USD");
        assertThat(charge.status()).isEqualTo("PENDING");
        // the provider gave up on webhooks (or our pod was down every time)
        jdbc.update("UPDATE provider_charge SET webhooks_sent = webhooks_to_send WHERE order_ref = ?", order.toString());

        await().pollDelay(Duration.ofMillis(400)).atMost(Duration.ofSeconds(10)).until(() -> reconciler.reconcile() >= 0
                && payments.findByOrderId(order).orElseThrow().getStatus() == Payment.Status.SUCCEEDED);
        assertThat(awaitReplies(order, 1, Duration.ofSeconds(20)).get(0).eventType()).isEqualTo("PaymentSucceeded");
    }

    @Test
    void reconciliationSnapshotReportsProviderTruth() throws Exception {
        UUID order = UUID.randomUUID();
        sendCommand("ChargePayment", order, new ChargePayment(UUID.randomUUID(), order, "judy", 4_000, "USD"));
        awaitReplies(order, 1, Duration.ofSeconds(30));
        HttpResponse<String> snapshot = HTTP.send(HttpRequest.newBuilder(URI.create(base() + "/internal/reconciliation/payments")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(snapshot.statusCode()).isEqualTo(200);
        assertThat(snapshot.body()).contains(order.toString()).contains("\"providerCharges\":1").contains("\"providerNetMinor\":4000");
    }
}
