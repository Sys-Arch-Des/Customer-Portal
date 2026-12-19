package vn.rmit.roomscanner.cp.booking.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class RequestHashTests {

    @Test
    void hashesTheOperationAndOrderedFields() {
        String hash = RequestHash.of("CREATE_BOOKING", "quoteId", "q-1", "paymentProvider", "PAYPAL");
        assertThat(hash).hasSize(64).matches("[0-9a-f]{64}")
                .isEqualTo(RequestHash.of("CREATE_BOOKING", "quoteId", "q-1", "paymentProvider", "PAYPAL"));
        assertThat(hash).isNotEqualTo(RequestHash.of("CANCEL_BOOKING", "quoteId", "q-1", "paymentProvider", "PAYPAL"))
                .isNotEqualTo(RequestHash.of("CREATE_BOOKING", "quoteId", "q-2", "paymentProvider", "PAYPAL"));
    }
}
