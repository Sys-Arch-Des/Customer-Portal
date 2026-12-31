package vn.rmit.roomscanner.cp.payment.fx;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import com.fasterxml.jackson.databind.ObjectMapper;

import vn.rmit.roomscanner.cp.payment.config.PaymentProperties;
import vn.rmit.roomscanner.cp.payment.domain.FailureCause;
import vn.rmit.roomscanner.cp.payment.psp.PayPalAdapter;
import vn.rmit.roomscanner.cp.payment.psp.PspAdapter.PspRejected;
import vn.rmit.roomscanner.cp.payment.psp.PspAdapter.PspUnavailable;

/** D28 arithmetic and the PayPal-then-fixed rate choice, without PayPal. */
class FxRatesTests {

    private static final Instant NOW = Instant.parse("2026-12-29T14:00:00Z");

    @Test
    void aVndTotalBecomesUsdCentsRoundedUp() {
        FxRates rates = rates(new FakePayPal());

        assertThat(rates.charge(1_143_000, "VND").orElseThrow())
                .isEqualTo(new FxRates.Charge(4500, "USD", new BigDecimal("25400"), FxRates.FIXED, null));
        assertThat(rates.charge(1_000_000, "VND").orElseThrow().amountMinor()).isEqualTo(3938);
        assertThat(rates.charge(25_400, "VND").orElseThrow().amountMinor()).isEqualTo(100);
        assertThat(rates.charge(1, "VND").orElseThrow().amountMinor()).as("a dong still costs a cent").isEqualTo(1);
    }

    @Test
    void usdIsChargedAsItIsAndAnUnknownCurrencyIsNotConverted() {
        FxRates rates = rates(new FakePayPal());

        assertThat(rates.charge(4500, "USD").orElseThrow()).isEqualTo(FxRates.Charge.unconverted(4500, "USD"));
        assertThat(rates.charge(4500, "EUR")).isEmpty();
        assertThat(rates.rate("USD")).isEmpty();
    }

    @Test
    void aPayPalRateIsUsedUntilItExpiresThenTheFixedRate() {
        FakePayPal paypal = new FakePayPal();
        paypal.next = new PayPalAdapter.ExchangeRate(new BigDecimal("25123.45670000"), "FX-9",
                NOW.plusSeconds(3600));
        MovableClock clock = new MovableClock();
        FakeBank bank = new FakeBank();
        FxRates rates = new FxRates(properties(), paypal, bank, clock);
        rates.refresh();

        FxRates.Rate rate = rates.rate("VND").orElseThrow();
        assertThat(rate.source()).isEqualTo(FxRates.PAYPAL);
        assertThat(rate.rate()).isEqualTo(new BigDecimal("25123.4567"));
        assertThat(rate.fxQuoteId()).isEqualTo("FX-9");
        // 2,400,000 / 25,123.4567 = 95.5283… → US$95.53
        assertThat(rates.charge(2_400_000, "VND").orElseThrow().amountMinor()).isEqualTo(9553);

        // PayPal goes quiet: the rate it quoted stays valid until its own expiry.
        paypal.failure = new PspUnavailable("PayPal quote exchange rate got no answer", null);
        rates.refresh();
        assertThat(rates.rate("VND").orElseThrow().fxQuoteId()).isEqualTo("FX-9");

        clock.now = NOW.plusSeconds(3600);
        assertThat(rates.rate("VND").orElseThrow().source()).isEqualTo(FxRates.FIXED);
        assertThat(rates.rate("VND").orElseThrow().fxQuoteId()).isNull();
    }

    @Test
    void withoutAnFxContractTheFixedRateIsUsed() {
        FakePayPal paypal = new FakePayPal();
        paypal.failure = new PspRejected(FailureCause.paypal("CONTRACT_NOT_FOUND"));
        FxRates rates = rates(paypal);
        rates.refresh();

        FxRates.Rate rate = rates.rate("VND").orElseThrow();
        assertThat(rate.source()).isEqualTo(FxRates.FIXED);
        assertThat(rate.fxQuoteId()).isNull();
        assertThat(paypal.calls).isEqualTo(1);
    }

    @Test
    void vietcombankComesBetweenPayPalAndTheFixedRateAndLapsesAfterMaxAge() {
        FakePayPal paypal = new FakePayPal();
        paypal.failure = new PspRejected(FailureCause.paypal("CONTRACT_NOT_FOUND"));
        FakeBank bank = new FakeBank();
        bank.next = new BigDecimal("25770.00");
        MovableClock clock = new MovableClock();
        FxRates rates = new FxRates(properties(), paypal, bank, clock);
        rates.refresh();
        rates.refreshVietcombank();

        FxRates.Rate rate = rates.rate("VND").orElseThrow();
        assertThat(rate.source()).isEqualTo(FxRates.VIETCOMBANK);
        assertThat(rate.rate()).isEqualTo(new BigDecimal("25770"));
        assertThat(rate.fxQuoteId()).isNull();
        assertThat(rates.charge(1_143_000, "VND").orElseThrow().amountMinor()).isEqualTo(4436);

        // The bank stops answering: its last rate is kept for max-age (30 min), then the fixed rate applies.
        bank.failure = new VietcombankRates.Unavailable("Vietcombank rates got no answer", null);
        rates.refreshVietcombank();
        clock.now = NOW.plus(Duration.ofMinutes(29));
        assertThat(rates.rate("VND").orElseThrow().source()).isEqualTo(FxRates.VIETCOMBANK);
        clock.now = NOW.plus(Duration.ofMinutes(30));
        assertThat(rates.rate("VND").orElseThrow().source()).isEqualTo(FxRates.FIXED);

        // Once PayPal gives a rate, it comes first.
        paypal.failure = null;
        paypal.next = new PayPalAdapter.ExchangeRate(new BigDecimal("25500"), "FX-1", NOW.plusSeconds(7200));
        rates.refresh();
        assertThat(rates.rate("VND").orElseThrow().source()).isEqualTo(FxRates.PAYPAL);
    }

    @Test
    void theVietcombankListGivesTheUsdTransferRateAndRefusesADoctype() throws Exception {
        byte[] xml = FxRatesTests.class.getResourceAsStream("/vietcombank-2026-12-29.xml").readAllBytes();
        assertThat(VietcombankRates.parse(xml, "USD")).contains(new BigDecimal("25770.00"));
        assertThat(VietcombankRates.parse(xml, "XYZ")).isEmpty();
        assertThatThrownBy(() -> VietcombankRates.parse("<?xml version=\"1.0\"?>"
                + "<!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]>"
                + "<ExrateList><Exrate CurrencyCode=\"USD\" Transfer=\"&e;\"/></ExrateList>", "USD"))
                .isInstanceOf(VietcombankRates.Unavailable.class);
        assertThatThrownBy(() -> VietcombankRates.parse(
                "<ExrateList><Exrate CurrencyCode=\"USD\" Transfer=\"-\"/></ExrateList>", "USD"))
                .isInstanceOf(VietcombankRates.Unavailable.class);
    }

    @Test
    void ratesAreWrittenWithoutScientificNotation() {
        assertThat(FxRates.normal(new BigDecimal("25400.00000000")).toString()).isEqualTo("25400");
        assertThat(FxRates.normal(new BigDecimal("0.76508641343")).toString()).isEqualTo("0.76508641343");
    }

    private static FxRates rates(PayPalAdapter paypal) {
        return new FxRates(properties(), paypal, new FakeBank(), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static final class MovableClock extends Clock {
        Instant now = NOW;

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private static PaymentProperties properties() {
        return new PaymentProperties(URI.create("http://localhost"), URI.create("http://localhost"),
                Duration.ofSeconds(30), Duration.ofSeconds(2), Duration.ofSeconds(30), Map.of(),
                new PaymentProperties.PayPal(URI.create("http://localhost"), "id", "secret", "", "RoomScanner",
                        Duration.ofSeconds(1), Duration.ofSeconds(1)),
                new PaymentProperties.Booking(URI.create("http://localhost"), false, Duration.ofSeconds(1)),
                new PaymentProperties.Price(10_000, "USD"),
                new PaymentProperties.Fx("USD", Map.of("VND", new BigDecimal("25400")), true,
                        Duration.ofMinutes(1), new PaymentProperties.Vietcombank(true,
                        URI.create("http://localhost/vcb"), Duration.ofMinutes(5), Duration.ofMinutes(30),
                        Duration.ofSeconds(1))), new PaymentProperties.Escrow(false, 150));
    }

    private static final class FakeBank extends VietcombankRates {
        BigDecimal next;
        RuntimeException failure;

        FakeBank() {
            super(RestClient.create(), properties());
        }

        @Override
        public java.util.Optional<BigDecimal> vndPer(String currency) {
            if (failure != null) {
                throw failure;
            }
            return java.util.Optional.ofNullable(next);
        }
    }

    private static final class FakePayPal extends PayPalAdapter {
        PayPalAdapter.ExchangeRate next;
        RuntimeException failure;
        int calls;

        FakePayPal() {
            super(RestClient.create(), new ObjectMapper(), properties(), Clock.fixed(NOW, ZoneOffset.UTC));
        }

        @Override
        public ExchangeRate quoteExchangeRate(String baseCurrency, String quoteCurrency) {
            calls++;
            if (failure != null) {
                throw failure;
            }
            return next;
        }
    }
}
