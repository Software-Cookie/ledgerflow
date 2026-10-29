package com.ledgerflow.payment.domain;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PaymentTest {

    @Test
    void stateMachine() {
        UUID order = UUID.randomUUID();
        Payment p = Payment.processing(order, UUID.randomUUID(), "alice", 1_000, "USD", Payment.Source.ORDER);
        assertThat(p.isFinal()).isFalse();
        assertThat(p.chargeKey()).isEqualTo("order:" + order + ":charge");
        assertThat(p.refundKey()).isEqualTo("order:" + order + ":refund");
        assertThatThrownBy(p::markRefunded).isInstanceOf(IllegalStateException.class);
        assertThat(p.succeed("ch_1")).isTrue();
        assertThat(p.succeed("ch_2")).isFalse(); // final states never change back
        assertThat(p.fail("late")).isFalse();
        assertThat(p.getProviderChargeId()).isEqualTo("ch_1");
        p.markRefunded();
        assertThat(p.getStatus()).isEqualTo(Payment.Status.REFUNDED);
        assertThat(p.getRefundedMinor()).isEqualTo(1_000);
    }

    @Test
    void failureAndTombstone() {
        Payment p = Payment.processing(UUID.randomUUID(), null, "bob", 5, "EUR", Payment.Source.API);
        assertThat(p.fail("card_declined")).isTrue();
        assertThat(p.getFailureReason()).isEqualTo("card_declined");
        Payment t = Payment.cancelledTombstone(UUID.randomUUID(), null, "saga timeout");
        assertThat(t.getStatus()).isEqualTo(Payment.Status.CANCELLED);
        assertThat(t.isFinal()).isTrue();
        assertThatThrownBy(() -> Payment.processing(UUID.randomUUID(), null, "x", 0, "USD", Payment.Source.API))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
