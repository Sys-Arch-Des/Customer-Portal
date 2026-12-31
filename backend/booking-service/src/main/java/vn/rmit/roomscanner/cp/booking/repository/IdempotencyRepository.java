package vn.rmit.roomscanner.cp.booking.repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** {@code idempotency_record}: replay of HTTP mutations keyed by customer, operation and Idempotency-Key. */
@Repository
public class IdempotencyRepository {

    public static final String CREATE_BOOKING = "CREATE_BOOKING";
    public static final String CANCEL_BOOKING = "CANCEL_BOOKING";

    /** {@code responseStatus} is null until a final response is stored; the request may then be resumed. */
    public record IdempotencyRecord(String requestHash, UUID bookingId, Integer responseStatus, String responseBody) {
    }

    private final JdbcClient db;

    public IdempotencyRepository(JdbcClient db) {
        this.db = db;
    }

    /**
     * Claims the key and returns its record under a row lock, so concurrent requests with one key run one at a
     * time. An expired record is reset and treated as a new claim.
     */
    public IdempotencyRecord claim(UUID customer, String operation, String key, String requestHash,
                                   Instant expiresAt) {
        OffsetDateTime expiry = OffsetDateTime.ofInstant(expiresAt, ZoneOffset.UTC);
        db.sql("""
                INSERT INTO idempotency_record (customer_id, operation, idempotency_key, request_hash, expires_at)
                VALUES (?, ?, ?, ?, ?) ON CONFLICT DO NOTHING
                """).params(customer, operation, key, requestHash, expiry).update();
        IdempotencyRecord current = db.sql("""
                SELECT request_hash, booking_id, response_status, response_body::text AS body, expires_at < now() AS old
                FROM idempotency_record WHERE customer_id = ? AND operation = ? AND idempotency_key = ? FOR UPDATE
                """).params(customer, operation, key).query((rs, row) -> rs.getBoolean("old") ? null
                        : new IdempotencyRecord(rs.getString("request_hash"), rs.getObject("booking_id", UUID.class),
                                rs.getObject("response_status", Integer.class), rs.getString("body")))
                .optional().orElse(null);
        if (current != null) {
            return current;
        }
        db.sql("""
                UPDATE idempotency_record SET request_hash = ?, booking_id = NULL, response_status = NULL,
                    response_body = NULL, created_at = now(), expires_at = ?
                WHERE customer_id = ? AND operation = ? AND idempotency_key = ?
                """).params(requestHash, expiry, customer, operation, key).update();
        return new IdempotencyRecord(requestHash, null, null, null);
    }

    public void attachBooking(UUID customer, String operation, String key, UUID bookingId) {
        db.sql("""
                UPDATE idempotency_record SET booking_id = ?
                WHERE customer_id = ? AND operation = ? AND idempotency_key = ?
                """).params(bookingId, customer, operation, key).update();
    }

    public void storeResponse(UUID customer, String operation, String key, int status, String body) {
        db.sql("""
                UPDATE idempotency_record SET response_status = ?, response_body = CAST(? AS jsonb)
                WHERE customer_id = ? AND operation = ? AND idempotency_key = ?
                """).params(status, body, customer, operation, key).update();
    }
}
