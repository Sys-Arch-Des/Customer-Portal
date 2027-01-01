package vn.rmit.roomscanner.cp.booking.service;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;

import vn.rmit.roomscanner.cp.booking.config.BookingProperties;
import vn.rmit.roomscanner.cp.booking.domain.OrderStatus;
import vn.rmit.roomscanner.cp.booking.dto.PartnerPayloads.CreateBookingRequest;
import vn.rmit.roomscanner.cp.booking.dto.PartnerPayloads.LookupRequest;
import vn.rmit.roomscanner.cp.booking.dto.PartnerPayloads.Money;
import vn.rmit.roomscanner.cp.booking.dto.PartnerPayloads.OrderDecision;
import vn.rmit.roomscanner.cp.booking.dto.PartnerPayloads.Snapshot;
import vn.rmit.roomscanner.cp.booking.repository.PaidOrderRepository;
import vn.rmit.roomscanner.cp.booking.repository.PaidOrderRepository.PaidOrder;
import vn.rmit.roomscanner.cp.booking.repository.PaidOrderRepository.VerifiedPayment;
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
 * M2-30: from the verified winning payment to PP's decision (contract §8.5–§8.7, PP v0.6 §4.5–§4.8).
 *
 * <ol>
 * <li>Payment's {@code payment.attempt.succeeded} moves a payable order to {@code BOOKING_SUBMISSION_PENDING} and
 * queues one PP-04 (CP-MONEY-M01: "a booking order is sent only after a successful payment"). Its
 * {@code paymentStatus} is {@code SUCCEEDED} (pay-now) or {@code CAPTURED_HELD} (escrow, M2-41) and is sent
 * unchanged as PP-04 {@code paymentStatus} (contract §8.5 R7, CP-MONEY-U04).</li>
 * <li>The submitter reads the customer's email from Identity, then sends PP-04 through the outbox. It is resent
 * with the same correlationId and {@code idempotencyKey} (D1: 1 + 3, 5 s each).</li>
 * <li>{@code ACCEPTED} adopts the reservation. A stored rejection starts one refund unless capture ownership
 * is disputed. An envelope error or exhausted resends trigger {@code RECONCILIATION_REQUIRED} and PP-06b
 * with backoff. {@code UNKNOWN} resends the same PP-04. Neither a timeout nor {@code UNKNOWN} triggers
 * a refund (§8.6, §8.7).</li>
 * </ol>
 */
@Service
public class PaidBookingService {

    private static final Logger log = LoggerFactory.getLogger(PaidBookingService.class);
    private static final KafkaOperation PP_04 = KafkaOperations.PP_04_CREATE_BOOKING;
    private static final KafkaOperation PP_06B = KafkaOperations.PP_06B_LOOKUP_ORDER;
    /** Payment statuses of a verified winner: pay-now and escrow (M2-41, contract §1.4 and §8.5 R7). */
    static final Set<String> PAID_STATUSES = Set.of("SUCCEEDED", "CAPTURED_HELD");
    /** PP's stored PP-04 decision codes (PP v0.6 §4.5). Anything else is not a decision. */
    static final Set<String> REJECTIONS = Set.of("QUOTE_NOT_FOUND", "QUOTE_EXPIRED", "QUOTE_MISMATCH",
            "QUOTE_ALREADY_USED", "PAYMENT_MISMATCH", "CAPTURE_ALREADY_USED", "ROOM_NOT_FOUND");

    private final PaidOrderRepository orders;
    private final PartnerRequestRepository partnerRequests;
    private final ReservationSnapshots snapshots;
    private final CustomerContacts contacts;
    private final OutboxWriter outbox;
    private final EnvelopeCodec codec;
    private final TransactionTemplate transaction;
    private final BookingProperties properties;

    public PaidBookingService(PaidOrderRepository orders, PartnerRequestRepository partnerRequests,
                              ReservationSnapshots snapshots, CustomerContacts contacts, OutboxWriter outbox,
                              EnvelopeCodec codec, TransactionTemplate transaction, BookingProperties properties) {
        this.orders = orders;
        this.partnerRequests = partnerRequests;
        this.snapshots = snapshots;
        this.contacts = contacts;
        this.outbox = outbox;
        this.codec = codec;
        this.transaction = transaction;
        this.properties = properties;
    }

    /** Payment's verified winner (CP-internal event, M2-19). The caller holds a transaction and deduplicates. */
    public void onPaymentSucceeded(PaymentSucceeded event, String messageId) {
        if (!"BOOKING".equals(event.purpose())) {
            return; // Premium membership purchases belong to M2-35
        }
        PaidOrder order = orders.lock(event.purposeRefId()).orElse(null);
        if (order == null) {
            log.error("Payment {} won for unknown order {}", event.paymentId(), event.purposeRefId());
            return;
        }
        String problem = mismatch(order, event);
        if (problem != null) {
            // Payment priced the attempt from this order; a mismatch is a defect, never a booking.
            log.error("Payment {} does not match order {}: {}", event.paymentId(), order.orderId(), problem);
            return;
        }
        if (order.status() != OrderStatus.PAYMENT_PENDING || order.closedAt() != null) {
            if (order.paymentId() == null || !order.paymentId().equals(event.paymentId())) {
                // Payment publishes one winner per order and refunds later successes itself (M2-31); a closed
                // order never had a PayPal order. Reaching this is a defect, kept visible.
                log.warn("Payment {} for order {} in {} is not handled by M2-30", event.paymentId(),
                        order.orderId(), order.status());
            }
            return;
        }
        Money gateway = event.gatewayAmount() != null ? event.gatewayAmount() : event.amount();
        orders.verifyPayment(order.orderId(), new VerifiedPayment(event.paymentId(), event.captureReference(),
                event.merchantReference() != null ? event.merchantReference() : order.orderId().toString(),
                gateway.amount(), gateway.currency(), event.paidAt() != null ? event.paidAt() : Instant.now(),
                event.fxRate(), event.fxQuoteId(), event.paymentStatus()), messageId);
        orders.move(order.orderId(), OrderStatus.PAYMENT_VERIFIED, OrderStatus.BOOKING_SUBMISSION_PENDING,
                "PP-04 queued", null);
        partnerRequests.insertForOrder(UUID.randomUUID(), Type.CREATE_BOOKING, order.orderId(),
                order.quoteRequestId(), PP_04.requestTopic(), PP_04.replyTopic(), "{}", Status.PENDING, 0,
                Instant.now());
    }

    private static String mismatch(PaidOrder order, PaymentSucceeded event) {
        if (!order.customerId().equals(event.customerId())) {
            return "customerId";
        }
        if (event.paymentStatus() == null || !PAID_STATUSES.contains(event.paymentStatus())
                || event.captureReference() == null) {
            return "paymentStatus or captureReference";
        }
        if (!order.paymentProvider().equals(event.paymentProvider())) {
            return "paymentProvider";
        }
        if (event.amount() == null || event.amount().amount() == null
                || event.amount().amount() != order.totalMinor() || !order.currency().equals(event.amount().currency())) {
            return "amount";
        }
        return null;
    }

    // ------------------------------------------------------------------ PP-04 submission

    /**
     * Fills and sends queued PP-04s. Identity is asked outside any lock; a missing email waits and retries. The batch
     * stops at the first unavailable answer, so a hanging Identity costs one read timeout per run, not one per order.
     */
    @Scheduled(fixedDelayString = "${cp.booking.submission.check-interval:1s}")
    public void submitDue() {
        for (UUID correlationId : partnerRequests.duePending(Type.CREATE_BOOKING, Instant.now(), 20)) {
            PartnerRequest queued = transaction.execute(status -> partnerRequests.lock(correlationId).orElse(null));
            if (queued == null || queued.status() != Status.PENDING) {
                continue;
            }
            PaidOrder order = transaction.execute(status -> orders.lock(queued.bookingId()).orElseThrow());
            String email;
            try {
                email = contacts.emailOf(order.customerId());
            } catch (CustomerContacts.ContactUnavailable unavailable) {
                log.warn("PP-04 for order {} waits for Identity: {}", order.orderId(), unavailable.getMessage());
                transaction.executeWithoutResult(status -> partnerRequests.retryPendingAt(correlationId,
                        Instant.now().plus(properties.submission().identityRetry()), "IDENTITY_UNAVAILABLE"));
                return;
            }
            transaction.executeWithoutResult(status -> {
                PartnerRequest request = partnerRequests.lock(correlationId).orElseThrow();
                if (request.status() != Status.PENDING) {
                    return; // another instance sent it meanwhile
                }
                JsonNode payload = codec.toTree(createRequest(order, email));
                partnerRequests.markSent(correlationId, payload.toString(),
                        Instant.now().plus(properties.submission().resendAfter()));
                outbox.enqueue(PP_04.requestTopic(), order.orderId().toString(),
                        KafkaEnvelope.request(PP_04.requestType(), correlationId.toString(), payload));
            });
        }
    }

    private CreateBookingRequest createRequest(PaidOrder order, String email) {
        Money total = new Money(order.totalMinor(), order.currency());
        Money gateway = new Money(order.gatewayAmountMinor() != null ? order.gatewayAmountMinor() : order.totalMinor(),
                order.gatewayCurrency() != null ? order.gatewayCurrency() : order.currency());
        String orderId = order.orderId().toString();
        // customerName is null: CP collects no display name (PP v0.6 §4.5 allows it). baseAmount is the quoted total.
        // paymentStatus is Payment's: CAPTURED_HELD for escrow (R7); orders verified before M2-41 were pay-now.
        String paymentStatus = order.paymentStatus() != null ? order.paymentStatus() : "SUCCEEDED";
        return new CreateBookingRequest(orderId, order.quoteId(), order.quoteRequestId().toString(),
                order.customerId().toString(), null, email, order.platformCode(), order.providerId(), order.branchId(),
                order.roomId(), order.membership(), order.checkIn(), order.checkOut(), order.quantity(), order.adults(),
                order.children(), total, order.paymentProvider(), order.paymentId().toString(), paymentStatus,
                order.captureReference(), order.merchantReference(), total, gateway, order.fxQuoteId(), order.fxRate(),
                order.paidAt(),
                "booking-" + orderId + "-v1");
    }

    /** Resends overdue PP-04 and PP-06b requests with the same correlationId and payload, then gives up on them. */
    @Scheduled(fixedDelayString = "${cp.booking.submission.check-interval:1s}")
    public void resendOverdue() {
        for (Type type : List.of(Type.CREATE_BOOKING, Type.LOOKUP_BOOKING)) {
            KafkaOperation operation = type == Type.CREATE_BOOKING ? PP_04 : PP_06B;
            transaction.executeWithoutResult(status -> {
                Instant now = Instant.now();
                for (PartnerRequest request : partnerRequests.lockOverdue(type, now, 50)) {
                    if (request.attemptCount() >= properties.submission().maxAttempts()) {
                        partnerRequests.finish(request.correlationId(), Status.FAILED, request.attemptCount(),
                                "NO_REPLY");
                        noDecision(request.bookingId(), "No " + operation.id() + " reply after "
                                + request.attemptCount() + " sends");
                        continue;
                    }
                    int attempt = request.attemptCount() + 1;
                    JsonNode payload = read(request.payload());
                    outbox.enqueue(operation.requestTopic(), request.bookingId().toString(), new KafkaEnvelope<>(
                            UUID.randomUUID().toString(), request.correlationId().toString(), operation.requestType(),
                            now, attempt, payload));
                    partnerRequests.resent(request.correlationId(), attempt,
                            now.plus(properties.submission().resendAfter()), "NO_REPLY");
                }
            });
        }
    }

    /** No definitive PP-04 answer: the order is reconciled through PP-06b (contract §8.6). Never refunds. */
    private void noDecision(UUID orderId, String reason) {
        PaidOrder order = orders.lock(orderId).orElseThrow();
        if (order.status() == OrderStatus.BOOKING_SUBMISSION_PENDING) {
            orders.move(orderId, OrderStatus.BOOKING_SUBMISSION_PENDING, OrderStatus.RECONCILIATION_REQUIRED, reason,
                    null);
            orders.scheduleReconcile(orderId, Instant.now());
        } else if (order.status() == OrderStatus.RECONCILIATION_REQUIRED) {
            orders.scheduleReconcile(orderId, Instant.now().plus(backoff(order.reconcileAttempts())));
        }
    }

    // ------------------------------------------------------------------ PP-06b reconciliation

    @Scheduled(fixedDelayString = "${cp.booking.submission.check-interval:1s}")
    public void reconcileDue() {
        transaction.executeWithoutResult(status -> {
            Instant now = Instant.now();
            for (UUID orderId : orders.lockDueReconciliations(now, 20)) {
                if (partnerRequests.hasOpenForOrder(orderId)) {
                    // A PP-04 or PP-06b is still waiting for its reply; look again after it times out.
                    orders.scheduleReconcile(orderId, now.plus(properties.submission().resendAfter()));
                    continue;
                }
                PaidOrder order = orders.lock(orderId).orElseThrow();
                UUID correlationId = UUID.randomUUID();
                JsonNode payload = codec.toTree(new LookupRequest(order.platformCode(), order.customerId().toString(),
                        orderId.toString()));
                partnerRequests.insertForOrder(correlationId, Type.LOOKUP_BOOKING, orderId, order.quoteRequestId(),
                        PP_06B.requestTopic(), PP_06B.replyTopic(), payload.toString(), Status.SENT, 1,
                        now.plus(properties.submission().resendAfter()));
                outbox.enqueue(PP_06B.requestTopic(), orderId.toString(),
                        KafkaEnvelope.request(PP_06B.requestType(), correlationId.toString(), payload));
                orders.reconcileAsked(orderId, now.plus(backoff(order.reconcileAttempts())));
            }
        });
    }

    private Duration backoff(int attempts) {
        Duration first = properties.submission().reconcileBackoff();
        Duration max = properties.submission().reconcileMax();
        Duration wait = first.multipliedBy(1L << Math.min(attempts, 16));
        return wait.compareTo(max) > 0 ? max : wait;
    }

    // ------------------------------------------------------------------ replies

    /** {@code booking.create.response} or {@code booking.lookup.response}. The caller holds a transaction. */
    public void onReply(KafkaEnvelope<JsonNode> reply) {
        UUID correlationId = ReservationSnapshots.orderIdOf(reply.correlationId());
        if (correlationId == null) {
            return;
        }
        PartnerRequest request = partnerRequests.lock(correlationId)
                .filter(found -> found.type() == Type.CREATE_BOOKING || found.type() == Type.LOOKUP_BOOKING)
                .orElse(null);
        if (request == null || request.status() != Status.SENT) {
            return; // not ours, already settled, or superseded by a decision
        }
        PaidOrder order = orders.lock(request.bookingId()).orElseThrow();
        JsonNode payload = reply.payload();
        JsonNode error = payload == null ? null : payload.get("error");
        if (error != null && !error.isNull()) {
            String code = error.path("code").asText("PARTNER_ERROR");
            if (error.path("retryable").asBoolean(false) || "TEMPORARILY_UNAVAILABLE".equals(code)) {
                partnerRequests.noteError(correlationId, code); // the resend job asks again
                return;
            }
            // VALIDATION_ERROR, IDEMPOTENCY_CONFLICT or an unknown code: not a decision (PP v0.6 §4.5).
            partnerRequests.finish(correlationId, Status.FAILED, request.attemptCount(), code);
            log.warn("{} for order {} answered {}; reconciling", request.type(), order.orderId(), code);
            noDecision(order.orderId(), request.type() + " answered " + code);
            return;
        }
        OrderDecision decision = payload == null || !payload.hasNonNull("data") ? null
                : codec.convert(payload.get("data"), OrderDecision.class);
        if (decision == null || !order.orderId().toString().equals(decision.orderId())) {
            partnerRequests.finish(correlationId, Status.FAILED, request.attemptCount(), "INVALID_REPLY");
            noDecision(order.orderId(), "Unusable " + request.type() + " reply");
            return;
        }
        partnerRequests.finish(correlationId, Status.REPLIED, request.attemptCount(), null);
        switch (decision.orderDecision() == null ? "" : decision.orderDecision()) {
            case "ACCEPTED" -> {
                Snapshot snapshot = request.type() == Type.LOOKUP_BOOKING ? decision.booking() : asSnapshot(decision);
                if (snapshot == null || snapshot.bookingId() == null
                        || (decision.bookingId() != null && !decision.bookingId().equals(snapshot.bookingId()))) {
                    noDecision(order.orderId(), "ACCEPTED without a usable booking");
                    return;
                }
                if (snapshot.reservationVersion() != null && snapshot.reservationVersion() <= order.reservationVersion()
                        && order.status() == OrderStatus.BOOKING_ACCEPTED) {
                    return; // CP-01 already brought a newer state
                }
                if (!snapshots.apply(order, snapshot, reply.messageId())) {
                    noDecision(order.orderId(), "ACCEPTED snapshot did not match the order");
                }
            }
            case "REJECTED" -> {
                String code = decision.error() == null ? null : decision.error().code();
                if (code == null || !REJECTIONS.contains(code)) {
                    noDecision(order.orderId(), "REJECTED with code " + code + ", which is not a decision");
                    return;
                }
                reject(order, code);
            }
            case "UNKNOWN" -> {
                // PP has no decision visible yet: resend the same PP-04 (it replays a stored decision) and look
                // up again later. Never refund (§8.7).
                if (request.type() == Type.LOOKUP_BOOKING) {
                    resendCreate(order);
                } else {
                    // PP v0.6 §4.5 defines no UNKNOWN for PP-04; reconcile by PP-06b rather than wait forever.
                    noDecision(order.orderId(), "PP-04 answered UNKNOWN");
                }
            }
            default -> noDecision(order.orderId(), "Unknown orderDecision " + decision.orderDecision());
        }
    }

    private static Snapshot asSnapshot(OrderDecision decision) {
        return new Snapshot(decision.bookingId(), decision.orderId(), null, decision.platformId(),
                decision.providerId(), null, decision.branchId(), null, decision.reservationVersion(), null,
                decision.bookingStatus(), decision.reviewEligibleFrom(), decision.reviewEligibilityStatus(),
                decision.propertyTimeZone(), null, decision.payment());
    }

    private void reject(PaidOrder order, String code) {
        if (order.status() != OrderStatus.BOOKING_SUBMISSION_PENDING
                && order.status() != OrderStatus.RECONCILIATION_REQUIRED) {
            return; // already decided
        }
        orders.move(order.orderId(), order.status(), OrderStatus.BOOKING_REJECTED, "PP rejected the order: " + code,
                null);
        partnerRequests.finishOpenForOrder(order.orderId(), "REJECTED");
        if ("CAPTURE_ALREADY_USED".equals(code)) {
            // PP may already have applied this capture to another accepted booking (§8.6).
            orders.flagCaptureConflict(order.orderId());
            log.error("Manual reconciliation required for order {} and payment {}: CAPTURE_ALREADY_USED",
                    order.orderId(), order.paymentId());
            return;
        }
        orders.startCompensation(order.orderId(), code, "refund-" + order.orderId() + "-v1");
        log.info("Order {} rejected by PP ({}); one refund queued", order.orderId(), code);
    }

    private void resendCreate(PaidOrder order) {
        if (order.status() != OrderStatus.RECONCILIATION_REQUIRED || partnerRequests.hasOpenForOrder(order.orderId())) {
            return;
        }
        partnerRequests.lastCreatePayload(order.orderId()).ifPresent(stored -> {
            UUID correlationId = UUID.randomUUID();
            JsonNode payload = read(stored);
            partnerRequests.insertForOrder(correlationId, Type.CREATE_BOOKING, order.orderId(), order.quoteRequestId(),
                    PP_04.requestTopic(), PP_04.replyTopic(), stored, Status.SENT, 1,
                    Instant.now().plus(properties.submission().resendAfter()));
            outbox.enqueue(PP_04.requestTopic(), order.orderId().toString(),
                    KafkaEnvelope.request(PP_04.requestType(), correlationId.toString(), payload));
        });
    }

    private static JsonNode read(String json) {
        try {
            return EnvelopeCodec.defaultMapper().readTree(json);
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Stored partner payload is not JSON", invalid);
        }
    }

    /** Payload of {@code payment.attempt.succeeded} (Payment {@code PaymentEvents.Succeeded}). */
    public record PaymentSucceeded(UUID paymentId, String purpose, UUID purposeRefId, UUID customerId,
                                   String paymentProvider, String paymentStatus, Money amount, Money gatewayAmount,
                                   String captureReference, String merchantReference, Instant paidAt,
                                   BigDecimal fxRate, String fxQuoteId) {
    }
}
