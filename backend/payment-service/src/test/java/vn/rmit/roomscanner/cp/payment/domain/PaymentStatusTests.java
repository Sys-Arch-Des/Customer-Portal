package vn.rmit.roomscanner.cp.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.EnumSet;

import org.junit.jupiter.api.Test;

class PaymentStatusTests {

    @Test
    void onlyAVerifiedCaptureLeadsToSuccess() {
        assertThat(EnumSet.allOf(PaymentStatus.class).stream().filter(s -> s.canMoveTo(PaymentStatus.SUCCEEDED)))
                .containsExactlyInAnyOrder(PaymentStatus.PAYER_ACTION_REQUIRED, PaymentStatus.PAYMENT_PENDING,
                        PaymentStatus.UNKNOWN_REQUIRES_RECONCILIATION);
        assertThat(PaymentStatus.CREATED.canMoveTo(PaymentStatus.SUCCEEDED))
                .as("no capture without a PayPal order").isFalse();
    }

    @Test
    void finalStatesNeverMoveOnPayNow() {
        for (PaymentStatus closed : EnumSet.of(PaymentStatus.SUCCEEDED, PaymentStatus.FAILED, PaymentStatus.EXPIRED)) {
            assertThat(EnumSet.allOf(PaymentStatus.class).stream().filter(closed::canMoveTo)).isEmpty();
            assertThat(closed.open()).isFalse();
        }
    }

    @Test
    void anUnknownOutcomeIsNeverExpiredByTheClock() {
        assertThat(PaymentStatus.UNKNOWN_REQUIRES_RECONCILIATION.canMoveTo(PaymentStatus.EXPIRED)).isFalse();
        assertThat(PaymentStatus.PAYMENT_PENDING.canMoveTo(PaymentStatus.EXPIRED)).isFalse();
        assertThat(PaymentStatus.UNKNOWN_REQUIRES_RECONCILIATION.open()).isTrue();
    }
}
