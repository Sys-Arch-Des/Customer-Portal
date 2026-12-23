package vn.rmit.roomscanner.cp.payment.service;

import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import vn.rmit.roomscanner.cp.payment.booking.BookingOrders;
import vn.rmit.roomscanner.cp.payment.booking.BookingOrders.OrderPayment;
import vn.rmit.roomscanner.cp.payment.domain.PaymentException;
import vn.rmit.roomscanner.cp.payment.domain.PaymentPurpose;
import vn.rmit.roomscanner.cp.payment.domain.PaymentStatus;
import vn.rmit.roomscanner.cp.payment.dto.Payments.AttemptRequest;
import vn.rmit.roomscanner.cp.payment.dto.Payments.AttemptStarted;
import vn.rmit.roomscanner.cp.payment.dto.Payments.BookingPaymentRequest;
import vn.rmit.roomscanner.cp.payment.dto.Payments.Checkout;
import vn.rmit.roomscanner.cp.payment.dto.Payments.Money;
import vn.rmit.roomscanner.cp.payment.repository.PaymentRepository;
import vn.rmit.roomscanner.cp.payment.repository.PaymentRepository.PaymentRecord;

/**
 * HTTP-30: a new PayPal attempt for an unpaid order (contract §8.4, D5a, D19, M2-31). The order, quote and PP hold
 * stay the same, so no PP-10 is sent; only the payment attempt is new.
 *
 * <ul>
 *   <li>The customer's {@code Idempotency-Key} becomes the attempt key ({@code retry:<key>}): the same key and order
 *       return the same attempt, also after a timeout.</li>
 *   <li>Booking's order decides whether a retry is possible at all. A closed order (decision B1) or a hold that is
 *       no longer {@code HELD} answers {@code 409 QUOTE_EXPIRED}; a paid order {@code 409 PAYMENT_ALREADY_SUCCEEDED};
 *       an order whose PP-04 started {@code 409 BOOKING_SUBMISSION_STARTED}.</li>
 *   <li>A new attempt keeps the capture mode of the order's first attempt (pay-now or escrow, M2-41); see
 *       {@link CaptureModePolicy}.</li>
 *   <li>Before refusing with {@code 409 PAYMENT_ATTEMPT_IN_PROGRESS}, an earlier attempt whose capture is pending
 *       or unknown is reconciled with PayPal first (D19): a capture PayPal declined frees the order for the new
 *       attempt, and one PayPal completed makes the order paid instead.</li>
 * </ul>
 */
@Service
public class PaymentAttemptService {

    static final String KEY_PREFIX = "retry:";
    private static final Logger log = LoggerFactory.getLogger(PaymentAttemptService.class);
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9_.:-]{8,80}");

    private final BookingOrders orders;
    private final PaymentRepository payments;
    private final CheckoutService checkouts;
    private final SettlementService settlement;
    private final Clock clock;

    public PaymentAttemptService(BookingOrders orders, PaymentRepository payments, CheckoutService checkouts,
                                 SettlementService settlement, Clock clock) {
        this.orders = orders;
        this.payments = payments;
        this.checkouts = checkouts;
        this.settlement = settlement;
        this.clock = clock;
    }

    public AttemptStarted start(UUID customerId, UUID orderId, String idempotencyKey, AttemptRequest body) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new PaymentException(HttpStatus.BAD_REQUEST, "IDEMPOTENCY_KEY_REQUIRED",
                    "Send an Idempotency-Key header with this request.");
        }
        if (!KEY.matcher(idempotencyKey).matches()) {
            throw PaymentException.invalid("Idempotency-Key", "Use 8–80 letters, digits, '-', '_', '.' or ':'.");
        }
        OrderPayment order = orders.find(orderId, customerId);
        String provider = body == null || body.paymentProvider() == null ? order.paymentProvider()
                : body.paymentProvider().toUpperCase(Locale.ROOT);
        String attemptKey = KEY_PREFIX + idempotencyKey;
        boolean replay = payments.findByKey(customerId, attemptKey).isPresent();
        if (!replay) {
            refuse(order);
            reconcileOpenAttempt(orderId);
        }
        Checkout checkout = checkouts.startBookingPayment(new BookingPaymentRequest(orderId, customerId, attemptKey,
                PaymentPurpose.BOOKING.name(), provider,
                new Money(order.totalAmount().amount(), order.totalAmount().currency()), order.expiresAt(),
                order.platformCode(), order.providerId(), order.checkIn()));
        if (!replay) {
            log.info("Payment {} is a new attempt for order {}", checkout.cpPaymentId(), orderId);
        }
        return new AttemptStarted(orderId, checkout.cpPaymentId(), order.quoteId(), checkout.paymentProvider(),
                "PAYMENT_PENDING", checkout.paymentStatus(), checkout.checkoutUrl(),
                checkout.expiresAt() == null ? order.expiresAt() : checkout.expiresAt());
    }

    /** Why Booking's order cannot take a new attempt, in the order a customer can act on. */
    private void refuse(OrderPayment order) {
        Instant now = clock.instant();
        if (order.closed() || !"HELD".equals(order.holdStatus()) || !order.expiresAt().isAfter(now)) {
            throw new PaymentException(HttpStatus.CONFLICT, "QUOTE_EXPIRED",
                    "This room hold has ended. Request a new quote.");
        }
        switch (order.status()) {
            case "PAYMENT_PENDING" -> {
                // the only status that takes a new attempt
            }
            case "PAYMENT_VERIFIED" -> throw new PaymentException(HttpStatus.CONFLICT, "PAYMENT_ALREADY_SUCCEEDED",
                    "This booking is already paid.");
            default -> throw new PaymentException(HttpStatus.CONFLICT, "BOOKING_SUBMISSION_STARTED",
                    "This booking is already paid and is being confirmed with the property.");
        }
    }

    /** D19: an earlier attempt whose capture outcome is open is asked about once more before anything new starts. */
    private void reconcileOpenAttempt(UUID orderId) {
        payments.findOpen(PaymentPurpose.BOOKING, orderId)
                .filter(open -> open.status() == PaymentStatus.PAYMENT_PENDING
                        || open.status() == PaymentStatus.UNKNOWN_REQUIRES_RECONCILIATION
                        || open.captureRequestedAt() != null
                        // Escrow (M2-41): an authorize was requested or PayPal holds an authorization.
                        || open.authorizeRequestedAt() != null || open.pspAuthorizationReference() != null)
                .map(PaymentRecord::paymentId)
                .ifPresent(paymentId -> {
                    SettlementService.Outcome outcome = settlement.settle(paymentId);
                    log.info("Reconciled payment {} before a new attempt for order {}: {}", paymentId, orderId,
                            outcome.payment().status());
                });
    }
}
