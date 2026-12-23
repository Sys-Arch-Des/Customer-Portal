package vn.rmit.roomscanner.cp.payment.repository;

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

    /** {@code SUCCEEDED → REFUND_PENDING} on the first refund request. */
    public void markRefundPending(UUID paymentId) {
        db.sql("""
                UPDATE payment_transaction SET status = 'REFUND_PENDING', updated_at = now()
                WHERE payment_id = ? AND status = 'SUCCEEDED'
                """).param(paymentId).update();
    }
}
