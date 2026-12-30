package vn.rmit.roomscanner.cp.payment.service;

import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import vn.rmit.roomscanner.cp.payment.booking.BookingQuotes;
import vn.rmit.roomscanner.cp.payment.config.PaymentProperties;
import vn.rmit.roomscanner.cp.payment.domain.PaymentException;
import vn.rmit.roomscanner.cp.payment.domain.PaymentPurpose;
import vn.rmit.roomscanner.cp.payment.domain.PaymentStatus;
import vn.rmit.roomscanner.cp.payment.dto.Payments.ExchangeRate;
import vn.rmit.roomscanner.cp.payment.dto.Payments.FxQuote;
import vn.rmit.roomscanner.cp.payment.dto.Payments.Money;
import vn.rmit.roomscanner.cp.payment.fx.FxRates;
import vn.rmit.roomscanner.cp.payment.dto.Payments.PaymentView;
import vn.rmit.roomscanner.cp.payment.dto.Payments.ProviderList;
import vn.rmit.roomscanner.cp.payment.psp.AdapterRegistry;
import vn.rmit.roomscanner.cp.payment.repository.PaymentRepository;
import vn.rmit.roomscanner.cp.payment.repository.PaymentRepository.PaymentRecord;

/**
 * HTTP-28, HTTP-29 and the display exchange rate. Reads only; none of them ever talks to PayPal. HTTP-28 for a
 * booking reads Booking.
 */
@Service
public class PaymentQueries {

    private final AdapterRegistry registry;
    private final PaymentRepository payments;
    private final BookingQuotes quotes;
    private final Clock clock;
    private final PaymentProperties properties;
    private final FxRates fx;

    public PaymentQueries(AdapterRegistry registry, PaymentRepository payments, BookingQuotes quotes, Clock clock,
                          PaymentProperties properties, FxRates fx) {
        this.properties = properties;
        this.fx = fx;
        this.registry = registry;
        this.payments = payments;
        this.quotes = quotes;
        this.clock = clock;
    }

    /**
     * HTTP-28. BOOKING prices the customer's own stored quote ({@code quoteId}, required); MEMBERSHIP prices the
     * server-side Premium fee, with {@code currency} as a filter and no quote.
     */
    public ProviderList providers(UUID customerId, String purpose, String quoteId, String currency, String country) {
        PaymentPurpose parsed;
        try {
            parsed = PaymentPurpose.valueOf(purpose == null ? "" : purpose.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException invalid) {
            throw PaymentException.invalid("purpose", "Use BOOKING or MEMBERSHIP.");
        }
        if (country != null && !country.matches("[A-Za-z]{2}")) {
            throw PaymentException.invalid("country", "A two-letter country code such as VN.");
        }
        String countryCode = country == null ? null : country.toUpperCase(Locale.ROOT);
        if (parsed == PaymentPurpose.MEMBERSHIP) {
            if (quoteId != null) {
                throw PaymentException.invalid("quoteId", "Only a booking has a quote.");
            }
            if (currency == null || !currency.matches("[A-Za-z]{3}")) {
                throw PaymentException.invalid("currency", "An ISO 4217 code such as USD is required.");
            }
            // Priced from the server-side Premium fee; the requested currency is only a filter (no FX in M2).
            String code = currency.toUpperCase(Locale.ROOT);
            PaymentProperties.Price premium = properties.premiumPrice();
            if (!premium.currency().equals(code)) {
                // HTTP-28 order: country first, then currency.
                String reason = registry.unavailableReason(parsed, code, countryCode);
                return new ProviderList(List.of(), reason == null || "COUNTRY_NOT_SUPPORTED".equals(reason)
                        ? reason : "CURRENCY_NOT_SUPPORTED");
            }
            return list(parsed, code, countryCode, premium.amount());
        }
        if (quoteId == null || !quoteId.matches("[A-Za-z0-9._:-]{1,64}")) {
            throw PaymentException.invalid("quoteId", "Send the quoteId of the booking you are paying for.");
        }
        BookingQuotes.QuoteAmount quote = quotes.find(quoteId, customerId);
        if (!quote.heldAt(clock.instant())) {
            throw new PaymentException(HttpStatus.CONFLICT, "QUOTE_EXPIRED",
                    "This room hold has ended. Request a new quote.");
        }
        // A quote in another currency is offered by what it would be charged now (D28); HTTP-19 locks its own rate.
        BookingQuotes.Money total = quote.totalAmount();
        return fx.charge(total.amount(), total.currency())
                .map(charge -> list(parsed, charge.currency(), countryCode, charge.amountMinor()))
                .orElseGet(() -> list(parsed, total.currency(), countryCode, total.amount()));
    }

    /** The public display rate for {@code currency} against USD; 404 when CP cannot convert it. */
    public ExchangeRate exchangeRate(String currency) {
        String code = currency == null ? "" : currency.toUpperCase(Locale.ROOT);
        if (!code.matches("[A-Z]{3}")) {
            throw PaymentException.invalid("currency", "An ISO 4217 code such as VND is required.");
        }
        FxRates.Rate rate = fx.rate(code).orElseThrow(() -> new PaymentException(HttpStatus.NOT_FOUND,
                "CURRENCY_NOT_SUPPORTED", "CP has no exchange rate for " + code + "."));
        return new ExchangeRate(rate.chargeCurrency(), rate.currency(), rate.rate(), rate.source(),
                rate.expiresAt());
    }

    private ProviderList list(PaymentPurpose purpose, String currency, String country, Long amount) {
        List<AdapterRegistry.Option> items = registry.available(purpose, currency, country, amount);
        return new ProviderList(items, items.isEmpty() ? registry.unavailableReason(purpose, currency, country) : null);
    }

    /** The attempt, only for its own customer: another customer's ID answers 404 like an unknown one. */
    public PaymentView view(UUID customerId, UUID paymentId) {
        PaymentRecord payment = payments.find(paymentId)
                .filter(found -> found.customerId().equals(customerId))
                .orElseThrow(PaymentException::notFound);
        return view(payment);
    }

    static PaymentView view(PaymentRecord payment) {
        Money base = new Money(payment.amountMinor(), payment.currency());
        Money gateway = payment.gatewayAmountMinor() == null
                ? new Money(payment.chargeAmountMinor(), payment.chargeCurrency())
                : new Money(payment.gatewayAmountMinor(), payment.gatewayCurrency());
        FxQuote fxQuote = payment.fxRate() == null ? null : new FxQuote(payment.currency(), payment.chargeCurrency(),
                payment.fxRate(), payment.fxSource(), payment.fxQuoteId());
        // Only while PayPal still waits for the buyer: not once CP asked to authorize or capture (escrow, M2-41).
        boolean waiting = payment.status() == PaymentStatus.PAYER_ACTION_REQUIRED
                && payment.captureRequestedAt() == null && payment.authorizeRequestedAt() == null
                && payment.pspAuthorizationReference() == null;
        // status is the §1.4 value as stored: CAPTURED_HELD for an escrow capture ("Paid, held until the provider
        // confirms", ESCROW.md rule 5), SUCCEEDED for pay-now.
        return new PaymentView(payment.paymentId(), payment.purpose().name(), payment.purposeRefId(),
                payment.gateway(), payment.status().name(), base, gateway, payment.authorizedAt(), payment.capturedAt(),
                payment.failureCode(), payment.failureMessage(), waiting ? payment.checkoutUrl() : null,
                payment.payBy(), fxQuote);
    }
}
