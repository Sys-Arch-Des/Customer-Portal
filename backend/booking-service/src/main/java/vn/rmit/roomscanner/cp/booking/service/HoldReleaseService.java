package vn.rmit.roomscanner.cp.booking.service;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.databind.JsonNode;

import vn.rmit.roomscanner.cp.booking.config.BookingProperties;
import vn.rmit.roomscanner.cp.booking.domain.BookingException;
import vn.rmit.roomscanner.cp.booking.domain.QuoteStatus;
import vn.rmit.roomscanner.cp.booking.dto.Bookings.HoldRelease;
import vn.rmit.roomscanner.cp.booking.dto.PartnerPayloads.ReleaseReply;
import vn.rmit.roomscanner.cp.booking.dto.PartnerPayloads.ReleaseRequest;
import vn.rmit.roomscanner.cp.booking.repository.OrderRepository;
import vn.rmit.roomscanner.cp.booking.repository.PartnerRequestRepository;
import vn.rmit.roomscanner.cp.booking.repository.PartnerRequestRepository.PartnerRequest;
import vn.rmit.roomscanner.cp.booking.repository.PartnerRequestRepository.Status;
import vn.rmit.roomscanner.cp.booking.repository.PartnerRequestRepository.Type;
import vn.rmit.roomscanner.cp.booking.repository.QuoteRepository;
import vn.rmit.roomscanner.cp.booking.repository.QuoteRepository.QuoteRecord;
import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.messaging.KafkaOperation;
import vn.rmit.roomscanner.cp.messaging.KafkaOperations;
import vn.rmit.roomscanner.cp.messaging.outbox.OutboxWriter;

/**
 * PP-10: releases an unused hold early. Sent only after the customer explicitly abandons the quote, or when CP
 * closes a checkout that cannot be paid (contract §8.9). A failed payment attempt never releases the hold.
 *
 * <p>The request and its {@code partner_request} row are written in one transaction with the cp-messaging outbox.
 * Replies arrive on {@code rs.pp.booking.response}; an overdue request is resent with the same correlationId
 * (D1: first send plus three resends).
 */
@Service
public class HoldReleaseService {

    private static final Logger log = LoggerFactory.getLogger(HoldReleaseService.class);
    private static final KafkaOperation PP_10 = KafkaOperations.PP_10_RELEASE_QUOTE;

    public enum Reason { CUSTOMER_ABANDONED, ORDER_CLOSED_NO_PAYMENT, ADMIN_ABORTED }

    private final QuoteRepository quotes;
    private final OrderRepository orders;
    private final PartnerRequestRepository partnerRequests;
    private final OutboxWriter outbox;
    private final EnvelopeCodec codec;
    private final TransactionTemplate transaction;
    private final BookingProperties properties;

    private final PmsBooking pms;

    public HoldReleaseService(QuoteRepository quotes, OrderRepository orders, PartnerRequestRepository partnerRequests,
                              OutboxWriter outbox, EnvelopeCodec codec, TransactionTemplate transaction,
                              BookingProperties properties, PmsBooking pms) {
        this.pms = pms;
        this.quotes = quotes;
        this.orders = orders;
        this.partnerRequests = partnerRequests;
        this.outbox = outbox;
        this.codec = codec;
        this.transaction = transaction;
        this.properties = properties;
    }

    /** The customer abandons a held quote before ordering. Repeating the call returns the current state. */
    public HoldRelease abandon(UUID customer, String quoteId) {
        return transaction.execute(status -> {
            QuoteRecord quote = quotes.lockByQuoteId(quoteId)
                    .filter(found -> found.customerId().equals(customer))
                    .orElseThrow(() -> new BookingException(HttpStatus.NOT_FOUND, "QUOTE_NOT_FOUND",
                            "We couldn't find this quote."));
            if (orders.findByQuoteId(quoteId).filter(order -> !order.closed()).isPresent()) {
                // The customer may still retry the payment (HTTP-30) until PP's expiry releases the hold (D5a).
                throw new BookingException(HttpStatus.CONFLICT, "ORDER_IN_PROGRESS",
                        "Checkout has started for this quote. Check its status in My bookings.");
            }
            if (quote.status() == QuoteStatus.HELD) {
                enqueue(quote, Reason.CUSTOMER_ABANDONED);
                return new HoldRelease(quoteId, QuoteStatus.RELEASE_REQUESTED.name());
            }
            return new HoldRelease(quoteId, quote.status().name());
        });
    }

    /** Queues PP-10 for a held quote inside the caller's transaction. */
    void enqueue(QuoteRecord quote, Reason reason) {
        if ("SHARED_PMS".equals(quote.fulfilmentRoute())) {
            pms.release(quote, reason.name());
            return;
        }
        UUID correlationId = UUID.randomUUID();
        ReleaseRequest payload = new ReleaseRequest(quote.quoteId(), quote.quoteRequestId().toString(),
                quote.customerId().toString(), reason.name(), "cp-release-" + quote.quoteRequestId());
        JsonNode tree = codec.toTree(payload);
        partnerRequests.insert(correlationId, Type.RELEASE_HOLD, quote.quoteRequestId(), PP_10.requestTopic(),
                PP_10.replyTopic(), tree.toString(), Status.SENT, 1,
                Instant.now().plus(properties.release().resendAfter()));
        outbox.enqueue(PP_10.requestTopic(), quote.quoteId(),
                KafkaEnvelope.request(PP_10.requestType(), correlationId.toString(), tree));
        quotes.markStatus(quote.quoteRequestId(), QuoteStatus.RELEASE_REQUESTED, null);
    }

    /** Applies a PP-10 reply once (the caller deduplicates by messageId). */
    public void onReply(KafkaEnvelope<JsonNode> reply) {
        UUID correlationId;
        try {
            correlationId = UUID.fromString(reply.correlationId());
        } catch (IllegalArgumentException | NullPointerException notOurs) {
            return;
        }
        PartnerRequest request = partnerRequests.lock(correlationId)
                .filter(found -> found.type() == Type.RELEASE_HOLD).orElse(null);
        if (request == null || request.status() == Status.REPLIED || request.status() == Status.FAILED) {
            return; // not a release, or already settled
        }
        JsonNode payload = reply.payload();
        JsonNode error = payload == null ? null : payload.get("error");
        if (error != null && !error.isNull()) {
            String code = error.path("code").asText("PARTNER_ERROR");
            if (error.path("retryable").asBoolean(false) || "TEMPORARILY_UNAVAILABLE".equals(code)) {
                partnerRequests.noteError(correlationId, code); // the resend job tries again
                return;
            }
            partnerRequests.finish(correlationId, Status.REPLIED, request.attemptCount(), code);
            if ("QUOTE_NOT_FOUND".equals(code)) {
                quotes.markStatus(request.quoteRequestId(), QuoteStatus.RELEASED, code); // nothing is held at PP
            }
            return;
        }
        ReleaseReply data = payload == null || !payload.hasNonNull("data") ? null
                : codec.convert(payload.get("data"), ReleaseReply.class);
        QuoteStatus next = data == null || data.holdStatus() == null ? null : switch (data.holdStatus()) {
            case "RELEASED" -> QuoteStatus.RELEASED;
            case "EXPIRED" -> QuoteStatus.EXPIRED;
            case "CONVERTED" -> QuoteStatus.CONVERTED;
            default -> null;
        };
        if (next == null) {
            log.warn("Unexpected PP-10 reply for {}: {}", correlationId, payload);
            partnerRequests.finish(correlationId, Status.REPLIED, request.attemptCount(), "UNEXPECTED_REPLY");
            return;
        }
        partnerRequests.finish(correlationId, Status.REPLIED, request.attemptCount(), null);
        quotes.markStatus(request.quoteRequestId(), next, null);
    }

    /** Resends overdue PP-10 requests through the outbox with the same correlationId and payload. */
    @Scheduled(fixedDelayString = "${cp.booking.release.check-interval:2s}")
    public void resendOverdue() {
        transaction.executeWithoutResult(status -> {
            Instant now = Instant.now();
            List<PartnerRequest> overdue = partnerRequests.lockOverdue(Type.RELEASE_HOLD, now, 50);
            for (PartnerRequest request : overdue) {
                if (request.attemptCount() >= properties.release().maxAttempts()) {
                    // PP's expiry job releases the hold at expiresAt even without PP-10.
                    partnerRequests.finish(request.correlationId(), Status.FAILED, request.attemptCount(), "NO_REPLY");
                    continue;
                }
                int attempt = request.attemptCount() + 1;
                JsonNode payload = readStored(request.payload());
                KafkaEnvelope<JsonNode> envelope = new KafkaEnvelope<>(UUID.randomUUID().toString(),
                        request.correlationId().toString(), PP_10.requestType(), now, attempt, payload);
                outbox.enqueue(PP_10.requestTopic(), payload.path("quoteId").asText(), envelope);
                partnerRequests.resent(request.correlationId(), attempt, now.plus(properties.release().resendAfter()),
                        "NO_REPLY");
            }
        });
    }

    private static JsonNode readStored(String json) {
        try {
            return EnvelopeCodec.defaultMapper().readTree(json);
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            throw new IllegalStateException("Stored PP-10 payload is not JSON", invalid);
        }
    }
}
