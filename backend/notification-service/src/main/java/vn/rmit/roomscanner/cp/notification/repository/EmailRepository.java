package vn.rmit.roomscanner.cp.notification.repository;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

//The email side of {@code notification}: a queue of rows with status PENDING.
@Repository
public class EmailRepository {
    // {@code attempt} counts from 1 and includes the attempt this claim is for.
    public record DueEmail(UUID id, UUID customerId, Map<String, String> values, int attempt, String subjectTemplate,
                           String bodyTemplate) {
    }

    private final JdbcClient db;
    private final ObjectMapper json;

    public EmailRepository(JdbcClient db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    /* Takes the email that has been due longest. Other workers skip it for {@code lease}; if this worker stops
     * before it records a result, the email is due again after that.
     */
    public Optional<DueEmail> claim(Duration lease) {
        return db.sql("""
                UPDATE notification n
                SET attempt_count = n.attempt_count + 1, next_attempt_at = now() + make_interval(secs => :lease)
                FROM notification_template t
                WHERE t.template_code = n.template_code AND n.notification_id = (
                    SELECT notification_id FROM notification
                    WHERE channel = 'EMAIL' AND status = 'PENDING' AND next_attempt_at <= now()
                    ORDER BY next_attempt_at LIMIT 1 FOR UPDATE SKIP LOCKED)
                RETURNING n.notification_id, n.customer_id, n.payload::text AS payload, n.attempt_count,
                          t.subject_template, t.body_template
                """)
                .param("lease", lease.toSeconds())
                .query((rs, row) -> new DueEmail(rs.getObject("notification_id", UUID.class),
                        rs.getObject("customer_id", UUID.class), values(rs.getString("payload")), rs.getInt("attempt_count"),
                        rs.getString("subject_template"), rs.getString("body_template")))
                .optional();
    }

    // Also after a cancellation withdrew the row during the send: the provider has accepted the email by now.
    public void sent(UUID id) {
        db.sql("""
                UPDATE notification SET status = 'SENT', sent_at = now(), next_attempt_at = NULL, failure_reason = NULL
                WHERE notification_id = :id AND status <> 'SENT'
                """).param("id", id).update();
    }

    public void retryAfter(UUID id, Duration delay, String reason) {
        db.sql("""
                UPDATE notification SET next_attempt_at = now() + make_interval(secs => :delay), failure_reason = :reason
                WHERE notification_id = :id AND status = 'PENDING'
                """).param("delay", delay.toMillis() / 1000.0).param("reason", reason).param("id", id).update();
    }

    public void failed(UUID id, String reason) {
        db.sql("""
                UPDATE notification SET status = 'FAILED', next_attempt_at = NULL, failure_reason = :reason
                WHERE notification_id = :id AND status = 'PENDING'
                """).param("reason", reason).param("id", id).update();
    }

    private Map<String, String> values(String payload) {
        try {
            return json.readValue(payload, new TypeReference<Map<String, String>>() { });
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Stored notification values are not readable", e);
        }
    }
}
