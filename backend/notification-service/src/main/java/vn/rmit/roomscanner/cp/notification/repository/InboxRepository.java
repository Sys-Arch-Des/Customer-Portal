package vn.rmit.roomscanner.cp.notification.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import vn.rmit.roomscanner.cp.notification.domain.InboxCursor;
import vn.rmit.roomscanner.cp.notification.dto.EventSuggestions;

@Repository
public class InboxRepository {
    private static final String COLUMNS = """
            n.notification_id, n.template_code, n.source_type, n.source_id, n.payload::text AS payload,
            n.details::text AS details,
            n.created_at, n.read_at, t.subject_template, t.body_template
            """;

    public record Entry(UUID id, String templateCode, String sourceType, String sourceId, Map<String, String> values,
                        Instant createdAt, boolean read, String titleTemplate, String messageTemplate,
                        EventSuggestions suggestions) {
    }

    private final JdbcClient db;
    private final ObjectMapper json;

    public InboxRepository(JdbcClient db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    // Newest first. {@code after} is null for the first page.
    public List<Entry> page(UUID customerId, InboxCursor after, int limit) {
        String older = after == null ? "" : "AND (n.created_at, n.notification_id) < (:createdAt, :id)";
        var query = db.sql("SELECT " + COLUMNS + """
                FROM notification n JOIN notification_template t ON t.template_code = n.template_code
                WHERE n.customer_id = :customerId AND n.channel = 'IN_APP'
                """ + older + """

                ORDER BY n.created_at DESC, n.notification_id DESC LIMIT :limit
                """)
                .param("customerId", customerId)
                .param("limit", limit);
        if (after != null) {
            query = query.param("createdAt", OffsetDateTime.ofInstant(after.createdAt(), ZoneOffset.UTC))
                    .param("id", after.notificationId());
        }
        return query.query((rs, row) -> entry(rs)).list();
    }

    public Optional<Entry> find(UUID customerId, UUID notificationId) {
        return db.sql("SELECT " + COLUMNS + """
                FROM notification n JOIN notification_template t ON t.template_code = n.template_code
                WHERE n.notification_id = :id AND n.customer_id = :customerId AND n.channel = 'IN_APP'
                """)
                .param("id", notificationId)
                .param("customerId", customerId)
                .query((rs, row) -> entry(rs)).optional();
    }
    
    // Keeps the first read time. Empty when this customer has no such notification.
    public Optional<Entry> markRead(UUID customerId, UUID notificationId) {
        return db.sql("""
                UPDATE notification n SET read_at = COALESCE(n.read_at, now())
                FROM notification_template t
                WHERE t.template_code = n.template_code AND n.notification_id = :id
                  AND n.customer_id = :customerId AND n.channel = 'IN_APP'
                RETURNING
                """ + COLUMNS)
                .param("id", notificationId)
                .param("customerId", customerId)
                .query((rs, row) -> entry(rs)).optional();
    }

    private Entry entry(ResultSet rs) throws SQLException {
        return new Entry(rs.getObject("notification_id", UUID.class), rs.getString("template_code"),
                rs.getString("source_type"), rs.getString("source_id"), values(rs.getString("payload")),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(), rs.getObject("read_at") != null,
                rs.getString("subject_template"), rs.getString("body_template"), suggestions(rs.getString("details")));
    }

    private EventSuggestions suggestions(String details) {
        try {
            return details == null ? EventSuggestions.NONE : json.readValue(details, EventSuggestions.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Stored notification details are not readable", e);
        }
    }

    private Map<String, String> values(String payload) {
        try {
            return json.readValue(payload, new TypeReference<Map<String, String>>() { });
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Stored notification values are not readable", e);
        }
    }
}
