package vn.rmit.roomscanner.cp.payment.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** {@code payment_operation}: one PP-09 command (M2-40, contract §8.8). Callers hold a transaction for writes. */
@Repository
public class OperationRepository {

    public enum Status {
        PENDING, SUCCEEDED, FAILED, UNSUPPORTED, UNKNOWN_REQUIRES_RECONCILIATION;

        public boolean terminal() {
            return this == SUCCEEDED || this == FAILED || this == UNSUPPORTED;
        }
    }

    /** A command as PP sent it, before CP did anything with it. */
    public record NewOperation(String operationId, String idempotencyKey, String requestHash, String correlationId,
                               String operation, UUID orderId, String bookingId, UUID cpPaymentId,
                               String paymentProvider, String sourceAccountOwner, String providerId,
                               String originalCaptureReference, long amountMinor, String currency,
                               String reasonCode) {
    }

    public record OperationRecord(String operationId, String idempotencyKey, String requestHash, String correlationId,
                                  String operation, UUID orderId, String bookingId, UUID cpPaymentId,
                                  String paymentProvider, String sourceAccountOwner, String providerId,
                                  String originalCaptureReference, long amountMinor, String currency,
                                  String reasonCode, Status status, Instant bindingCheckedAt, String platformId,
                                  UUID paymentId, Instant pspRequestedAt, String pspBatchReference,
                                  String providerOperationReference, String failureCode, UUID leaseId,
                                  int attemptCount, Instant completedAt) {
    }

    private static final String COLUMNS = """
            operation_id, idempotency_key, request_hash, correlation_id, operation, order_id, booking_id,
            cp_payment_id, payment_provider, source_account_owner, provider_id, original_capture_reference,
            amount_minor, currency, reason_code, status, binding_checked_at, platform_id, payment_id,
            psp_requested_at, psp_batch_reference, provider_operation_reference, failure_code, lease_id,
            attempt_count, completed_at""";

    private final JdbcClient db;

    public OperationRepository(JdbcClient db) {
        this.db = db;
    }

    /** Inserts the command as {@code PENDING} unless its operationId or idempotencyKey is stored already. */
    public boolean insertIfAbsent(NewOperation op) {
        return db.sql("""
                        INSERT INTO payment_operation (operation_id, idempotency_key, request_hash, correlation_id,
                            operation, order_id, booking_id, cp_payment_id, payment_provider, source_account_owner,
                            provider_id, original_capture_reference, amount_minor, currency, reason_code, status)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'PENDING')
                        ON CONFLICT DO NOTHING""")
                .params(op.operationId(), op.idempotencyKey(), op.requestHash(), op.correlationId(), op.operation(),
                        op.orderId(), op.bookingId(), op.cpPaymentId(), op.paymentProvider(),
                        op.sourceAccountOwner(), op.providerId(), op.originalCaptureReference(), op.amountMinor(),
                        op.currency(), op.reasonCode())
                .update() == 1;
    }

    public Optional<OperationRecord> lock(String operationId) {
        return db.sql("SELECT " + COLUMNS + " FROM payment_operation WHERE operation_id = ? FOR UPDATE")
                .param(operationId).query(OperationRepository::row).optional();
    }

    public Optional<OperationRecord> find(String operationId) {
        return db.sql("SELECT " + COLUMNS + " FROM payment_operation WHERE operation_id = ?")
                .param(operationId).query(OperationRepository::row).optional();
    }

    public boolean keyExists(String idempotencyKey) {
        return db.sql("SELECT count(*) FROM payment_operation WHERE idempotency_key = ?").param(idempotencyKey)
                .query(Integer.class).single() > 0;
    }

    /** Takes the per-operation lease unless another worker holds an unexpired one (database clock). */
    public boolean takeLease(String operationId, UUID leaseId, Duration ttl) {
        return db.sql("""
                        UPDATE payment_operation
                        SET lease_id = ?, lease_until = now() + (? * interval '1 millisecond'), updated_at = now()
                        WHERE operation_id = ? AND status IN ('PENDING', 'UNKNOWN_REQUIRES_RECONCILIATION')
                          AND (lease_until IS NULL OR lease_until < now())""")
                .params(leaseId, ttl.toMillis(), operationId).update() == 1;
    }

    public void releaseLease(String operationId, UUID leaseId) {
        db.sql("UPDATE payment_operation SET lease_id = NULL, lease_until = NULL WHERE operation_id = ? AND lease_id = ?")
                .params(operationId, leaseId).update();
    }

    public void recordBinding(String operationId, String platformId) {
        db.sql("""
                        UPDATE payment_operation SET binding_checked_at = now(), platform_id = ?, updated_at = now()
                        WHERE operation_id = ?""")
                .params(platformId, operationId).update();
    }

    /** Marks the first PSP request for the winning payment: from now on only the same request ID is sent. */
    public void markRequested(String operationId, UUID paymentId) {
        db.sql("""
                        UPDATE payment_operation SET psp_requested_at = coalesce(psp_requested_at, now()),
                            payment_id = ?, updated_at = now()
                        WHERE operation_id = ?""")
                .params(paymentId, operationId).update();
    }

    public void recordBatch(String operationId, String batchReference) {
        db.sql("""
                        UPDATE payment_operation SET psp_batch_reference = coalesce(psp_batch_reference, ?),
                            updated_at = now()
                        WHERE operation_id = ?""")
                .params(batchReference, operationId).update();
    }

    /** Not final yet: {@code PENDING} or {@code UNKNOWN_REQUIRES_RECONCILIATION}, asked again after a backoff. */
    public void stayOpen(String operationId, Status status, Duration backoff, Duration maxBackoff) {
        db.sql("""
                        UPDATE payment_operation
                        SET status = ?, next_attempt_at = now() + least(
                                make_interval(secs => ? * power(2, least(attempt_count, 20))),
                                make_interval(secs => ?)),
                            attempt_count = attempt_count + 1, updated_at = now()
                        WHERE operation_id = ? AND status IN ('PENDING', 'UNKNOWN_REQUIRES_RECONCILIATION')""")
                .params(status.name(), backoff.toMillis() / 1000.0, maxBackoff.toMillis() / 1000.0, operationId)
                .update();
    }

    /**
     * Sets the final status once. Returns false when another transaction already did, so the caller writes CP-05
     * only after a true.
     */
    public boolean finish(String operationId, Status status, String reference, String failureCode,
                          String resultMessageId, Instant completedAt) {
        return db.sql("""
                        UPDATE payment_operation
                        SET status = ?, provider_operation_reference = coalesce(?, provider_operation_reference),
                            failure_code = ?, result_message_id = ?, completed_at = ?, next_attempt_at = NULL,
                            lease_id = NULL, lease_until = NULL, updated_at = now()
                        WHERE operation_id = ? AND status IN ('PENDING', 'UNKNOWN_REQUIRES_RECONCILIATION')""")
                .params(status.name(), reference, failureCode, resultMessageId,
                        java.time.OffsetDateTime.ofInstant(completedAt, java.time.ZoneOffset.UTC), operationId)
                .update() == 1;
    }

    /**
     * Another REFUND or RETURN_PAYOUT of the same payment that returned money or may still do so (succeeded, or
     * sent to the PSP and not final). Callers hold the order lock.
     */
    public boolean otherReturn(UUID paymentId, String operationId) {
        return db.sql("""
                        SELECT count(*) FROM payment_operation
                        WHERE payment_id = ? AND operation_id <> ? AND operation IN ('REFUND', 'RETURN_PAYOUT')
                          AND (status = 'SUCCEEDED' OR (status IN ('PENDING', 'UNKNOWN_REQUIRES_RECONCILIATION')
                               AND psp_requested_at IS NOT NULL))""")
                .params(paymentId, operationId).query(Integer.class).single() > 0;
    }

    // Serialized by the same order and payment locks used for refunds.
    public void guardRefund(UUID id) {
        db.sql("UPDATE payment_transaction SET escrow_refund_guard = true WHERE payment_id = ?")
                .param(id).update();
    }

    public boolean refundQueued(OperationRecord op) {
        return db.sql("""
                SELECT EXISTS (SELECT 1 FROM payment_operation WHERE cp_payment_id = ? AND operation = 'REFUND'
                    AND order_id = ? AND booking_id = ? AND status IN ('PENDING','UNKNOWN_REQUIRES_RECONCILIATION'))
                """).params(op.cpPaymentId(), op.orderId(), op.bookingId()).query(Boolean.class).single();
    }

    public boolean guarded(UUID id) {
        return db.sql("SELECT escrow_refund_guard FROM payment_transaction WHERE payment_id = ?")
                .param(id).query(Boolean.class).single();
    }

    public boolean hasRelease(UUID id, boolean includePaid) {
        return db.sql("""
                SELECT EXISTS (SELECT 1 FROM payment_operation WHERE payment_id = ? AND operation = 'RELEASE'
                  AND (status IN ('PENDING','UNKNOWN_REQUIRES_RECONCILIATION') OR (? AND status = 'SUCCEEDED')))
                """).params(id, includePaid).query(Boolean.class).single();
    }

    public void freezeRelease(String id, UUID payment, String body) {
        markRequested(id, payment);
        db.sql("UPDATE payment_operation SET release_payload = ? WHERE operation_id = ?")
                .params(body, id).update();
    }

    public String releasePayload(String id) {
        return db.sql("SELECT release_payload FROM payment_operation WHERE operation_id = ?")
                .param(id).query(String.class).single();
    }

    /** Open operations due for another try, oldest first; a new one is due once it has been quiet for a moment. */
    public List<String> due(Instant firstBefore, int limit) {
        return db.sql("""
                        SELECT operation_id FROM payment_operation
                        WHERE status IN ('PENDING', 'UNKNOWN_REQUIRES_RECONCILIATION')
                          AND (lease_until IS NULL OR lease_until < now())
                          AND ((next_attempt_at IS NULL AND updated_at <= ?) OR next_attempt_at <= now())
                        ORDER BY coalesce(next_attempt_at, updated_at)
                        LIMIT ?""")
                .params(java.time.OffsetDateTime.ofInstant(firstBefore, java.time.ZoneOffset.UTC), limit)
                .query(String.class).list();
    }

    private static OperationRecord row(ResultSet rs, int row) throws SQLException {
        return new OperationRecord(
                rs.getString("operation_id"),
                rs.getString("idempotency_key"),
                rs.getString("request_hash"),
                rs.getString("correlation_id"),
                rs.getString("operation"),
                rs.getObject("order_id", UUID.class),
                rs.getString("booking_id"),
                rs.getObject("cp_payment_id", UUID.class),
                rs.getString("payment_provider"),
                rs.getString("source_account_owner"),
                rs.getString("provider_id"),
                rs.getString("original_capture_reference"),
                rs.getLong("amount_minor"),
                rs.getString("currency"),
                rs.getString("reason_code"),
                Status.valueOf(rs.getString("status")),
                instant(rs, "binding_checked_at"),
                rs.getString("platform_id"),
                rs.getObject("payment_id", UUID.class),
                instant(rs, "psp_requested_at"),
                rs.getString("psp_batch_reference"),
                rs.getString("provider_operation_reference"),
                rs.getString("failure_code"),
                rs.getObject("lease_id", UUID.class),
                rs.getInt("attempt_count"),
                instant(rs, "completed_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }
}
