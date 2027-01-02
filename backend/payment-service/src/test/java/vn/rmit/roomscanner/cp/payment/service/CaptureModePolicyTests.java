package vn.rmit.roomscanner.cp.payment.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import vn.rmit.roomscanner.cp.payment.config.PaymentProperties;
import vn.rmit.roomscanner.cp.payment.domain.Capability;
import vn.rmit.roomscanner.cp.payment.domain.CaptureMode;
import vn.rmit.roomscanner.cp.payment.domain.PaymentPurpose;
import vn.rmit.roomscanner.cp.payment.psp.AdapterRegistry;
import vn.rmit.roomscanner.cp.payment.psp.PspAdapter;
import vn.rmit.roomscanner.cp.payment.repository.PaymentRepository;
import vn.rmit.roomscanner.cp.payment.repository.ProviderAccountRepository;

/** M2-41: escrow is chosen only when every condition of ESCROW.md rules 1 and 6 holds; each one off is pay-now. */
class CaptureModePolicyTests {

    private static final Instant NOW = Instant.parse("2026-12-24T10:00:00Z");
    private static final List<Capability> ESCROW_CAPABILITIES = List.of(Capability.PAY_NOW, Capability.REFUND,
            Capability.RETURN_PAYOUT, Capability.AUTHORIZE, Capability.CAPTURE);
    private static final CaptureModePolicy.Stay STAY = new CaptureModePolicy.Stay("platform-14", "p-1",
            LocalDate.parse("2027-01-18"));

    @Test
    void escrowNeedsEveryCondition() {
        assertThat(policy(true, ESCROW_CAPABILITIES, true, null).forNewAttempt(PaymentPurpose.BOOKING,
                UUID.randomUUID(), "PAYPAL", STAY)).isEqualTo(CaptureMode.ESCROW);
    }

    @Test
    void sharedProvidersArePayNowEvenWithAnActivePayee() {
        for (String platform : List.of("platform-sq1-pp", "platform-sq5-pp")) {
            var stay = new CaptureModePolicy.Stay(platform, "p-1", STAY.checkIn());
            assertThat(policy(true, ESCROW_CAPABILITIES, true, null)
                    .forNewAttempt(PaymentPurpose.BOOKING, UUID.randomUUID(), "PAYPAL", stay))
                    .isEqualTo(CaptureMode.PAY_NOW);
        }
    }

    @Test
    void eachConditionOffIsPayNow() {
        UUID order = UUID.randomUUID();
        assertThat(policy(false, ESCROW_CAPABILITIES, true, null)
                .forNewAttempt(PaymentPurpose.BOOKING, order, "PAYPAL", STAY)).as("flag off").isEqualTo(CaptureMode.PAY_NOW);
        assertThat(policy(true, List.of(Capability.PAY_NOW, Capability.REFUND, Capability.RETURN_PAYOUT), true, null)
                .forNewAttempt(PaymentPurpose.BOOKING, order, "PAYPAL", STAY)).as("no AUTHORIZE/CAPTURE")
                .isEqualTo(CaptureMode.PAY_NOW);
        assertThat(policy(true, List.of(Capability.PAY_NOW, Capability.AUTHORIZE), true, null)
                .forNewAttempt(PaymentPurpose.BOOKING, order, "PAYPAL", STAY)).as("AUTHORIZE without CAPTURE")
                .isEqualTo(CaptureMode.PAY_NOW);
        assertThat(policy(true, ESCROW_CAPABILITIES, false, null)
                .forNewAttempt(PaymentPurpose.BOOKING, order, "PAYPAL", STAY)).as("no ACTIVE RELEASE_PAYEE")
                .isEqualTo(CaptureMode.PAY_NOW);
        assertThat(policy(true, ESCROW_CAPABILITIES, true, null).forNewAttempt(PaymentPurpose.BOOKING, order,
                "PAYPAL", new CaptureModePolicy.Stay("platform-14", "p-1", LocalDate.parse("2027-05-24"))))
                .as("151 days away").isEqualTo(CaptureMode.PAY_NOW);
        assertThat(policy(true, ESCROW_CAPABILITIES, true, null).forNewAttempt(PaymentPurpose.BOOKING, order,
                "PAYPAL", new CaptureModePolicy.Stay("platform-14", "p-1", LocalDate.parse("2027-05-23"))))
                .as("exactly 150 days away").isEqualTo(CaptureMode.ESCROW);
        for (CaptureModePolicy.Stay missing : List.of(new CaptureModePolicy.Stay(null, "p-1", STAY.checkIn()),
                new CaptureModePolicy.Stay("platform-14", null, STAY.checkIn()),
                new CaptureModePolicy.Stay("platform-14", "p-1", null))) {
            assertThat(policy(true, ESCROW_CAPABILITIES, true, null)
                    .forNewAttempt(PaymentPurpose.BOOKING, order, "PAYPAL", missing)).as("older Booking: " + missing)
                    .isEqualTo(CaptureMode.PAY_NOW);
        }
        assertThat(policy(true, ESCROW_CAPABILITIES, true, null).forNewAttempt(PaymentPurpose.BOOKING, order,
                "PAYPAL", null)).isEqualTo(CaptureMode.PAY_NOW);
        assertThat(policy(true, ESCROW_CAPABILITIES, true, null).forNewAttempt(PaymentPurpose.MEMBERSHIP, order,
                "PAYPAL", STAY)).as("membership is never escrow").isEqualTo(CaptureMode.PAY_NOW);
    }

    @Test
    void aLaterAttemptKeepsTheFirstModeUnlessEscrowWasSwitchedOff() {
        UUID order = UUID.randomUUID();
        assertThat(policy(true, ESCROW_CAPABILITIES, false, CaptureMode.ESCROW)
                .forNewAttempt(PaymentPurpose.BOOKING, order, "PAYPAL", null)).as("HTTP-30 keeps escrow")
                .isEqualTo(CaptureMode.ESCROW);
        assertThat(policy(true, ESCROW_CAPABILITIES, true, CaptureMode.PAY_NOW)
                .forNewAttempt(PaymentPurpose.BOOKING, order, "PAYPAL", STAY)).as("HTTP-30 keeps pay-now")
                .isEqualTo(CaptureMode.PAY_NOW);
        assertThat(policy(false, ESCROW_CAPABILITIES, true, CaptureMode.ESCROW)
                .forNewAttempt(PaymentPurpose.BOOKING, order, "PAYPAL", STAY)).as("escrow switched off")
                .isEqualTo(CaptureMode.PAY_NOW);
    }

    private static CaptureModePolicy policy(boolean enabled, List<Capability> capabilities, boolean payee,
                                            CaptureMode firstMode) {
        PaymentProperties.Provider paypal = new PaymentProperties.Provider(true, Set.of(PaymentPurpose.BOOKING),
                Set.of("USD"), Set.of("VN"), capabilities, Map.of("USD", 100L));
        PaymentProperties properties = new PaymentProperties(URI.create("http://localhost"),
                URI.create("http://localhost"), Duration.ofSeconds(30), Duration.ofSeconds(2), Duration.ofSeconds(30),
                Map.of("paypal", paypal),
                new PaymentProperties.PayPal(URI.create("http://localhost"), "id", "secret", "", "RoomScanner",
                        Duration.ofSeconds(1), Duration.ofSeconds(1)),
                new PaymentProperties.Booking(URI.create("http://localhost"), false, Duration.ofSeconds(1)),
                new PaymentProperties.Price(10_000, "USD"), new PaymentProperties.Fx("USD", Map.of(), false, Duration.ofMinutes(1),
                        new PaymentProperties.Vietcombank(false, URI.create("http://localhost"), Duration.ofMinutes(5),
                                Duration.ofMinutes(30), Duration.ofSeconds(1))), new PaymentProperties.Escrow(enabled, 150));
        ProviderAccountRepository accounts = new ProviderAccountRepository(null) {
            @Override
            public boolean active(Key key) {
                return payee && key.purpose() == Purpose.RELEASE_PAYEE && Set.of("platform-14", "platform-sq1-pp", "platform-sq5-pp").contains(key.platformCode())
                        && key.providerId().equals("p-1") && key.gateway().equals("PAYPAL");
            }
        };
        PaymentRepository payments = new PaymentRepository(null) {
            @Override
            public Optional<CaptureMode> firstMode(PaymentPurpose purpose, UUID purposeRefId) {
                return Optional.ofNullable(firstMode);
            }
        };
        return new CaptureModePolicy(properties, new AdapterRegistry(List.of(new Configured()), properties), accounts,
                payments, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static final class Configured implements PspAdapter {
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
