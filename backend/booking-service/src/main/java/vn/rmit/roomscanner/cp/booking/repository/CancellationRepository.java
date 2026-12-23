package vn.rmit.roomscanner.cp.booking.repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * {@code booking_cancellation}: the customer's cancellation requests (HTTP-22 / PP-05). Callers hold a transaction
 * and lock the order first, so the order, its cancellation and its PP-05 request are always locked in that order.
 */
@Repository
public class CancellationRepository {

    public enum Status { REQUESTED, ACCEPTED, REFUSED }

    public record Cancellation(UUID cancellationId, UUID orderId, String bookingId, UUID customerId, String reason,
                               Status status, String refusalCode, Instant createdAt) {
    }

    private static final String COLUMNS = """
            cancellation_id, order_id, pp_booking_id, customer_id, reason, status, refusal_code, created_at""";

    private final JdbcClient db;

    public CancellationRepository(JdbcClient db) {
        this.db = db;
    }

    public void insert(UUID cancellationId, UUID orderId, String bookingId, UUID customerId, String reason) {
        db.sql("""
                INSERT INTO booking_cancellation (cancellation_id, order_id, pp_booking_id, customer_id, reason, status)
                VALUES (?, ?, ?, ?, ?, 'REQUESTED')
                """).params(cancellationId, orderId, bookingId, customerId, reason).update();
    }

    /** The order's open request, if any (at most one, by the partial unique index). */
    public Optional<Cancellation> lockOpen(UUID orderId) {
        return db.sql("SELECT " + COLUMNS + " FROM booking_cancellation WHERE order_id = ? AND status = 'REQUESTED' "
                + "FOR UPDATE").param(orderId).query(CancellationRepository::map).optional();
    }

    public Optional<Cancellation> lock(UUID cancellationId) {
        return db.sql("SELECT " + COLUMNS + " FROM booking_cancellation WHERE cancellation_id = ? FOR UPDATE")
                .param(cancellationId).query(CancellationRepository::map).optional();
    }

    public Optional<Cancellation> find(UUID cancellationId) {
        return db.sql("SELECT " + COLUMNS + " FROM booking_cancellation WHERE cancellation_id = ?")
                .param(cancellationId).query(CancellationRepository::map).optional();
    }

    /**
     * Settles the order's open request and closes its PP-05 request so it is not resent. Returns the settled
     * cancellation, or empty when none was open.
     */
    public Optional<UUID> settleOpen(UUID orderId, Status status, String refusalCode) {
        Optional<UUID> settled = db.sql("""
                UPDATE booking_cancellation SET status = ?, refusal_code = ?, updated_at = now()
                WHERE order_id = ? AND status = 'REQUESTED' RETURNING cancellation_id
                """).params(status.name(), refusalCode, orderId).query(UUID.class).optional();
        settled.ifPresent(id -> db.sql("""
                UPDATE partner_request SET status = 'REPLIED', last_error = ?, next_retry_at = NULL,
                    replied_at = now()
                WHERE cancellation_id = ? AND status IN ('PENDING', 'SENT')
                """).params(refusalCode != null ? refusalCode : status.name(), id).update());
        return settled;
    }

    private static Cancellation map(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new Cancellation(rs.getObject("cancellation_id", UUID.class), rs.getObject("order_id", UUID.class),
                rs.getString("pp_booking_id"), rs.getObject("customer_id", UUID.class), rs.getString("reason"),
                Status.valueOf(rs.getString("status")), rs.getString("refusal_code"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant());
    }
}
