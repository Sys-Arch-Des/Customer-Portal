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
        for (PaymentStatus closed : EnumSet.of(PaymentStatus.FAILED, PaymentStatus.EXPIRED, PaymentStatus.REFUNDED,
                PaymentStatus.REFUND_FAILED)) {
            assertThat(EnumSet.allOf(PaymentStatus.class).stream().filter(closed::canMoveTo)).isEmpty();
            assertThat(closed.open()).isFalse();
        }
    }

    @Test
    void aSucceededPaymentCanOnlyStartARefund() {
        // M2-30: the winner of a booking PP rejected is refunded once (contract §8.6).
        assertThat(EnumSet.allOf(PaymentStatus.class).stream().filter(PaymentStatus.SUCCEEDED::canMoveTo))
                .containsExactly(PaymentStatus.REFUND_PENDING);
        assertThat(EnumSet.allOf(PaymentStatus.class).stream().filter(PaymentStatus.REFUND_PENDING::canMoveTo))
                .containsExactlyInAnyOrder(PaymentStatus.REFUNDED, PaymentStatus.REFUND_FAILED);
        assertThat(PaymentStatus.SUCCEEDED.open()).isFalse();
    }

    @Test
    void onlyAClosedAttemptAcceptsAVerifiedLateCapture() {
        // Contract §8.4: a real charge on an attempt CP closed is recorded, never ignored (M2-31, PR #135 P1).
        assertThat(EnumSet.allOf(PaymentStatus.class).stream().filter(PaymentStatus::acceptsVerifiedLateCapture))
                .containsExactlyInAnyOrder(PaymentStatus.FAILED, PaymentStatus.EXPIRED);
        assertThat(PaymentStatus.FAILED.canMoveTo(PaymentStatus.SUCCEEDED))
                .as("the general guard still refuses it").isFalse();
        assertThat(PaymentStatus.EXPIRED.canMoveTo(PaymentStatus.SUCCEEDED)).isFalse();
    }

    @Test
    void anUnknownOutcomeIsNeverExpiredByTheClock() {
        assertThat(PaymentStatus.UNKNOWN_REQUIRES_RECONCILIATION.canMoveTo(PaymentStatus.EXPIRED)).isFalse();
        assertThat(PaymentStatus.PAYMENT_PENDING.canMoveTo(PaymentStatus.EXPIRED)).isFalse();
        assertThat(PaymentStatus.UNKNOWN_REQUIRES_RECONCILIATION.open()).isTrue();
    }
}
