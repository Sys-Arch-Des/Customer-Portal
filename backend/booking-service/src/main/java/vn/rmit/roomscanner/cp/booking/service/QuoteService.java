package vn.rmit.roomscanner.cp.booking.service;

import java.time.Instant;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import vn.rmit.roomscanner.cp.booking.config.BookingProperties;
import vn.rmit.roomscanner.cp.booking.domain.BookingException;
import vn.rmit.roomscanner.cp.booking.domain.QuoteStatus;
import vn.rmit.roomscanner.cp.booking.dto.Bookings.Money;
import vn.rmit.roomscanner.cp.booking.dto.Bookings.Quote;
import vn.rmit.roomscanner.cp.booking.dto.Bookings.QuoteRequest;
import vn.rmit.roomscanner.cp.booking.dto.PartnerPayloads;
import vn.rmit.roomscanner.cp.booking.dto.PartnerPayloads.QuoteReply;
import vn.rmit.roomscanner.cp.booking.repository.PartnerRequestRepository;
import vn.rmit.roomscanner.cp.booking.repository.PartnerRequestRepository.Status;
import vn.rmit.roomscanner.cp.booking.repository.PartnerRequestRepository.Type;
import vn.rmit.roomscanner.cp.booking.repository.QuoteRepository;
import vn.rmit.roomscanner.cp.booking.repository.QuoteRepository.NewQuote;
import vn.rmit.roomscanner.cp.booking.repository.QuoteRepository.QuoteRecord;
import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaOperations;
import vn.rmit.roomscanner.cp.messaging.ReplyError;
import vn.rmit.roomscanner.cp.messaging.requestreply.RequestOutcome;
import vn.rmit.roomscanner.cp.messaging.requestreply.RequestReplyClient;

/**
 * HTTP-18: asks PP for a price and an inventory hold (PP-08) and keeps the quote that HTTP-19 binds to.
 *
 * <p>The {@code quoteRequestId} is PP's idempotency key. A request whose outcome is unconfirmed (no reply, or a
 * retryable PP error) can be retried with the same ID and body, and PP returns the same hold. Changing the room,
 * dates or party needs a new ID; PP then releases the older hold for the same stay.
 */
@Service
public class QuoteService {

    private static final Logger log = LoggerFactory.getLogger(QuoteService.class);
    private static final Pattern PARTNER_ID = Pattern.compile("[A-Za-z0-9._:-]{1,64}");
    private static final Pattern CURRENCY = Pattern.compile("[A-Z]{3}");
    private static final Set<String> MEMBERSHIP = Set.of("STANDARD", "PREMIUM");
    static final int MAX_PER_FIELD = 50;

    private final RequestReplyClient client;
    private final QuoteRepository quotes;
    private final PartnerRequestRepository partnerRequests;
    private final TransactionTemplate transaction;
    private final EnvelopeCodec codec;
    private final Clock clock;
    private final BookingProperties properties;

    private final PmsBooking pms;

    public QuoteService(RequestReplyClient client, QuoteRepository quotes, PartnerRequestRepository partnerRequests,
                        TransactionTemplate transaction, EnvelopeCodec codec, BookingProperties properties,
                        Clock clock, PmsBooking pms) {
        this.pms = pms;
        this.clock = clock;
        this.client = client;
        this.quotes = quotes;
        this.partnerRequests = partnerRequests;
        this.transaction = transaction;
        this.codec = codec;
        this.properties = properties;
    }

    record Stay(String roomId, LocalDate checkIn, LocalDate checkOut, int quantity, int adults, int children) {

        String hash() {
            return RequestHash.of("QUOTE", "roomId", roomId, "checkIn", checkIn, "checkOut", checkOut, "quantity",
                    quantity, "adults", adults, "children", children);
        }
    }

    /** The prepared request: either an answer already known to CP, or what to send to PP. */
    private record Prepared(Quote known, BookingException knownError, UUID correlationId,
                            PartnerPayloads.QuoteRequest payload) {
    }

    /** What to return after the PP outcome has been stored. */
    private record Settled(Quote quote, BookingException error) {
    }

    public CompletableFuture<Quote> requestQuote(UUID customer, QuoteRequest body) {
        Stay stay = validate(body, clock);
        UUID quoteRequestId = body.quoteRequestId() == null ? UUID.randomUUID() : body.quoteRequestId();
        if (body.platformId() != null) {
            return pms.quote(customer, quoteRequestId, body.platformId(), stay);
        }
        Prepared prepared = transaction.execute(status -> prepare(customer, quoteRequestId, stay));
        if (prepared.known() != null) {
            return CompletableFuture.completedFuture(prepared.known());
        }
        if (prepared.knownError() != null) {
            return CompletableFuture.failedFuture(prepared.knownError());
        }
        return client.request(KafkaOperations.PP_08_QUOTE, quoteRequestId.toString(), prepared.payload(),
                        QuoteReply.class, prepared.correlationId().toString())
                .thenApply(outcome -> {
                    Settled settled = transaction.execute(status ->
                            settle(quoteRequestId, prepared.correlationId(), prepared.payload(), outcome));
                    if (settled.error() != null) {
                        throw settled.error();
                    }
                    return settled.quote();
                });
    }

    static Stay validate(QuoteRequest body, Clock clock) {
        if (body == null) {
            throw BookingException.invalid("body", "Send the room, dates and guests.");
        }
        if (body.roomId() == null || !PARTNER_ID.matcher(body.roomId()).matches()) {
            throw BookingException.invalid("roomId", "Choose a room.");
        }
        if (body.checkIn() == null || body.checkOut() == null) {
            throw BookingException.invalid("checkIn", "Choose check-in and check-out dates.");
        }
        if (!body.checkOut().isAfter(body.checkIn())) {
            throw BookingException.invalid("checkOut", "Choose a check-out date after check-in.");
        }
        if (StayDates.startsInThePast(body.checkIn(), clock)) {
            throw BookingException.unprocessable("checkIn", "Choose a check-in date from today onwards.");
        }
        if (StayDates.tooLong(body.checkIn(), body.checkOut())) {
            if (body.platformId() != null) throw PmsBooking.refusal("RULE_MAX_NIGHTS");
            throw BookingException.unprocessable("checkOut", "A stay can be at most 30 nights.");
        }
        int quantity = count(body.quantity(), "quantity", 1, "Choose at least one room.");
        int adults = count(body.adults(), "adults", 1, "Choose at least one adult.");
        int children = body.children() == null ? 0 : count(body.children(), "children", 0, "Children can't be negative.");
        if (quantity > adults + children) {
            if (body.platformId() != null) throw PmsBooking.refusal("RULE_QUANTITY_EXCEEDS_GUESTS");
            throw new BookingException(HttpStatus.UNPROCESSABLE_ENTITY, "QUANTITY_EXCEEDS_GUESTS",
                    "Select no more rooms than the total number of guests.",
                    java.util.List.of(new BookingException.FieldError("quantity",
                            "Select no more rooms than the total number of guests.")));
        }
        return new Stay(body.roomId(), body.checkIn(), body.checkOut(), quantity, adults, children);
    }

    private static int count(Integer value, String field, int min, String message) {
        if (value == null || value < min) {
            throw BookingException.invalid(field, message);
        }
        if (value > MAX_PER_FIELD) {
            throw BookingException.invalid(field, "Choose " + MAX_PER_FIELD + " or fewer.");
        }
        return value;
    }

    private Prepared prepare(UUID customer, UUID quoteRequestId, Stay stay) {
        String hash = stay.hash();
        quotes.insertIfAbsent(new NewQuote(quoteRequestId, customer, hash, properties.platformId(), stay.roomId(),
                stay.checkIn(), stay.checkOut(), stay.quantity(), stay.adults(), stay.children()));
        QuoteRecord quote = quotes.lock(quoteRequestId).orElseThrow();
        if (!quote.customerId().equals(customer) || !quote.requestHash().equals(hash)) {
            // Never reveal another customer's request; both cases mean "choose a new quoteRequestId".
            return new Prepared(null, new BookingException(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT",
                    "This quote request was already used for another stay. Start a new quote."), null, null);
        }
        switch (quote.status()) {
            case REQUESTED, UNKNOWN -> {
                // A first request, or a retry after an unconfirmed outcome: PP returns the same hold for this ID.
            }
            case UNAVAILABLE -> {
                return new Prepared(null, rejection(quote.errorCode(), null), null, null);
            }
            default -> {
                return new Prepared(QuoteViews.of(quote), null, null, null);
            }
        }
        quotes.markStatus(quoteRequestId, QuoteStatus.REQUESTED, null);
        UUID correlationId = UUID.randomUUID();
        PartnerPayloads.QuoteRequest payload = new PartnerPayloads.QuoteRequest(quoteRequestId.toString(),
                customer.toString(), properties.platformId(), stay.roomId(), stay.checkIn(), stay.checkOut(),
                stay.quantity(), stay.adults(), stay.children());
        partnerRequests.insert(correlationId, Type.QUOTE_AND_HOLD, quoteRequestId,
                KafkaOperations.PP_08_QUOTE.requestTopic(), KafkaOperations.PP_08_QUOTE.replyTopic(),
                codec.toTree(payload).toString(), Status.SENT, 1, null);
        return new Prepared(null, null, correlationId, payload);
    }

    private Settled settle(UUID quoteRequestId, UUID correlationId, PartnerPayloads.QuoteRequest sent,
                           RequestOutcome<QuoteReply> outcome) {
        QuoteRecord quote = quotes.lock(quoteRequestId).orElseThrow();
        return switch (outcome) {
            case RequestOutcome.Success<QuoteReply> success -> {
                String problem = invalidReply(sent, success.data());
                if (problem == null && quotes.quoteIdTakenByOther(success.data().quoteId(), quoteRequestId)) {
                    problem = "quoteId is bound to another quote request";
                }
                if (problem != null) {
                    log.warn("Rejected PP-08 reply for {}: {}", quoteRequestId, problem);
                    partnerRequests.finish(correlationId, Status.FAILED, success.attemptsSent(), "INVALID_REPLY");
                    quotes.markStatus(quoteRequestId, QuoteStatus.UNKNOWN, null);
                    yield new Settled(null, new BookingException(HttpStatus.BAD_GATEWAY, "INVALID_PARTNER_RESPONSE",
                            "The property sent an incomplete quote. Try again."));
                }
                partnerRequests.finish(correlationId, Status.REPLIED, success.attemptsSent(), null);
                if (quote.status() == QuoteStatus.HELD && success.data().quoteId().equals(quote.quoteId())) {
                    yield new Settled(QuoteViews.of(quote), null); // a concurrent identical request stored it first
                }
                quotes.markHeld(quoteRequestId, success.data());
                yield new Settled(QuoteViews.of(quotes.find(quoteRequestId).orElseThrow()), null);
            }
            case RequestOutcome.ErrorReply<QuoteReply> reply -> {
                ReplyError error = reply.error();
                partnerRequests.finish(correlationId, Status.REPLIED, reply.attemptsSent(), error.code());
                if (error.retryable() || "TEMPORARILY_UNAVAILABLE".equals(error.code())) {
                    // Nothing definitive happened; the same quoteRequestId may be retried.
                    yield new Settled(null, BookingException.unavailable("QUOTE_TEMPORARILY_UNAVAILABLE",
                            "The property can't confirm a price right now. Try again in a moment."));
                }
                quotes.markStatus(quoteRequestId, QuoteStatus.UNAVAILABLE, error.code());
                yield new Settled(null, rejection(error.code(), error.message()));
            }
            case RequestOutcome.Unknown<QuoteReply> unknown -> {
                partnerRequests.finish(correlationId, Status.FAILED, unknown.attemptsSent(), "NO_REPLY");
                if (quote.status() != QuoteStatus.HELD) {
                    quotes.markStatus(quoteRequestId, QuoteStatus.UNKNOWN, null);
                }
                yield new Settled(null, BookingException.unavailable("QUOTE_TEMPORARILY_UNAVAILABLE",
                        "We didn't hear back from the property. Try again; your request is kept."));
            }
        };
    }

    /** Maps a definitive PP-08 error to HTTP-18 (contract §8.3). */
    static BookingException rejection(String code, String partnerMessage) {
        return switch (code == null ? "" : code) {
            case "ROOM_NOT_AVAILABLE" -> new BookingException(HttpStatus.CONFLICT, "QUOTE_NOT_AVAILABLE",
                    "At least one night of this stay is no longer available. Choose another room or change your dates.");
            case "QUANTITY_EXCEEDS_GUESTS" -> new BookingException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "QUANTITY_EXCEEDS_GUESTS", "Select no more rooms than the total number of guests.");
            case "GUESTS_EXCEED_CAPACITY" -> new BookingException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "GUESTS_EXCEED_CAPACITY", "These rooms can't fit your group. Add a room or choose another room.");
            case "ROOM_NOT_FOUND" -> new BookingException(HttpStatus.NOT_FOUND, "ROOM_NOT_FOUND",
                    "This room is no longer offered.");
            case "IDEMPOTENCY_CONFLICT" -> new BookingException(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT",
                    "This quote request was already used for another stay. Start a new quote.");
            case "VALIDATION_ERROR" -> new BookingException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_ERROR",
                    partnerMessage == null ? "The property can't quote this stay." : partnerMessage);
            default -> new BookingException(HttpStatus.BAD_GATEWAY, code.isEmpty() ? "PARTNER_ERROR" : code,
                    "The property couldn't quote this stay.");
        };
    }

    /** Returns why a PP-08 reply cannot be trusted, or null. Every echo must match what CP sent. */
    static String invalidReply(PartnerPayloads.QuoteRequest sent, QuoteReply reply) {
        if (reply == null) return "no data";
        if (reply.quoteId() == null || !PARTNER_ID.matcher(reply.quoteId()).matches()) return "quoteId";
        if (!sent.quoteRequestId().equals(reply.quoteRequestId())) return "quoteRequestId";
        if (reply.platformId() != null && !sent.platformId().equals(reply.platformId())) return "platformId";
        if (!sent.roomId().equals(reply.roomId())) return "roomId";
        if (!sent.checkIn().equals(reply.checkIn()) || !sent.checkOut().equals(reply.checkOut())) return "dates";
        if (!Integer.valueOf(sent.quantity()).equals(reply.quantity()) || !Integer.valueOf(sent.adults()).equals(reply.adults())
                || !Integer.valueOf(sent.children()).equals(reply.children())) return "party";
        if (reply.providerId() == null || !PARTNER_ID.matcher(reply.providerId()).matches()) return "providerId";
        if (reply.branchId() == null || !PARTNER_ID.matcher(reply.branchId()).matches()) return "branchId";
        if (reply.membership() == null || !MEMBERSHIP.contains(reply.membership())) return "membership";
        if (reply.discountPackageId() != null && !PARTNER_ID.matcher(reply.discountPackageId()).matches()) {
            return "discountPackageId";
        }
        PartnerPayloads.Money subtotal = reply.subtotalAmount(), discount = reply.discountAmount(),
                total = reply.totalAmount();
        if (subtotal == null || discount == null || total == null || subtotal.amount() == null
                || discount.amount() == null || total.amount() == null) return "amounts";
        if (total.currency() == null || !CURRENCY.matcher(total.currency()).matches()
                || !total.currency().equals(subtotal.currency()) || !total.currency().equals(discount.currency())) {
            return "currency";
        }
        if (discount.amount() < 0 || total.amount() < 0 || subtotal.amount() - discount.amount() != total.amount()) {
            return "total";
        }
        if (reply.expiresAt() == null || !reply.expiresAt().isAfter(Instant.now())) return "expiresAt";
        if (!"HELD".equals(reply.inventoryHoldStatus())) return "inventoryHoldStatus";
        return null;
    }

    /** Builds HTTP-18 responses from stored quotes. */
    static final class QuoteViews {
        private QuoteViews() {
        }

        static Quote of(QuoteRecord q) {
            String hold = switch (q.status()) {
                case HELD -> q.expiresAt().isAfter(Instant.now()) ? "HELD" : "EXPIRED";
                default -> q.status().name();
            };
            return new Quote(q.quoteId(), q.quoteRequestId(), q.roomId(), q.providerId(), q.checkIn(), q.checkOut(),
                    q.quantity(), q.adults(), q.children(), q.membership(), q.discountPackageId(),
                    new Money(q.subtotalMinor(), q.currency()), new Money(q.discountMinor(), q.currency()),
                    new Money(q.totalMinor(), q.currency()), q.expiresAt(), hold);
        }
    }
}
