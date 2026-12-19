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

    public enum Type { QUOTE_AND_HOLD, RELEASE_HOLD }

    public enum Status { PENDING, SENT, REPLIED, FAILED }

    public record PartnerRequest(UUID correlationId, Type type, UUID quoteRequestId, String requestTopic,
                                 String payload, Status status, int attemptCount) {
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
                SELECT correlation_id, request_type, quote_request_id, request_topic, payload::text AS payload,
                    status, attempt_count FROM partner_request WHERE correlation_id = ? FOR UPDATE
                """).param(correlationId).query((rs, row) -> map(rs)).optional();
    }

    /** SENT releases whose reply is overdue, locked so only one instance resends each. */
    public List<PartnerRequest> lockOverdue(Type type, Instant now, int limit) {
        return db.sql("""
                SELECT correlation_id, request_type, quote_request_id, request_topic, payload::text AS payload,
                    status, attempt_count FROM partner_request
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
                rs.getObject("quote_request_id", UUID.class), rs.getString("request_topic"), rs.getString("payload"), Status.valueOf(rs.getString("status")), rs.getInt("attempt_count"));
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
