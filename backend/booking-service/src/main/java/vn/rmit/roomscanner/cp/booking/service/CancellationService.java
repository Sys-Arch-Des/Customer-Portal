package vn.rmit.roomscanner.cp.booking.service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import vn.rmit.roomscanner.cp.booking.config.BookingProperties;
import vn.rmit.roomscanner.cp.booking.domain.BookingException;
import vn.rmit.roomscanner.cp.booking.domain.OrderStatus;
import vn.rmit.roomscanner.cp.booking.dto.Bookings;
import vn.rmit.roomscanner.cp.booking.dto.Bookings.CancellationAccepted;
import vn.rmit.roomscanner.cp.booking.dto.Bookings.CancellationRequest;
import vn.rmit.roomscanner.cp.booking.dto.PartnerPayloads.CancelReply;
import vn.rmit.roomscanner.cp.booking.dto.PartnerPayloads.CancelRequest;
import vn.rmit.roomscanner.cp.booking.repository.CancellationRepository;
import vn.rmit.roomscanner.cp.booking.repository.CancellationRepository.Cancellation;
import vn.rmit.roomscanner.cp.booking.repository.IdempotencyRepository;
import vn.rmit.roomscanner.cp.booking.repository.IdempotencyRepository.IdempotencyRecord;
import vn.rmit.roomscanner.cp.booking.repository.PaidOrderRepository;
import vn.rmit.roomscanner.cp.booking.repository.PaidOrderRepository.PaidOrder;
import vn.rmit.roomscanner.cp.booking.repository.PartnerRequestRepository;
import vn.rmit.roomscanner.cp.booking.repository.PartnerRequestRepository.PartnerRequest;
import vn.rmit.roomscanner.cp.booking.repository.PartnerRequestRepository.Status;
import vn.rmit.roomscanner.cp.booking.repository.PartnerRequestRepository.Type;
import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.messaging.KafkaOperation;
import vn.rmit.roomscanner.cp.messaging.KafkaOperations;
import vn.rmit.roomscanner.cp.messaging.outbox.OutboxWriter;

/**
 * M2-40: HTTP-22 and PP-05, the customer's request to cancel an accepted booking (contract §8.13, PP v0.6 §4.7).
 *
 * <ol>
 * <li>HTTP-22 claims {@code (customer, CANCEL_BOOKING, Idempotency-Key)} with the SHA-256 of the request, like
 * HTTP-19. Only the owner's accepted booking whose reservation is {@code PENDING} or {@code APPROVED} can be
 * cancelled. One request is open per booking: a second key gets the open one back.</li>
 * <li>PP-05 goes through the outbox in the same transaction, keyed by PP's {@code bookingId}. It is resent with the
 * same correlationId and payload (D1), and after the D1 sends again later with backoff, never under a new
 * {@code cancellationId}: a timeout is not a refusal and must never cancel twice.</li>
 * <li>PP's cancelled snapshot is applied by version ({@link ReservationSnapshots}), which also settles the request
 * as {@code ACCEPTED}, and writes {@code booking.status.changed CANCELLED}. A CP-01 {@code CANCELLED_BY_CUSTOMER}
 * that arrives first settles it the same way. PP's refusal codes settle it as {@code REFUSED} and leave the
 * reservation as it was.</li>
 * </ol>
 */
@Service
public class CancellationService {

    private static final Logger log = LoggerFactory.getLogger(CancellationService.class);
    static final KafkaOperation PP_05 = KafkaOperations.PP_05_CANCEL_BOOKING;
    /** PP's final answers to PP-05 (PP v0.6 §4.7). {@code IDEMPOTENCY_CONFLICT} is not one: it is resent later. */
    static final Set<String> REFUSALS = Set.of("BOOKING_NOT_CANCELLABLE", "NOT_BOOKING_OWNER", "BOOKING_NOT_FOUND");
    static final int MAX_REASON = 500;
    private static final Set<String> CANCELLABLE = Set.of("PENDING", "APPROVED");
    private static final Pattern BOOKING_ID = Pattern.compile("[A-Za-z0-9._:-]{1,64}");

    private final IdempotencyRepository keys;
    private final PaidOrderRepository orders;
    private final CancellationRepository cancellations;
    private final PartnerRequestRepository partnerRequests;
    private final ReservationSnapshots snapshots;
    private final OutboxWriter outbox;
    private final EnvelopeCodec codec;
    private final TransactionTemplate transaction;
    private final ObjectMapper json;
    private final BookingProperties properties;

    private final PmsBooking pms;

    public CancellationService(IdempotencyRepository keys, PaidOrderRepository orders,
                               CancellationRepository cancellations, PartnerRequestRepository partnerRequests,
                               ReservationSnapshots snapshots, OutboxWriter outbox, EnvelopeCodec codec,
                               TransactionTemplate transaction, ObjectMapper json, BookingProperties properties, PmsBooking pms) {
        this.pms = pms;
        this.keys = keys;
        this.orders = orders;
        this.cancellations = cancellations;
        this.partnerRequests = partnerRequests;
        this.snapshots = snapshots;
        this.outbox = outbox;
        this.codec = codec;
        this.transaction = transaction;
        this.json = json;
        this.properties = properties;
    }

    // ------------------------------------------------------------------ HTTP-22

    /** {@code 202} with the (new or open) cancellation, or a stored refusal. {@code bookingId} is PP's ID. */
    public OrderService.Reply request(UUID customer, String bookingId, String idempotencyKey,
                                      CancellationRequest body) {
        OrderService.checkKey(idempotencyKey);
        String reason = body == null || body.reason() == null || body.reason().isBlank() ? null : body.reason().strip();
        if (reason != null && reason.codePointCount(0, reason.length()) > MAX_REASON) {
            throw BookingException.invalid("reason", "Use at most 500 characters.");
        }
        if (bookingId == null || !BOOKING_ID.matcher(bookingId).matches()) {
            throw notFound();
        }
        String hash = RequestHash.of(IdempotencyRepository.CANCEL_BOOKING, "bookingId", bookingId, "reason", reason);
        return transaction.execute(status -> claim(customer, bookingId, idempotencyKey, hash, reason));
    }

    private OrderService.Reply claim(UUID customer, String bookingId, String key, String hash, String reason) {
        IdempotencyRecord record = keys.claim(customer, IdempotencyRepository.CANCEL_BOOKING, key, hash,
                Instant.now().plus(properties.idempotencyRetention()));
        if (!record.requestHash().equals(hash)) {
            throw new BookingException(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT",
                    "This Idempotency-Key was already used for another request.");
        }
        if (record.responseStatus() != null) {
            return new OrderService.Reply(record.responseStatus(), record.responseBody());
        }
        PaidOrder order = orders.lockByReservation(customer, bookingId).orElse(null);
        if (order == null) {
            return store(customer, key, null, error(notFound()));
        }
        if (order.status() != OrderStatus.BOOKING_ACCEPTED || !CANCELLABLE.contains(order.reservationStatus())) {
            return store(customer, key, order.orderId(), error(new BookingException(HttpStatus.CONFLICT,
                    "BOOKING_NOT_CANCELLABLE", "This booking can no longer be cancelled here.")));
        }
        Cancellation open = cancellations.lockOpen(order.orderId()).orElse(null);
        UUID cancellationId = open != null ? open.cancellationId() : UUID.randomUUID();
        if (open == null) {
            cancellations.insert(cancellationId, order.orderId(), bookingId, customer, reason);
            if (order.shared()) {
                pms.cancel(order, cancellationId);
            } else {
                UUID correlationId = UUID.randomUUID();
                JsonNode payload = codec.toTree(new CancelRequest(cancellationId.toString(), order.platformCode(),
                        bookingId, customer.toString(), reason));
                partnerRequests.insertForCancellation(correlationId, order.orderId(), cancellationId,
                        PP_05.requestTopic(), PP_05.replyTopic(), payload.toString(),
                        Instant.now().plus(properties.cancellation().resendAfter()));
                outbox.enqueue(PP_05.requestTopic(), bookingId,
                        KafkaEnvelope.request(PP_05.requestType(), correlationId.toString(), payload));
            }
            log.info("Cancellation {} of booking {} sent to PP", cancellationId, bookingId);
        }
        OrderService.Reply reply = new OrderService.Reply(HttpStatus.ACCEPTED.value(), write(new Bookings.Envelope<>(
                new CancellationAccepted(bookingId, cancellationId, CancellationRepository.Status.REQUESTED.name(),
                        order.reservationStatus()))));
        return store(customer, key, order.orderId(), reply);
    }

    private OrderService.Reply store(UUID customer, String key, UUID orderId, OrderService.Reply reply) {
        if (orderId != null) {
            keys.attachBooking(customer, IdempotencyRepository.CANCEL_BOOKING, key, orderId);
        }
        keys.storeResponse(customer, IdempotencyRepository.CANCEL_BOOKING, key, reply.status(), reply.body());
        return reply;
    }

    private static BookingException notFound() {
        return new BookingException(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "We couldn't find this booking.");
    }

    // ------------------------------------------------------------------ PP-05 reply

    /** {@code booking.cancel.response}. The caller holds a transaction and deduplicates by messageId. */
    public void onReply(KafkaEnvelope<JsonNode> reply) {
        UUID correlationId = ReservationSnapshots.orderIdOf(reply.correlationId());
        if (correlationId == null) {
            return;
        }
        PartnerRequest seen = partnerRequests.find(correlationId)
                .filter(found -> found.type() == Type.CANCEL_BOOKING && found.cancellationId() != null).orElse(null);
        if (seen == null) {
            return; // not ours
        }
        // Lock order: order, cancellation, request (as HTTP-22 and CP-01 do).
        PaidOrder order = orders.lock(seen.bookingId()).orElseThrow();
        Cancellation cancellation = cancellations.lock(seen.cancellationId()).orElseThrow();
        PartnerRequest request = partnerRequests.lock(correlationId).orElseThrow();
        if (request.status() != Status.SENT) {
            return; // already settled; a late duplicate changes nothing (D1)
        }
        if (cancellation.status() != CancellationRepository.Status.REQUESTED) {
            partnerRequests.finish(correlationId, Status.REPLIED, request.attemptCount(), cancellation.status().name());
            return;
        }
        JsonNode payload = reply.payload();
        JsonNode error = payload == null ? null : payload.get("error");
        if (error != null && !error.isNull()) {
            String code = error.path("code").asText("PARTNER_ERROR");
            if (REFUSALS.contains(code)) {
                cancellations.settleOpen(order.orderId(), CancellationRepository.Status.REFUSED, code);
                log.info("PP refused cancellation {} of booking {}: {}", cancellation.cancellationId(),
                        cancellation.bookingId(), code);
            } else if (error.path("retryable").asBoolean(false) || "TEMPORARILY_UNAVAILABLE".equals(code)) {
                partnerRequests.noteError(correlationId, code); // the resend job asks again
            } else {
                // IDEMPOTENCY_CONFLICT, VALIDATION_ERROR or an unknown code: not a decision. Ask again later with
                // the same cancellationId; a new key could cancel twice.
                log.warn("PP-05 {} answered {}; resent later", cancellation.cancellationId(), code);
                partnerRequests.deferTo(correlationId, Instant.now().plus(later(request.attemptCount())), code);
            }
            return;
        }
        CancelReply data = payload == null || !payload.hasNonNull("data") ? null
                : codec.convert(payload.get("data"), CancelReply.class);
        if (data == null || !cancellation.bookingId().equals(data.bookingId())) {
            partnerRequests.deferTo(correlationId, Instant.now().plus(later(request.attemptCount())), "INVALID_REPLY");
            return;
        }
        snapshots.apply(order, data.asSnapshot(), reply.messageId()); // newer version only; may be older than CP-01
        if ("CANCELLED_BY_CUSTOMER".equals(data.bookingStatus())) {
            cancellations.settleOpen(order.orderId(), CancellationRepository.Status.ACCEPTED, null);
        } else {
            log.warn("PP-05 {} answered status {}; resent later", cancellation.cancellationId(), data.bookingStatus());
            partnerRequests.deferTo(correlationId, Instant.now().plus(later(request.attemptCount())),
                    "UNEXPECTED_STATUS");
        }
    }

    // ------------------------------------------------------------------ resends

    /** Resends overdue PP-05 requests with the same correlationId and payload; never gives up on one. */
    @Scheduled(fixedDelayString = "${cp.booking.cancellation.check-interval:1s}")
    public void resendOverdue() {
        transaction.executeWithoutResult(status -> {
            Instant now = Instant.now();
            List<PartnerRequest> overdue = partnerRequests.lockOverdue(Type.CANCEL_BOOKING, now, 50);
            for (PartnerRequest request : overdue) {
                int attempt = request.attemptCount() + 1;
                JsonNode payload = read(request.payload());
                outbox.enqueue(PP_05.requestTopic(), payload.path("bookingId").asText(), new KafkaEnvelope<>(
                        UUID.randomUUID().toString(), request.correlationId().toString(), PP_05.requestType(), now,
                        attempt, payload));
                Duration wait = attempt < properties.cancellation().maxAttempts()
                        ? properties.cancellation().resendAfter() : later(attempt);
                partnerRequests.resent(request.correlationId(), attempt, now.plus(wait), "NO_REPLY");
            }
        });
    }

    /** Wait before the next round once the D1 sends are used up: doubling from {@code backoff} to the cap. */
    private Duration later(int attempts) {
        BookingProperties.Cancellation policy = properties.cancellation();
        int rounds = Math.max(0, attempts - policy.maxAttempts());
        Duration wait = policy.backoff().multipliedBy(1L << Math.min(rounds, 16));
        return wait.compareTo(policy.maxBackoff()) > 0 ? policy.maxBackoff() : wait;
    }

    private static JsonNode read(String stored) {
        try {
            return EnvelopeCodec.defaultMapper().readTree(stored);
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Stored PP-05 payload is not JSON", invalid);
        }
    }

    private OrderService.Reply error(BookingException error) {
        List<Bookings.FieldError> fields = error.fieldErrors().stream()
                .map(field -> new Bookings.FieldError(field.field(), field.message())).toList();
        return new OrderService.Reply(error.status().value(), write(new Bookings.ErrorEnvelope(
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
