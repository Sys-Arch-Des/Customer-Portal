package vn.rmit.roomscanner.cp.notification.repository;

import java.sql.Types;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import vn.rmit.roomscanner.cp.notification.domain.NewNotification;

//{@code notification}: customer notifications of both channels.
@Repository
public class NotificationRepository {
    private final JdbcClient db;
    private final ObjectMapper json;

    public NotificationRepository(JdbcClient db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    public Optional<UUID> insert(NewNotification notification) {
        UUID id = UUID.randomUUID();
        int written = db.sql("""
                INSERT INTO notification (notification_id, customer_id, template_code, channel, source_type, source_id,
                                          payload, details, dedup_key, status, next_attempt_at, sent_at)
                SELECT :id, :customerId, t.template_code, t.channel, :sourceType, :sourceId,
                       CAST(:payload AS jsonb), CAST(:details AS jsonb), :dedupKey,
                       CASE WHEN t.channel = 'EMAIL' THEN 'PENDING' ELSE 'SENT' END,
                       CASE WHEN t.channel = 'EMAIL' THEN now() END,
                       CASE WHEN t.channel = 'IN_APP' THEN now() END
                FROM notification_template t
                WHERE t.template_code = :template AND t.is_enabled
                ON CONFLICT (dedup_key) DO NOTHING
                """)
                .param("id", id)
                .param("customerId", notification.customerId())
                .param("sourceType", notification.sourceType().name())
                .param("sourceId", notification.sourceId())
                .param("payload", toJson(notification.values()))
                .param("details", notification.details() == null ? null : toJson(notification.details()),
                        Types.VARCHAR)
                .param("dedupKey", notification.dedupKey())
                .param("template", notification.template().name())
                .update();
        return written == 1 ? Optional.of(id) : Optional.empty();
    }

    // A confirmation email that has not left yet is no longer true after a cancellation (contract §8.14).
    public void withdrawEmails(String bookingId) {
        db.sql("""
                UPDATE notification SET status = 'FAILED', next_attempt_at = NULL, failure_reason = 'Booking cancelled'
                WHERE source_type = 'BOOKING' AND source_id = :bookingId AND channel = 'EMAIL' AND status = 'PENDING'
                """).param("bookingId", bookingId).update();
    }

    private String toJson(Object values) {
        try {
            return json.writeValueAsString(values);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Notification values cannot be written as JSON", e);
        }
    }
}
