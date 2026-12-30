package vn.rmit.roomscanner.cp.payment.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** {@code payment_refund}: the one refund of a booking's winning capture (M2-30). Callers hold a transaction. */
@Repository
public class RefundRepository {

    public enum Status { PENDING, SUCCEEDED, FAILED }

    public record RefundRecord(String operationId, UUID paymentId, UUID orderId, long amountMinor, String currency,
                               String reasonCode, Status status, String refundReference, String failureCode,
                               int attemptCount) {
    }

    private final JdbcClient db;

    public RefundRepository(JdbcClient db) {
        this.db = db;
    }

    /** Inserts the refund unless the payment already has one; the caller then reads the payment's refund. */
    public void insertIfAbsent(String operationId, UUID paymentId, UUID orderId, long amountMinor, String currency,
                               String reasonCode) {
        db.sql("""
                INSERT INTO payment_refund (operation_id, payment_id, order_id, amount_minor, currency, reason_code,
                    status)
                VALUES (?, ?, ?, ?, ?, ?, 'PENDING')
                ON CONFLICT DO NOTHING
                """).params(operationId, paymentId, orderId, amountMinor, currency, reasonCode).update();
    }

    public Optional<RefundRecord> lockByPayment(UUID paymentId) {
        return db.sql("""
                SELECT operation_id, payment_id, order_id, amount_minor, currency, reason_code, status,
                    psp_refund_reference, failure_code, attempt_count
                FROM payment_refund WHERE payment_id = ? FOR UPDATE
                """).param(paymentId).query((rs, row) -> new RefundRecord(rs.getString("operation_id"),
                        rs.getObject("payment_id", UUID.class), rs.getObject("order_id", UUID.class),
                        rs.getLong("amount_minor"), rs.getString("currency"), rs.getString("reason_code"),
                        Status.valueOf(rs.getString("status")), rs.getString("psp_refund_reference"),
                        rs.getString("failure_code"), rs.getInt("attempt_count")))
                .optional();
    }

    /**
     * Pending refunds Payment owns itself (a late extra success, M2-31) that are due: never asked yet, or quiet for
     * {@code backoff} doubled per earlier question, at most {@code maxBackoff}. Oldest first.
     */
    public List<RefundRecord> dueLate(java.time.Duration backoff, java.time.Duration maxBackoff, int limit) {
        return db.sql("""
                SELECT operation_id, payment_id, order_id, amount_minor, currency, reason_code, status,
                    psp_refund_reference, failure_code, attempt_count
                FROM payment_refund
                WHERE status = 'PENDING' AND reason_code = 'LATE_SUCCESS_REQUIRES_COMPENSATION'
                  AND (attempt_count = 0 OR updated_at + least(
                        make_interval(secs => ? * power(2, least(attempt_count - 1, 20))),
                        make_interval(secs => ?)) <= now())
                ORDER BY updated_at LIMIT ?
                """).params(backoff.toMillis() / 1000.0, maxBackoff.toMillis() / 1000.0, limit)
                .query((rs, row) -> new RefundRecord(rs.getString("operation_id"),
                        rs.getObject("payment_id", UUID.class), rs.getObject("order_id", UUID.class),
                        rs.getLong("amount_minor"), rs.getString("currency"), rs.getString("reason_code"),
                        Status.valueOf(rs.getString("status")), rs.getString("psp_refund_reference"),
                        rs.getString("failure_code"), rs.getInt("attempt_count")))
                .list();
    }

    public void attempted(String operationId) {
        db.sql("UPDATE payment_refund SET attempt_count = attempt_count + 1, updated_at = now() WHERE operation_id = ?")
                .param(operationId).update();
    }

    /** Records PayPal's answer. A final status also moves the payment to REFUNDED or REFUND_FAILED. */
    public void record(String operationId, UUID paymentId, Status status, String refundReference, String failureCode) {
        db.sql("""
                UPDATE payment_refund SET status = ?, psp_refund_reference = COALESCE(?, psp_refund_reference),
                    failure_code = ?, completed_at = CASE WHEN ? = 'PENDING' THEN NULL ELSE now() END,
                    updated_at = now()
                WHERE operation_id = ? AND status = 'PENDING'
                """).params(status.name(), refundReference, failureCode, status.name(), operationId).update();
        if (status != Status.PENDING) {
            db.sql("""
                    UPDATE payment_transaction SET status = ?, updated_at = now()
                    WHERE payment_id = ? AND status = 'REFUND_PENDING'
                    """).params(status == Status.SUCCEEDED ? "REFUNDED" : "REFUND_FAILED", paymentId).update();
        }
    }

    /**
     * {@code SUCCEEDED | CAPTURED_HELD → REFUND_PENDING} on the first refund request (CAPTURED_HELD: M2-41), or
     * {@code REFUND_FAILED → REFUND_PENDING} when a new PP-09 full refund follows one PayPal refused (M2-40): no
     * money went back, so the new one may end {@code REFUNDED}.
     */
    public void markRefundPending(UUID paymentId) {
        db.sql("""
                UPDATE payment_transaction SET status = 'REFUND_PENDING', updated_at = now()
                WHERE payment_id = ? AND status IN ('SUCCEEDED', 'CAPTURED_HELD', 'REFUND_FAILED')
                """).param(paymentId).update();
    }
}
