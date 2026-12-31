package vn.rmit.roomscanner.cp.payment.service;

import java.net.URI;
import java.time.Clock;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import vn.rmit.roomscanner.cp.payment.config.PaymentProperties;
import vn.rmit.roomscanner.cp.payment.domain.Capability;
import vn.rmit.roomscanner.cp.payment.domain.CaptureMode;
import vn.rmit.roomscanner.cp.payment.domain.PaymentException;
import vn.rmit.roomscanner.cp.payment.domain.PaymentPurpose;
import vn.rmit.roomscanner.cp.payment.domain.PaymentStatus;
import vn.rmit.roomscanner.cp.payment.dto.Payments.BookingPaymentRequest;
import vn.rmit.roomscanner.cp.payment.dto.Payments.Checkout;
import vn.rmit.roomscanner.cp.payment.dto.Payments.CheckoutRequest;
import vn.rmit.roomscanner.cp.payment.fx.FxRates;
import vn.rmit.roomscanner.cp.payment.fx.FxRates.Charge;
import vn.rmit.roomscanner.cp.payment.psp.AdapterRegistry;
import vn.rmit.roomscanner.cp.payment.psp.PspAdapter;
import vn.rmit.roomscanner.cp.payment.psp.PspAdapter.CheckoutCommand;
import vn.rmit.roomscanner.cp.payment.psp.PspAdapter.CheckoutSession;
import vn.rmit.roomscanner.cp.payment.psp.PspAdapter.PspRejected;
import vn.rmit.roomscanner.cp.payment.psp.PspAdapter.PspUnavailable;
import vn.rmit.roomscanner.cp.payment.repository.PaymentRepository;
import vn.rmit.roomscanner.cp.payment.repository.PaymentRepository.NewPayment;
import vn.rmit.roomscanner.cp.payment.repository.PaymentRepository.PaymentRecord;

/**
 * Opens a pay-now checkout for Membership, or a booking checkout with pay-now or escrow when
 * {@link CaptureModePolicy} allows it (M2-41). The caller's {@code attemptKey} is the idempotency key: the same key
 * and body always return the same attempt, mode and PayPal order, also after a timeout on either side.
 *
 * <p>The request hash covers the money fields only (order, customer, provider, amount, currency, payBy). The mode is
 * decided by CP and stored with the attempt on its first claim, and {@code platformCode}, {@code providerId} and
 * {@code checkIn} are fixed by {@code orderId}, so leaving them out keeps keys stored before M2-41 replayable.
 *
 * <p>A quote in another currency is charged in USD at the rate {@link FxRates} gives when the attempt is created
 * (D28). The attempt keeps that rate and amount; a retry with the same key never takes a new rate.
 */
@Service
public class CheckoutService {

    public static final String RETURN_PATH = "/api/v1/payment-callbacks/paypal/return";
    public static final String CANCEL_PATH = "/api/v1/payment-callbacks/paypal/cancel";
    private static final Logger log = LoggerFactory.getLogger(CheckoutService.class);
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9._:-]{8,120}");
    private static final Pattern CURRENCY = Pattern.compile("[A-Z]{3}");

    private final PaymentRepository payments;
    private final AdapterRegistry registry;
    private final TransactionTemplate transaction;
    private final PaymentProperties properties;
    private final FxRates fx;
    private final Clock clock;
    private final CaptureModePolicy modes;

    public CheckoutService(PaymentRepository payments, AdapterRegistry registry, TransactionTemplate transaction,
                           PaymentProperties properties, FxRates fx, Clock clock, CaptureModePolicy modes) {
        this.modes = modes;
        this.payments = payments;
        this.fx = fx;
        this.registry = registry;
        this.transaction = transaction;
        this.properties = properties;
        this.clock = clock;
    }

    // The first or a repeated attempt for any purpose, as other CP services ask for it over Kafka (BE-U02).
    public Checkout start(CheckoutRequest request) {
        if (request.purpose() == null) {
            throw PaymentException.invalid("purpose", "Required.");
        }
        PaymentPurpose purpose;
        try {
            purpose = PaymentPurpose.valueOf(request.purpose());
        } catch (IllegalArgumentException unknown) {
            throw PaymentException.invalid("purpose", "Use BOOKING or MEMBERSHIP.");
        }
        return start(purpose, new BookingPaymentRequest(request.purposeRefId(), request.customerId(),
                request.attemptKey(), request.purpose(), request.paymentProvider(), request.amount(),
                request.payBy()));
    }

    public Checkout startBookingPayment(BookingPaymentRequest request) {
        return start(PaymentPurpose.BOOKING, request);
    }

    // {@code request.orderId()} is the purchase ID when {@code purpose} is MEMBERSHIP.
    private Checkout start(PaymentPurpose purpose, BookingPaymentRequest request) {
        validate(purpose, request);
        String provider = request.paymentProvider().toUpperCase(Locale.ROOT);
        long amount = request.amount().amount();
        String currency = request.amount().currency();
        // A retry keeps the attempt's locked charge. Another total under the same key gets its own, so the claim
        // answers IDEMPOTENCY_CONFLICT instead of storing a charge that belongs to a different total.
        Charge charge = payments.findByKey(request.customerId(), request.attemptKey())
                .filter(known -> known.amountMinor() == amount && known.currency().equals(currency))
                .map(known -> new Charge(known.chargeAmountMinor(), known.chargeCurrency(), known.fxRate(),
                        known.fxSource(), known.fxQuoteId()))
                .or(() -> fx.charge(amount, currency))
                // No rate for this currency: the registry refuses it with CURRENCY_NOT_SUPPORTED.
                .orElse(Charge.unconverted(amount, currency));
        PspAdapter adapter = registry.select(provider, purpose, charge.currency(), charge.amountMinor(),
                Capability.PAY_NOW);
        if (!request.payBy().isAfter(clock.instant())) {
            throw purpose == PaymentPurpose.BOOKING
                    ? new PaymentException(HttpStatus.CONFLICT, "QUOTE_EXPIRED",
                            "The room hold has ended. Request a new quote.")
                    : new PaymentException(HttpStatus.CONFLICT, "CHECKOUT_EXPIRED",
                            "This checkout has expired. Start again.");
        }
        String hash = RequestHash.of(purpose.name() + "_PAYMENT", "orderId", request.orderId(), "customerId",
                request.customerId(), "provider", provider, "amount", amount, "currency", currency, "payBy",
                request.payBy());

        PaymentRecord attempt = transaction.execute(status -> claim(purpose, request, provider, hash, charge));
        if (attempt.status() == PaymentStatus.CREATED) {
            attempt = open(adapter, attempt);
        }
        return reply(attempt);
    }

    private PaymentRecord claim(PaymentPurpose purpose, BookingPaymentRequest request, String provider,
                                String hash, Charge charge) {
        // Held until commit: a winner recorded by SettlementService is either visible here or waits for this claim,
        // and then finds this attempt open, so a paid order never gets a second checkout.
        payments.lockOrder(purpose, request.orderId());
        boolean known = payments.lockByKey(request.customerId(), request.attemptKey()).isPresent();
        if (!known && payments.hasWinner(purpose, request.orderId())) {
            throw alreadyPaid(purpose);
        }
        if (!known) {
            CaptureMode mode = modes.forNewAttempt(purpose, request.orderId(), provider,
                    new CaptureModePolicy.Stay(request.platformCode(), request.providerId(), request.checkIn()));
            payments.insertIfAbsent(new NewPayment(UUID.randomUUID(), request.customerId(), purpose,
                    request.orderId(), request.amount().amount(), request.amount().currency(), provider,
                    request.attemptKey(), hash, request.payBy(), charge, mode));
        }
        PaymentRecord attempt = payments.lockByKey(request.customerId(), request.attemptKey())
                // Nothing inserted and no row for this key: the order already has an open attempt.
                .orElseThrow(() -> new PaymentException(HttpStatus.CONFLICT, "PAYMENT_ATTEMPT_IN_PROGRESS",
                        "A payment for this " + noun(purpose) + " is still open. Finish or wait for it first."));
        if (!attempt.requestHash().equals(hash)) {
            throw new PaymentException(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT",
                    "This attempt key was already used for a different payment.");
        }
        return attempt;
    }

    // Creates the PayPal order outside any transaction, then records it. A retry reuses PayPal's first answer.
    private PaymentRecord open(PspAdapter adapter, PaymentRecord attempt) {
        CheckoutCommand command = new CheckoutCommand(attempt.paymentId(), attempt.purpose(), attempt.purposeRefId(),
                attempt.chargeAmountMinor(), attempt.chargeCurrency(), callback(RETURN_PATH), callback(CANCEL_PATH),
                attempt.escrow());
        try {
            CheckoutSession session = adapter.createCheckout(command);
            transaction.executeWithoutResult(status -> payments.openCheckout(attempt.paymentId(),
                    session.orderReference(), session.checkoutUrl().toString()));
            log.info("Payment {} opened PayPal order {} ({})", attempt.paymentId(), session.orderReference(),
                    attempt.captureMode());
        } catch (PspRejected rejected) {
            log.warn("PayPal refused checkout for payment {}: {}", attempt.paymentId(), rejected.failure().code());
            transaction.executeWithoutResult(status -> {
                PaymentRecord current = payments.lock(attempt.paymentId()).orElseThrow();
                if (current.status() == PaymentStatus.CREATED) {
                    payments.close(attempt.paymentId(), PaymentStatus.FAILED, rejected.failure(), null);
                }
            });
        } catch (PspUnavailable unavailable) {
            log.warn("PayPal checkout for payment {} has no answer yet: {}", attempt.paymentId(),
                    unavailable.getMessage());
            throw PaymentException.unavailable("PAYMENT_PROVIDER_UNAVAILABLE",
                    "PayPal is not responding. Try again in a moment.");
        }
        return payments.find(attempt.paymentId()).orElseThrow();
    }

    private Checkout reply(PaymentRecord attempt) {
        return switch (attempt.status()) {
            case PAYER_ACTION_REQUIRED, PAYMENT_PENDING -> new Checkout(attempt.paymentId(), attempt.gateway(),
                    attempt.status().name(), attempt.checkoutUrl(), attempt.payBy());
            case SUCCEEDED, CAPTURED_HELD -> throw alreadyPaid(attempt.purpose());
            // PayPal refused to open the order: a definitive refusal that Booking stores and replays.
            case FAILED, EXPIRED -> throw attempt.checkoutUrl() == null && attempt.status() == PaymentStatus.FAILED
                    ? new PaymentException(HttpStatus.UNPROCESSABLE_ENTITY, "PAYMENT_PROVIDER_REJECTED",
                            attempt.failureMessage())
                    : new PaymentException(HttpStatus.CONFLICT, "PAYMENT_ATTEMPT_CLOSED",
                            attempt.failureMessage() == null ? "This payment attempt is closed."
                                    : attempt.failureMessage());
            default -> throw new PaymentException(HttpStatus.CONFLICT, "PAYMENT_ATTEMPT_IN_PROGRESS",
                    "A payment for this " + noun(attempt.purpose())
                            + " is still open. Finish or wait for it first.");
        };
    }

    private URI callback(String path) {
        return UriComponentsBuilder.fromUri(properties.callbackBaseUrl()).path(path).build().toUri();
    }

    private static PaymentException alreadyPaid(PaymentPurpose purpose) {
        return new PaymentException(HttpStatus.CONFLICT, "PAYMENT_ALREADY_SUCCEEDED",
                "This " + noun(purpose) + " is already paid.");
    }

    private static String noun(PaymentPurpose purpose) {
        return purpose == PaymentPurpose.BOOKING ? "booking" : "membership";
    }

    private static void validate(PaymentPurpose purpose, BookingPaymentRequest request) {
        if (request == null) {
            throw PaymentException.invalid("body", "Send a JSON body with the documented fields.");
        }
        if (request.orderId() == null) {
            throw PaymentException.invalid("orderId", "Required.");
        }
        if (request.customerId() == null) {
            throw PaymentException.invalid("customerId", "Required.");
        }
        if (request.attemptKey() == null || !KEY.matcher(request.attemptKey()).matches()) {
            throw PaymentException.invalid("attemptKey", "8–120 letters, digits, '.', '_', ':' or '-'.");
        }
        if (!purpose.name().equals(request.purpose())) {
            throw PaymentException.invalid("purpose", "This endpoint accepts " + purpose + " only.");
        }
        if (request.paymentProvider() == null || request.paymentProvider().isBlank()) {
            throw PaymentException.invalid("paymentProvider", "Required.");
        }
        if (request.amount() == null || request.amount().amount() == null || request.amount().amount() <= 0) {
            throw PaymentException.invalid("amount.amount", "A positive amount in minor units is required.");
        }
        if (request.amount().currency() == null || !CURRENCY.matcher(request.amount().currency()).matches()) {
            throw PaymentException.invalid("amount.currency", "An ISO 4217 code such as USD is required.");
        }
        if (request.payBy() == null) {
            throw PaymentException.invalid("payBy", "Required.");
        }
        if (request.platformCode() != null && request.platformCode().length() > 64) {
            throw PaymentException.invalid("platformCode", "At most 64 characters.");
        }
        if (request.providerId() != null && request.providerId().length() > 100) {
            throw PaymentException.invalid("providerId", "At most 100 characters.");
        }
    }
}