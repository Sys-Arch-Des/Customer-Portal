package vn.rmit.roomscanner.cp.payment.psp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

import vn.rmit.roomscanner.cp.payment.domain.FailureCause;

class PayPalAmountTests {

    @Test
    void minorUnitsBecomePayPalDecimalsAndBack() {
        assertThat(PayPalAdapter.decimal(4500, "USD")).isEqualTo("45.00");
        assertThat(PayPalAdapter.decimal(100, "USD")).isEqualTo("1.00");
        assertThat(PayPalAdapter.decimal(12001, "USD")).isEqualTo("120.01");
        assertThat(PayPalAdapter.minor("45.00", "USD")).isEqualTo(4500);
        assertThat(PayPalAdapter.minor("45", "USD")).isEqualTo(4500);
    }

    @Test
    void aFractionOfACentIsNotAnAmount() {
        assertThatThrownBy(() -> PayPalAdapter.minor("45.001", "USD")).isInstanceOf(ArithmeticException.class);
    }

    @Test
    void payPalIssueCodesKeepTheirName() {
        assertThat(FailureCause.paypal("INSTRUMENT_DECLINED").code()).isEqualTo("INSTRUMENT_DECLINED");
        assertThat(FailureCause.paypal("SOMETHING_NEW").message()).contains("SOMETHING_NEW");
        assertThat(FailureCause.paypal(null)).isEqualTo(FailureCause.CAPTURE_FAILED);
    }
}
