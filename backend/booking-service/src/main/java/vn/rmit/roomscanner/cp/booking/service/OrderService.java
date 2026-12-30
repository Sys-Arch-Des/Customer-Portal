package vn.rmit.roomscanner.cp.booking.service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import vn.rmit.roomscanner.cp.booking.config.BookingProperties;
import vn.rmit.roomscanner.cp.booking.domain.BookingException;
import vn.rmit.roomscanner.cp.booking.domain.QuoteStatus;
import vn.rmit.roomscanner.cp.booking.dto.Bookings;
import vn.rmit.roomscanner.cp.booking.dto.Bookings.CreateOrder;
import vn.rmit.roomscanner.cp.booking.dto.Bookings.Money;
import vn.rmit.roomscanner.cp.booking.dto.Bookings.OrderCheckout;
import vn.rmit.roomscanner.cp.booking.repository.IdempotencyRepository;
import vn.rmit.roomscanner.cp.booking.repository.IdempotencyRepository.IdempotencyRecord;
import vn.rmit.roomscanner.cp.booking.repository.OrderRepository;
import vn.rmit.roomscanner.cp.booking.repository.OrderRepository.OrderRecord;
import vn.rmit.roomscanner.cp.booking.repository.QuoteRepository;
import vn.rmit.roomscanner.cp.booking.repository.QuoteRepository.QuoteRecord;
import vn.rmit.roomscanner.cp.booking.service.HoldReleaseService.Reason;
import vn.rmit.roomscanner.cp.booking.service.PaymentCheckouts.Checkout;
import vn.rmit.roomscanner.cp.booking.service.PaymentCheckouts.CheckoutRequest;
import vn.rmit.roomscanner.cp.booking.service.PaymentCheckouts.PaymentRefused;
import vn.rmit.roomscanner.cp.booking.service.PaymentCheckouts.PaymentUnavailable;

/**
 * HTTP-19: creates exactly one order and its first payment attempt per {@code Idempotency-Key} (contract §8.4).
 *
 * <p>The key is claimed under a row lock with the SHA-256 of the canonical request. The same key with the same
 * body replays the stored response; with another body it returns {@code 409 IDEMPOTENCY_CONFLICT}. The order is
 * committed before Payment is called. If Payment is unavailable the key keeps the order, and a retry with the same
 * key resumes with the same payment {@code attemptKey} instead of creating a second order or checkout.
 */
@Service
public class OrderService {

    private static final Logger log = LoggerFactory.getLogger(OrderService.class);
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9_.:-]{8,80}");
    private static final Pattern QUOTE_ID = Pattern.compile("[A-Za-z0-9._:-]{1,64}");
    /** A checkout needs time to finish before the hold ends. */
    private static final Duration MIN_HOLD_LEFT = Duration.ofSeconds(30);
    /** D23: PayPal cannot charge below USD 1.00 (100 minor units). */
    static final long PAYPAL_MINIMUM_USD_MINOR = 100;

    /** The HTTP status and JSON body to return; also what the key replays. */
    public record Reply(int status, String body) {
    }

    private record Claim(Reply replay, OrderRecord order) {
    }

    private final IdempotencyRepository keys;
    private final QuoteRepository quotes;
    private final OrderRepository orders;
    private final HoldReleaseService releases;
    private final PaymentCheckouts payments;
    private final TransactionTemplate transaction;
    private final ObjectMapper json;
    private final BookingProperties properties;

    public OrderService(IdempotencyRepository keys, QuoteRepository quotes, OrderRepository orders,
                        HoldReleaseService releases, PaymentCheckouts payments, TransactionTemplate transaction,
                        ObjectMapper json, BookingProperties properties) {
        this.keys = keys;
        this.quotes = quotes;
        this.orders = orders;
        this.releases = releases;
        this.payments = payments;
        this.transaction = transaction;
        this.json = json;
        this.properties = properties;
    }

    public Reply create(UUID customer, String idempotencyKey, CreateOrder body) {
        checkKey(idempotencyKey);
        validate(body);
        String hash = RequestHash.of(IdempotencyRepository.CREATE_BOOKING, "quoteId", body.quoteId(),
                "quoteRequestId", body.quoteRequestId(), "paymentProvider", body.paymentProvider());

        Claim claim = transaction.execute(status -> claim(customer, idempotencyKey, hash, body));
        if (claim.replay() != null) {
            return claim.replay();
        }
        OrderRecord order = claim.order();
        Checkout checkout;
        try {
            checkout = payments.start(new CheckoutRequest(order.orderId(), customer,
                    "booking-" + order.orderId() + "-attempt-1", "BOOKING", order.paymentProvider(),
                    new Money(order.totalMinor(), order.currency()), order.quoteExpiresAt(), order.platformCode(),
                    order.providerId(), order.checkIn()));
        } catch (PaymentUnavailable unavailable) {
            log.warn("Payment unavailable for order {}: {} ({})", order.orderId(), unavailable.getMessage(),
                    String.valueOf(unavailable.getCause()));
            // Not stored: the same key resumes this order once Payment answers.
            throw BookingException.unavailable("PAYMENT_TEMPORARILY_UNAVAILABLE",
                    "Checkout is temporarily unavailable. Your room is still held; try again in a moment.");
        } catch (PaymentRefused refused) {
            // No money can follow this attempt: close the order, release the hold and replay the refusal.
            log.info("Payment refused order {}: {}", order.orderId(), refused.code());
            Reply reply = error(new BookingException(HttpStatus.valueOf(refused.status()), refused.code(),
                    refused.getMessage() + " Your room hold has been released; request a new quote."));
            transaction.executeWithoutResult(status -> {
                orders.close(order.orderId(), refused.code());
                quotes.lockByQuoteId(order.quoteId()).filter(quote -> quote.status() == QuoteStatus.HELD)
                        .ifPresent(quote -> releases.enqueue(quote, Reason.ORDER_CLOSED_NO_PAYMENT));
                store(customer, idempotencyKey, reply);
            });
            return reply;
        } catch (BookingException paid) {
            // PAYMENT_ALREADY_SUCCEEDED: the order is paid and moves on when Payment's event arrives (M2-30).
            return error(paid);
        }
        OrderCheckout result = new OrderCheckout(order.orderId(), checkout.cpPaymentId(), order.quoteId(),
                order.paymentProvider(), order.status().name(), checkout.paymentStatus(), checkout.checkoutUrl(),
                checkout.expiresAt() == null ? order.quoteExpiresAt() : checkout.expiresAt());
        Reply reply = new Reply(HttpStatus.ACCEPTED.value(), write(new Bookings.Envelope<>(result)));
        transaction.executeWithoutResult(status -> {
            orders.attachPayment(order.orderId(), checkout.cpPaymentId());
            store(customer, idempotencyKey, reply);
        });
        return reply;
    }

    /** HTTP-19 and HTTP-22 share the key rules: required, 8–80 characters of a safe set. */
    static void checkKey(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new BookingException(HttpStatus.BAD_REQUEST, "IDEMPOTENCY_KEY_REQUIRED",
                    "Send an Idempotency-Key header with this request.");
        }
        if (!KEY.matcher(idempotencyKey).matches()) {
            throw BookingException.invalid("Idempotency-Key", "Use 8–80 letters, digits, '-', '_', '.' or ':'.");
        }
    }

    private static void validate(CreateOrder body) {
        if (body == null || body.quoteId() == null || !QUOTE_ID.matcher(body.quoteId()).matches()) {
            throw BookingException.invalid("quoteId", "Request a quote first.");
        }
        if (body.quoteRequestId() == null) {
            throw BookingException.invalid("quoteRequestId", "Send the quoteRequestId returned with the quote.");
        }
        if (body.paymentProvider() == null) {
            throw BookingException.invalid("paymentProvider", "Choose a payment provider.");
        }
        if (!"PAYPAL".equals(body.paymentProvider())) {
            throw new BookingException(HttpStatus.UNPROCESSABLE_ENTITY, "PAYMENT_PROVIDER_NOT_SUPPORTED",
                    "Pay with PayPal.", List.of(new BookingException.FieldError("paymentProvider", "Use PAYPAL.")));
        }
    }

    private Claim claim(UUID customer, String key, String hash, CreateOrder body) {
        Instant now = Instant.now();
        IdempotencyRecord record = keys.claim(customer, IdempotencyRepository.CREATE_BOOKING, key, hash,
                now.plus(properties.idempotencyRetention()));
        if (!record.requestHash().equals(hash)) {
            throw new BookingException(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT",
                    "This Idempotency-Key was already used for another request.");
        }
        if (record.responseStatus() != null) {
            return new Claim(new Reply(record.responseStatus(), record.responseBody()), null);
        }
        if (record.bookingId() != null) {
            return new Claim(null, orders.find(record.bookingId()).orElseThrow()); // resume after a Payment outage
        }

        QuoteRecord quote = quotes.lockByQuoteId(body.quoteId())
                .filter(found -> found.customerId().equals(customer)).orElse(null);
        BookingException refusal = quote == null
                ? new BookingException(HttpStatus.NOT_FOUND, "QUOTE_NOT_FOUND", "We couldn't find this quote.")
                : refuse(quote, body, now);
        if (refusal != null) {
            Reply reply = error(refusal);
            store(customer, key, reply);
            return new Claim(reply, null);
        }
        UUID orderId = UUID.randomUUID();
        orders.create(orderId, quote, properties.platformId(), body.paymentProvider());
        keys.attachBooking(customer, IdempotencyRepository.CREATE_BOOKING, key, orderId);
        return new Claim(null, orders.find(orderId).orElseThrow());
    }

    /** Why this quote cannot start a checkout, or null. Closes the hold when no gateway can charge it (D23). */
    private BookingException refuse(QuoteRecord quote, CreateOrder body, Instant now) {
        if (!quote.quoteRequestId().equals(body.quoteRequestId())) {
            return new BookingException(HttpStatus.CONFLICT, "QUOTE_MISMATCH",
                    "This quote doesn't match your request. Request a new quote.");
        }
        Optional<OrderRecord> existing = orders.findByQuoteId(quote.quoteId());
        if (existing.filter(OrderRecord::closed).isPresent()) {
            // Payment refused the earlier checkout and the hold was released.
            return new BookingException(HttpStatus.CONFLICT, "QUOTE_EXPIRED",
                    "This room hold has ended. Request a new quote.");
        }
        if (existing.isPresent()) {
            return new BookingException(HttpStatus.CONFLICT, "QUOTE_ALREADY_ORDERED",
                    "Checkout has already started for this quote. Check My bookings.");
        }
        if (quote.status() != QuoteStatus.HELD || !quote.expiresAt().isAfter(now.plus(MIN_HOLD_LEFT))) {
            return new BookingException(HttpStatus.CONFLICT, "QUOTE_EXPIRED",
                    "This room hold has ended. Request a new quote.");
        }
        if (!"USD".equals(quote.currency())) {
            releases.enqueue(quote, Reason.ORDER_CLOSED_NO_PAYMENT);
            return new BookingException(HttpStatus.UNPROCESSABLE_ENTITY, "CURRENCY_NOT_SUPPORTED",
                    "PayPal can't charge this currency.");
        }
        if (quote.totalMinor() < PAYPAL_MINIMUM_USD_MINOR) {
            releases.enqueue(quote, Reason.ORDER_CLOSED_NO_PAYMENT);
            return new BookingException(HttpStatus.UNPROCESSABLE_ENTITY, "AMOUNT_BELOW_MINIMUM",
                    "This total is below the US$1.00 PayPal minimum.");
        }
        return null;
    }

    private void store(UUID customer, String key, Reply reply) {
        keys.storeResponse(customer, IdempotencyRepository.CREATE_BOOKING, key, reply.status(), reply.body());
    }

    private Reply error(BookingException error) {
        List<Bookings.FieldError> fields = error.fieldErrors().stream()
                .map(field -> new Bookings.FieldError(field.field(), field.message())).toList();
        return new Reply(error.status().value(), write(new Bookings.ErrorEnvelope(
                new Bookings.ApiError(error.code(), error.getMessage(), error.retryable(), fields))));
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
