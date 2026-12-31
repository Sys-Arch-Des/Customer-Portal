package vn.rmit.roomscanner.cp.payment.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import vn.rmit.roomscanner.cp.payment.config.PaymentProperties;
import vn.rmit.roomscanner.cp.payment.domain.Capability;
import vn.rmit.roomscanner.cp.payment.domain.PaymentPurpose;
import vn.rmit.roomscanner.cp.payment.dto.Payments.ProviderList;
import vn.rmit.roomscanner.cp.payment.psp.AdapterRegistry;
import vn.rmit.roomscanner.cp.payment.psp.PspAdapter;

/** HTTP-28 for MEMBERSHIP is priced from the server-side Premium fee (contract HTTP-28, D23). */
class PaymentQueriesTests {

    private static final UUID CUSTOMER = UUID.randomUUID();

    @Test
    void membershipIsHiddenWhenThePremiumFeeIsBelowTheMinimum() {
        ProviderList list = queries(10_001).providers(CUSTOMER, "MEMBERSHIP", null, "USD", "VN");

        assertThat(list.items()).isEmpty();
        assertThat(list.unavailableReason()).isEqualTo("AMOUNT_BELOW_MINIMUM");
    }

    @Test
    void membershipIsOfferedWhenThePremiumFeeMeetsTheMinimum() {
        ProviderList list = queries(10_000).providers(CUSTOMER, "MEMBERSHIP", null, "USD", "VN");

        assertThat(list.items()).extracting(AdapterRegistry.Option::provider).containsExactly("PAYPAL");
        assertThat(list.unavailableReason()).isNull();
    }

    @Test
    void anotherCurrencyOrCountryGivesItsOwnReason() {
        assertThat(queries(100).providers(CUSTOMER, "MEMBERSHIP", null, "VND", "VN").unavailableReason())
                .isEqualTo("CURRENCY_NOT_SUPPORTED");
        assertThat(queries(100).providers(CUSTOMER, "MEMBERSHIP", null, "USD", "SG").unavailableReason())
                .isEqualTo("COUNTRY_NOT_SUPPORTED");
        assertThat(queries(100).providers(CUSTOMER, "MEMBERSHIP", null, "VND", "SG").unavailableReason())
                .as("country comes before currency (HTTP-28)").isEqualTo("COUNTRY_NOT_SUPPORTED");
    }

    private static PaymentQueries queries(long usdMinimum) {
        PaymentProperties.Provider paypal = new PaymentProperties.Provider(true,
                Set.of(PaymentPurpose.BOOKING, PaymentPurpose.MEMBERSHIP), Set.of("USD"), Set.of("VN", "TH"),
                List.of(Capability.PAY_NOW), Map.of("USD", usdMinimum));
        PaymentProperties properties = new PaymentProperties(URI.create("http://localhost"),
                URI.create("http://localhost"), Duration.ofSeconds(30), Duration.ofSeconds(2), Duration.ofSeconds(30),
                Map.of("paypal", paypal),
                new PaymentProperties.PayPal(URI.create("http://localhost"), "id", "secret", "", "RoomScanner",
                        Duration.ofSeconds(1), Duration.ofSeconds(1)),
                new PaymentProperties.Booking(URI.create("http://localhost"), false, Duration.ofSeconds(1)),
                new PaymentProperties.Price(10_000, "USD"),
                new PaymentProperties.Fx("USD", Map.of(), false, Duration.ofMinutes(1),
                        new PaymentProperties.Vietcombank(false, URI.create("http://localhost"), Duration.ofMinutes(5),
                                Duration.ofMinutes(30), Duration.ofSeconds(1))), new PaymentProperties.Escrow(false, 150));
        return new PaymentQueries(new AdapterRegistry(List.of(new ConfiguredPayPal()), properties), null, null,
                Clock.systemUTC(), properties, null);
    }

    /** Only {@code provider()} and {@code configured()} matter for HTTP-28. */
    private static final class ConfiguredPayPal implements PspAdapter {
        @Override
        public String provider() {
            return "PAYPAL";
        }

        @Override
        public boolean configured() {
            return true;
        }

        @Override
        public CheckoutSession createCheckout(CheckoutCommand command) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CaptureResult capture(String orderReference, String requestId, Instant sendBefore) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CaptureResult queryOrder(String orderReference) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CaptureResult queryCapture(String captureReference) {
            throw new UnsupportedOperationException();
        }

        @Override
        public RefundResult refund(String captureReference, String requestId, long amountMinor, String currency) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String payerOf(String orderReference) {
            throw new UnsupportedOperationException();
        }

        @Override
        public PayoutResult payout(SourceCredentials source, String requestId, String receiverPayerId,
                                   long amountMinor, String currency, String note) {
            throw new UnsupportedOperationException();
        }

        @Override
        public PayoutResult queryPayout(SourceCredentials source, String batchReference) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean verifyWebhook(Map<String, String> headers, String rawBody) {
            throw new UnsupportedOperationException();
        }
    }
}
