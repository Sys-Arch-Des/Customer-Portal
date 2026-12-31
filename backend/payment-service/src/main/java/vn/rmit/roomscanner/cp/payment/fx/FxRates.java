package vn.rmit.roomscanner.cp.payment.fx;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.util.Currency;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import vn.rmit.roomscanner.cp.payment.config.PaymentProperties;
import vn.rmit.roomscanner.cp.payment.psp.PayPalAdapter;
import vn.rmit.roomscanner.cp.payment.psp.PspAdapter.PspRejected;
import vn.rmit.roomscanner.cp.payment.psp.PspAdapter.PspUnavailable;

/**
 * Converts a quote in another currency into the amount PayPal charges (PP contract D28, §4.5). A room keeps the
 * currency of its city; PayPal charges USD only. The rate is the number of quote-currency units for 1 USD.
 *
 * <p>Rates are read in the background, so a checkout never waits for them. In order:
 * <ol>
 *   <li>PayPal's Currency Exchange API, every {@code cp.payment.fx.refresh}, used until its {@code expiry_time}. The
 *       attempt keeps PayPal's {@code fx_id}.</li>
 *   <li>Vietcombank's USD transfer rate for VND, every {@code cp.payment.fx.vietcombank.refresh} (the bank allows one
 *       read per five minutes), used for {@code max-age} after a successful read.</li>
 *   <li>The fixed rate from {@code cp.payment.fx.fixed-rates}.</li>
 * </ol>
 * Only currencies with a fixed rate are converted. Without PayPal the attempt has no {@code fxQuoteId}.
 */
@Component
public class FxRates {

    public static final String PAYPAL = "PAYPAL";
    public static final String VIETCOMBANK = "VIETCOMBANK";
    public static final String FIXED = "FIXED";
    private static final String VND = "VND";
    private static final Logger log = LoggerFactory.getLogger(FxRates.class);

    /** {@code rate} units of {@code currency} per 1 unit of {@code chargeCurrency}. */
    public record Rate(String currency, String chargeCurrency, BigDecimal rate, String source, String fxQuoteId,
                       Instant expiresAt) {
    }

    /**
     * What one attempt charges. {@code rate}, {@code source} and {@code fxQuoteId} are null when the quote is already
     * in the charge currency.
     */
    public record Charge(long amountMinor, String currency, BigDecimal rate, String source, String fxQuoteId) {

        public static Charge unconverted(long amountMinor, String currency) {
            return new Charge(amountMinor, currency, null, null, null);
        }
    }

    private final PaymentProperties.Fx settings;
    private final PayPalAdapter paypal;
    private final VietcombankRates bank;
    private final Clock clock;
    private final Map<String, Rate> paypalRates = new ConcurrentHashMap<>();
    private final Map<String, String> lastFailure = new ConcurrentHashMap<>();
    private volatile Rate bankRate;
    private volatile String bankFailure;

    public FxRates(PaymentProperties properties, PayPalAdapter paypal, VietcombankRates bank, Clock clock) {
        this.settings = properties.fx();
        settings.fixedRates().forEach((currency, value) -> {
            if (!storable(value)) throw new IllegalArgumentException("Invalid fixed FX rate for " + currency);
        });
        this.paypal = paypal;
        this.bank = bank;
        this.clock = clock;
    }

    public String chargeCurrency() {
        return settings.chargeCurrency();
    }

    /** The rate a checkout would lock now, or empty when CP cannot convert {@code currency}. */
    public Optional<Rate> rate(String currency) {
        BigDecimal fixed = settings.fixedRates().get(currency);
        if (fixed == null || currency.equals(settings.chargeCurrency())) {
            return Optional.empty();
        }
        Rate quoted = paypalRates.get(currency);
        if (quoted != null && clock.instant().isBefore(quoted.expiresAt())) {
            return Optional.of(quoted);
        }
        Rate banked = bankRate;
        if (banked != null && banked.currency().equals(currency) && clock.instant().isBefore(banked.expiresAt())) {
            return Optional.of(banked);
        }
        return Optional.of(new Rate(currency, settings.chargeCurrency(), fixed, FIXED, null, null));
    }

    /**
     * The charge for a total, or empty when CP cannot convert it. {@code gatewayAmount = baseAmount / rate}, rounded
     * up to the charge currency's minor unit (D28), so the customer is never charged less than the quote.
     */
    public Optional<Charge> charge(long amountMinor, String currency) {
        if (currency.equals(settings.chargeCurrency())) {
            return Optional.of(Charge.unconverted(amountMinor, currency));
        }
        return rate(currency).map(rate -> new Charge(convert(amountMinor, currency, rate.rate()),
                settings.chargeCurrency(), rate.rate(), rate.source(), rate.fxQuoteId()));
    }

    long convert(long amountMinor, String currency, BigDecimal rate) {
        BigDecimal base = BigDecimal.valueOf(amountMinor, Currency.getInstance(currency).getDefaultFractionDigits());
        int digits = Currency.getInstance(settings.chargeCurrency()).getDefaultFractionDigits();
        return base.divide(rate, digits, RoundingMode.CEILING).movePointRight(digits).longValueExact();
    }

    /** Fetches a PayPal rate for every convertible currency. A failure keeps the fixed rate in use. */
    @Scheduled(fixedDelayString = "${cp.payment.fx.refresh:1m}")
    public void refresh() {
        if (!settings.paypalQuotes() || !paypal.configured()) {
            return;
        }
        settings.fixedRates().keySet().forEach(this::refresh);
    }

    /** Asks PayPal for one currency now, whether or not background quotes are enabled. */
    public void refresh(String currency) {
        String problem;
        try {
            PayPalAdapter.ExchangeRate quote = paypal.quoteExchangeRate(settings.chargeCurrency(), currency);
            if (!storable(quote.rate())) {
                throw new PspUnavailable("PayPal rate exceeds storage precision", null);
            }
            paypalRates.put(currency, new Rate(currency, settings.chargeCurrency(), normal(quote.rate()), PAYPAL,
                    quote.fxId(), quote.expiresAt()));
            if (lastFailure.remove(currency) != null) {
                log.info("PayPal {}→{} rate is available again", settings.chargeCurrency(), currency);
            }
            return;
        } catch (PspRejected rejected) {
            problem = rejected.failure().code();
        } catch (PspUnavailable unavailable) {
            problem = unavailable.getMessage();
        }
        // An expired PayPal rate is dropped; one that is still valid stays until its own expiry.
        paypalRates.computeIfPresent(currency, (code, rate) -> rate.expiresAt() == null
                || !clock.instant().isBefore(rate.expiresAt()) ? null : rate);
        if (!problem.equals(lastFailure.put(currency, problem))) {
            log.warn("No PayPal {}→{} rate ({}); using the next source", settings.chargeCurrency(), currency,
                    problem);
        }
    }

    /** Reads Vietcombank's VND rate for the charge currency. A failure keeps the last rate until it is too old. */
    @Scheduled(fixedDelayString = "${cp.payment.fx.vietcombank.refresh:5m}")
    public void refreshVietcombank() {
        if (!bank.enabled() || !settings.fixedRates().containsKey(VND)) {
            return;
        }
        String problem;
        try {
            Optional<BigDecimal> rate = bank.vndPer(settings.chargeCurrency());
            if (rate.isPresent() && storable(rate.get())) {
                bankRate = new Rate(VND, settings.chargeCurrency(), normal(rate.get()), VIETCOMBANK, null,
                        clock.instant().plus(settings.vietcombank().maxAge()));
                if (bankFailure != null) {
                    log.info("Vietcombank {}→VND rate is available again: {}", settings.chargeCurrency(),
                            bankRate.rate());
                    bankFailure = null;
                }
                return;
            }
            problem = "no usable " + settings.chargeCurrency() + " row";
        } catch (VietcombankRates.Unavailable unavailable) {
            problem = unavailable.getMessage();
        }
        if (!problem.equals(bankFailure)) {
            log.warn("No Vietcombank {}→VND rate ({}); the last rate stays until it is {} old",
                    settings.chargeCurrency(), problem, settings.vietcombank().maxAge());
            bankFailure = problem;
        }
    }

    // Payment and Booking both store numeric(20,8). Never price with digits that would be lost.
    private static boolean storable(BigDecimal rate) {
        return rate.signum() > 0 && rate.stripTrailingZeros().scale() <= 8 && rate.precision() - rate.scale() <= 12;
    }

    /** 25400.00000000 → 25400, without scientific notation. */
    public static BigDecimal normal(BigDecimal rate) {
        BigDecimal stripped = rate.stripTrailingZeros();
        return stripped.scale() < 0 ? stripped.setScale(0) : stripped;
    }
}
