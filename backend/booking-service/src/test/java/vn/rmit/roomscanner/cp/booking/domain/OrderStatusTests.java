package vn.rmit.roomscanner.cp.booking.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.EnumSet;

import org.junit.jupiter.api.Test;

class OrderStatusTests {

    @Test
    void followsTheAgreedOrderLifecycle() {
        OrderStatus status = OrderStatus.PAYMENT_PENDING.moveTo(OrderStatus.PAYMENT_VERIFIED)
                .moveTo(OrderStatus.BOOKING_SUBMISSION_PENDING).moveTo(OrderStatus.RECONCILIATION_REQUIRED)
                .moveTo(OrderStatus.BOOKING_REJECTED).moveTo(OrderStatus.COMPENSATION_PENDING)
                .moveTo(OrderStatus.COMPENSATION_FAILED).moveTo(OrderStatus.COMPENSATION_PENDING)
                .moveTo(OrderStatus.COMPENSATED);
        assertThat(status).isEqualTo(OrderStatus.COMPENSATED);
    }

    @Test
    void neverSkipsPaymentVerificationOrCompensatesWithoutARejection() {
        assertThat(OrderStatus.PAYMENT_PENDING.canMoveTo(OrderStatus.BOOKING_SUBMISSION_PENDING)).isFalse();
        assertThat(OrderStatus.RECONCILIATION_REQUIRED.canMoveTo(OrderStatus.COMPENSATION_PENDING))
                .as("an UNKNOWN PP-04 outcome is never compensated").isFalse();
        assertThat(OrderStatus.BOOKING_ACCEPTED.canMoveTo(OrderStatus.BOOKING_REJECTED)).isFalse();
        assertThatThrownBy(() -> OrderStatus.PAYMENT_PENDING.moveTo(OrderStatus.BOOKING_ACCEPTED))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void terminalStatusesHaveNoNextStatus() {
        for (OrderStatus terminal : EnumSet.of(OrderStatus.BOOKING_ACCEPTED, OrderStatus.COMPENSATED)) {
            for (OrderStatus next : OrderStatus.values()) {
                assertThat(terminal.canMoveTo(next)).isFalse();
            }
        }
    }
}
