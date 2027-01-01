package vn.rmit.roomscanner.cp.membership.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import vn.rmit.roomscanner.cp.membership.domain.SuggestionRequest;

// Table suggestion_request and the schedule in event_favorite. Callers hold a transaction.
@Repository
public class SuggestionRepository {
    // A favourite whose suggestions are due and were not requested yet.
    public record DueFavourite(UUID favoriteId, UUID eventId) {
    }

    // A request that PP just answered, with the customer who saved the favourite. removed: no longer a favourite.
    public record WaitingRequest(SuggestionRequest request, UUID customerId, boolean removed) {
    }

    // How a request ended: PP's reply was used, it was no longer wanted, or PP refused it.
    public enum Outcome {
        ANSWERED, SKIPPED, FAILED
    }

    // The favourite is active, its event is still open and the customer is Premium now (D13).
    private static final String ELIGIBLE = """
            f.removed_at IS NULL
            AND e.status = 'PUBLISHED'
            AND CAST(e.end_date + 1 AS timestamp) AT TIME ZONE c.timezone > :now
            AND EXISTS (SELECT 1 FROM membership_subscription m
                        WHERE m.customer_id = f.customer_id AND m.status = 'ACTIVE'
                            AND m.period_start <= :now AND m.period_end > :now)
            """;

    private final JdbcClient db;

    public SuggestionRepository(JdbcClient db) {
        this.db = db;
    }

    // Another instance skips the rows locked here. A customer without Premium is left out until they buy it again.
    public List<DueFavourite> lockDue(Instant now, int limit) {
        return db.sql("""
                        SELECT f.favorite_id, f.event_id
                        FROM event_favorite f
                        JOIN regional_event e ON e.event_id = f.event_id
                        JOIN event_city c ON c.city_code = e.city_code
                        WHERE f.notify_status = 'SCHEDULED' AND f.notify_on <= :now AND
                        """ + ELIGIBLE + """
                        ORDER BY f.notify_on, f.favorite_id LIMIT :limit
                        FOR UPDATE OF f SKIP LOCKED""")
                .param("now", utc(now)).param("limit", limit)
                .query((rs, row) -> new DueFavourite(rs.getObject("favorite_id", UUID.class),
                        rs.getObject("event_id", UUID.class))).list();
    }

    // Records the first send of a request. The favourite is no longer due.
    public void open(UUID correlationId, UUID favoriteId, long eventVersion, Instant nextAttemptAt) {
        db.sql("""
                        INSERT INTO suggestion_request (correlation_id, favorite_id, event_version, next_attempt_at)
                        VALUES (?, ?, ?, ?)""")
                .params(correlationId, favoriteId, eventVersion, utc(nextAttemptAt)).update();
        db.sql("UPDATE event_favorite SET notify_status = 'REQUESTED' WHERE favorite_id = ?")
                .params(favoriteId).update();
    }

    // Requests without a reply whose next send is due.
    public List<SuggestionRequest> lockUnanswered(Instant now, int limit) {
        return db.sql("""
                        SELECT s.correlation_id, s.favorite_id, f.event_id, s.event_version, s.attempt
                        FROM suggestion_request s
                        JOIN event_favorite f ON f.favorite_id = s.favorite_id
                        JOIN regional_event e ON e.event_id = f.event_id
                        JOIN event_city c ON c.city_code = e.city_code
                        WHERE s.status = 'PENDING' AND s.next_attempt_at <= :now AND
                        """ + ELIGIBLE + """
                        ORDER BY s.next_attempt_at, s.correlation_id LIMIT :limit
                        FOR UPDATE OF s, f SKIP LOCKED""")
                .param("now", utc(now)).param("limit", limit)
                .query(SuggestionRepository::request).list();
    }

    // Waiting requests that no longer count: the event was edited or is over, the favourite was removed or the customer
    // lost Premium.
    public List<SuggestionRequest> lockOutdated(Instant now, int limit) {
        return db.sql("""
                        SELECT s.correlation_id, s.favorite_id, f.event_id, s.event_version, s.attempt
                        FROM suggestion_request s
                        JOIN event_favorite f ON f.favorite_id = s.favorite_id
                        JOIN regional_event e ON e.event_id = f.event_id
                        JOIN event_city c ON c.city_code = e.city_code
                        WHERE s.status = 'PENDING' AND (s.event_version <> e.version OR NOT (
                        """ + ELIGIBLE + """
                        )) ORDER BY s.correlation_id LIMIT :limit
                        FOR UPDATE OF s, f SKIP LOCKED""")
                .param("now", utc(now)).param("limit", limit)
                .query(SuggestionRepository::request).list();
    }

    public void recordResend(UUID correlationId, Instant nextAttemptAt) {
        db.sql("""
                        UPDATE suggestion_request SET attempt = attempt + 1, next_attempt_at = ?
                        WHERE correlation_id = ? AND status = 'PENDING'""")
                .params(utc(nextAttemptAt), correlationId).update();
    }

    // Empty when CP never sent this request or it has already ended. The favourite is locked first, as in a removal,
    // so the two cannot deadlock.
    public Optional<WaitingRequest> lockWaiting(UUID correlationId) {
        db.sql("""
                        SELECT favorite_id FROM event_favorite
                        WHERE favorite_id = (SELECT favorite_id FROM suggestion_request WHERE correlation_id = ?)
                        FOR UPDATE""")
                .params(correlationId).query((rs, row) -> rs.getObject("favorite_id", UUID.class)).optional();
        return db.sql("""
                        SELECT s.correlation_id, s.favorite_id, f.event_id, s.event_version, s.attempt,
                            f.customer_id, f.removed_at IS NOT NULL AS removed
                        FROM suggestion_request s
                        JOIN event_favorite f ON f.favorite_id = s.favorite_id
                        WHERE s.correlation_id = ? AND s.status = 'PENDING'
                        FOR UPDATE OF s, f""")
                .params(correlationId)
                .query((rs, row) -> new WaitingRequest(request(rs, row), rs.getObject("customer_id", UUID.class),
                        rs.getBoolean("removed"))).optional();
    }

    // Ends the waiting request of a favourite, if there is one.
    public void closeWaiting(UUID favoriteId, Outcome outcome, String reason, Instant now) {
        db.sql("""
                        UPDATE suggestion_request SET status = ?, closed_reason = ?, closed_at = ?
                        WHERE favorite_id = ? AND status = 'PENDING'""")
                .params(outcome.name(), reason, utc(now), favoriteId).update();
    }

    // The customer gets the suggestions now.
    public void markDelivered(UUID favoriteId, Instant now) {
        db.sql("UPDATE event_favorite SET notify_status = 'DELIVERED', notified_at = ? WHERE favorite_id = ?")
                .params(utc(now), favoriteId).update();
    }

    public void markFailed(UUID favoriteId) {
        db.sql("UPDATE event_favorite SET notify_status = 'FAILED' WHERE favorite_id = ?")
                .params(favoriteId).update();
    }

    // The favourite is due again, so the next run asks PP with the current details.
    public void reschedule(UUID favoriteId) {
        db.sql("UPDATE event_favorite SET notify_status = 'SCHEDULED' WHERE favorite_id = ?")
                .params(favoriteId).update();
    }

    // Ends a waiting request. A later reply to it is ignored.
    public void close(UUID correlationId, Outcome outcome, String reason, Instant now) {
        db.sql("""
                        UPDATE suggestion_request SET status = ?, closed_reason = ?, closed_at = ?
                        WHERE correlation_id = ? AND status = 'PENDING'""")
                .params(outcome.name(), reason, utc(now), correlationId).update();
    }
    
    private static SuggestionRequest request(ResultSet rs, int rowNumber) throws SQLException {
        return new SuggestionRequest(rs.getObject("correlation_id", UUID.class),
                rs.getObject("favorite_id", UUID.class), rs.getObject("event_id", UUID.class),
                rs.getLong("event_version"), rs.getInt("attempt"));
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
