package vn.rmit.roomscanner.cp.booking.repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** {@code partner_request}: every logical request CP sends to PP and how it ended. */
@Repository
public class PartnerRequestRepository {

    public enum Type { QUOTE_AND_HOLD, RELEASE_HOLD, CREATE_BOOKING, LOOKUP_BOOKING, CANCEL_BOOKING }

    public enum Status { PENDING, SENT, REPLIED, FAILED }

    /** {@code bookingId} is the CP order; {@code cancellationId} is set for PP-05 only. */
    public record PartnerRequest(UUID correlationId, Type type, UUID quoteRequestId, UUID bookingId,
                                 String requestTopic, String payload, Status status, int attemptCount,
                                 UUID cancellationId) {
    }

    private final JdbcClient db;

    public PartnerRequestRepository(JdbcClient db) {
        this.db = db;
    }

    public void insert(UUID correlationId, Type type, UUID quoteRequestId, String requestTopic, String replyTopic,
                       String payload, Status status, int attemptCount, Instant nextRetryAt) {
        db.sql("""
                INSERT INTO partner_request (correlation_id, request_type, quote_request_id, request_topic,
                    reply_topic, payload, status, attempt_count, next_retry_at)
                VALUES (?, ?, ?, ?, ?, CAST(? AS jsonb), ?, ?, ?)
                """).params(correlationId, type.name(), quoteRequestId, requestTopic, replyTopic, payload,
                        status.name(), attemptCount, utc(nextRetryAt))
                .update();
    }

    /** A request about an order (PP-04, PP-06b). {@code status} PENDING waits for the submitter to fill the payload. */
    public void insertForOrder(UUID correlationId, Type type, UUID orderId, UUID quoteRequestId, String requestTopic,
                               String replyTopic, String payload, Status status, int attemptCount, Instant nextRetryAt) {
        db.sql("""
                INSERT INTO partner_request (correlation_id, request_type, quote_request_id, booking_id, request_topic,
                    reply_topic, payload, status, attempt_count, next_retry_at)
                VALUES (?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?, ?, ?)
                """).params(correlationId, type.name(), quoteRequestId, orderId, requestTopic, replyTopic, payload,
                        status.name(), attemptCount, utc(nextRetryAt))
                .update();
    }

    /** A PP-05 request, sent at once through the outbox by the caller (attempt 1). */
    public void insertForCancellation(UUID correlationId, UUID orderId, UUID cancellationId, String requestTopic,
                                      String replyTopic, String payload, Instant nextRetryAt) {
        db.sql("""
                INSERT INTO partner_request (correlation_id, request_type, booking_id, cancellation_id, request_topic,
                    reply_topic, payload, status, attempt_count, next_retry_at)
                VALUES (?, 'CANCEL_BOOKING', ?, ?, ?, ?, CAST(? AS jsonb), 'SENT', 1, ?)
                """).params(correlationId, orderId, cancellationId, requestTopic, replyTopic, payload,
                        utc(nextRetryAt)).update();
    }

    /** Reads a request without locking it, to find which order to lock first. */
    public Optional<PartnerRequest> find(UUID correlationId) {
        return db.sql("""
                SELECT correlation_id, request_type, quote_request_id, booking_id, request_topic, payload::text AS payload,
                    status, attempt_count, cancellation_id FROM partner_request WHERE correlation_id = ?
                """).param(correlationId).query((rs, row) -> map(rs)).optional();
    }

    /** Keeps a SENT request open but asks again only at {@code nextRetryAt} (PP answered with a non-decision). */
    public void deferTo(UUID correlationId, Instant nextRetryAt, String error) {
        db.sql("UPDATE partner_request SET next_retry_at = ?, last_error = ? WHERE correlation_id = ? AND status = 'SENT'")
                .params(utc(nextRetryAt), error, correlationId).update();
    }

    /** PENDING PP-04 requests that are due, oldest first (not locked: the submitter locks each one). */
    public List<UUID> duePending(Type type, Instant now, int limit) {
        return db.sql("""
                SELECT correlation_id FROM partner_request
                WHERE status = 'PENDING' AND request_type = ? AND next_retry_at <= ? ORDER BY next_retry_at LIMIT ?
                """).params(type.name(), utc(now), limit).query(UUID.class).list();
    }

    /** The PENDING request becomes SENT with its final payload. */
    public void markSent(UUID correlationId, String payload, Instant nextRetryAt) {
        db.sql("""
                UPDATE partner_request SET status = 'SENT', payload = CAST(? AS jsonb), attempt_count = 1,
                    next_retry_at = ?, last_error = NULL
                WHERE correlation_id = ? AND status = 'PENDING'
                """).params(payload, utc(nextRetryAt), correlationId).update();
    }

    public void retryPendingAt(UUID correlationId, Instant nextRetryAt, String error) {
        db.sql("UPDATE partner_request SET next_retry_at = ?, last_error = ? WHERE correlation_id = ? AND status = 'PENDING'")
                .params(utc(nextRetryAt), error, correlationId).update();
    }

    /** Whether the order has a PP-04 or PP-06b request that is still open. */
    public boolean hasOpenForOrder(UUID orderId) {
        return db.sql("""
                SELECT count(*) FROM partner_request
                WHERE booking_id = ? AND status IN ('PENDING', 'SENT')
                    AND request_type IN ('CREATE_BOOKING', 'LOOKUP_BOOKING')
                """).param(orderId).query(Integer.class).single() > 0;
    }

    /** The newest sent PP-04 payload of the order, resent unchanged with the same idempotencyKey. */
    public Optional<String> lastCreatePayload(UUID orderId) {
        return db.sql("""
                SELECT payload::text FROM partner_request
                WHERE booking_id = ? AND request_type = 'CREATE_BOOKING' AND status <> 'PENDING'
                ORDER BY created_at DESC LIMIT 1
                """).param(orderId).query(String.class).optional();
    }

    /** Closes every open PP-04 and PP-06b request of an order once its decision is known. */
    public void finishOpenForOrder(UUID orderId, String reason) {
        db.sql("""
                UPDATE partner_request SET status = 'REPLIED', last_error = ?, next_retry_at = NULL,
                    replied_at = now()
                WHERE booking_id = ? AND status IN ('PENDING', 'SENT')
                    AND request_type IN ('CREATE_BOOKING', 'LOOKUP_BOOKING')
                """).params(reason, orderId).update();
    }

    /** Final state of a request; {@code error} is the PP error code or a local reason such as NO_REPLY. */
    public void finish(UUID correlationId, Status status, int attemptCount, String error) {
        db.sql("""
                UPDATE partner_request SET status = ?, attempt_count = GREATEST(attempt_count, ?), last_error = ?,
                    next_retry_at = NULL, replied_at = CASE WHEN ? = 'REPLIED' THEN now() ELSE replied_at END
                WHERE correlation_id = ?
                """).params(status.name(), attemptCount, error, status.name(), correlationId).update();
    }

    public Optional<PartnerRequest> lock(UUID correlationId) {
        return db.sql("""
                SELECT correlation_id, request_type, quote_request_id, booking_id, request_topic, payload::text AS payload,
                    status, attempt_count, cancellation_id FROM partner_request WHERE correlation_id = ? FOR UPDATE
                """).param(correlationId).query((rs, row) -> map(rs)).optional();
    }

    /** SENT requests of {@code type} whose reply is overdue, locked so only one instance resends each. */
    public List<PartnerRequest> lockOverdue(Type type, Instant now, int limit) {
        return db.sql("""
                SELECT correlation_id, request_type, quote_request_id, booking_id, request_topic, payload::text AS payload,
                    status, attempt_count, cancellation_id FROM partner_request
                WHERE status = 'SENT' AND request_type = ? AND next_retry_at <= ?
                ORDER BY next_retry_at LIMIT ? FOR UPDATE SKIP LOCKED
                """).params(type.name(), utc(now), limit).query((rs, row) -> map(rs)).list();
    }

    public void resent(UUID correlationId, int attemptCount, Instant nextRetryAt, String lastError) {
        db.sql("UPDATE partner_request SET attempt_count = ?, next_retry_at = ?, last_error = ? WHERE correlation_id = ?")
                .params(attemptCount, utc(nextRetryAt), lastError, correlationId).update();
    }

    /** Keeps a SENT release for the resend job after a retryable PP error. */
    public void noteError(UUID correlationId, String error) {
        db.sql("UPDATE partner_request SET last_error = ? WHERE correlation_id = ?").params(error, correlationId)
                .update();
    }

    private static PartnerRequest map(java.sql.ResultSet rs) throws java.sql.SQLException {
        Type type = Type.valueOf(rs.getString("request_type"));
        return new PartnerRequest(rs.getObject("correlation_id", UUID.class), type,
                rs.getObject("quote_request_id", UUID.class), rs.getObject("booking_id", UUID.class),
                rs.getString("request_topic"), rs.getString("payload"), Status.valueOf(rs.getString("status")),
                rs.getInt("attempt_count"), rs.getObject("cancellation_id", UUID.class));
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
