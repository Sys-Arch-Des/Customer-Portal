package vn.rmit.roomscanner.cp.payment.repository;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import vn.rmit.roomscanner.cp.payment.domain.FailureCause;
import vn.rmit.roomscanner.cp.payment.domain.PaymentPurpose;
import vn.rmit.roomscanner.cp.payment.domain.PaymentStatus;
import vn.rmit.roomscanner.cp.payment.fx.FxRates;

/** {@code payment_transaction}. Callers hold a transaction for every method that locks or writes. */
@Repository
public class PaymentRepository {

    /** One payment attempt. */
    public record PaymentRecord(UUID paymentId, UUID customerId, PaymentPurpose purpose, UUID purposeRefId,
                                long amountMinor, String currency, String gateway, PaymentStatus status,
                                String idempotencyKey, String requestHash, Instant payBy, String pspOrderReference,
                                String checkoutUrl, Instant captureRequestedAt, UUID captureLeaseId,
                                String pspCaptureReference,
                                Long gatewayAmountMinor, String gatewayCurrency, String failureCode,
                                String failureMessage, boolean winner, Instant capturedAt, Instant createdAt,
                                Instant updatedAt, long chargeAmountMinor, String chargeCurrency, BigDecimal fxRate,
                                String fxSource, String fxQuoteId) {
    }

    /** A new attempt before it reaches the PSP. {@code charge} is what PayPal is asked to charge (D28). */
    public record NewPayment(UUID paymentId, UUID customerId, PaymentPurpose purpose, UUID purposeRefId,
                             long amountMinor, String currency, String gateway, String idempotencyKey,
                             String requestHash, Instant payBy, FxRates.Charge charge) {
    }

    private static final String COLUMNS = """
            payment_id, customer_id, purpose, purpose_ref_id, amount_minor, currency, gateway, status,
            idempotency_key, request_hash, pay_by, psp_order_reference, checkout_url, capture_requested_at,
            capture_lease_id,
            psp_capture_reference, gateway_amount_minor, gateway_currency, failure_code, failure_message, winner,
            captured_at, created_at, updated_at, charge_amount_minor, charge_currency, fx_rate, fx_source,
            fx_quote_id""";

    private final JdbcClient db;

    public PaymentRepository(JdbcClient db) {
        this.db = db;
    }

    /**
     * Inserts the attempt unless its key exists or the order already has an open attempt. Returns whether a row
     * was inserted; the caller then reads the row by key.
     */
    public boolean insertIfAbsent(NewPayment payment) {
        return db.sql("""
                        INSERT INTO payment_transaction (payment_id, customer_id, purpose, purpose_ref_id, amount_minor,
                            currency, gateway, status, idempotency_key, request_hash, pay_by, charge_amount_minor,
                            charge_currency, fx_rate, fx_source, fx_quote_id)
                        VALUES (:id, :customer, :purpose, :ref, :amount, :currency, :gateway, 'CREATED', :key, :hash,
                            :payBy, :chargeAmount, :chargeCurrency, :fxRate, :fxSource, :fxQuoteId)
                        ON CONFLICT DO NOTHING""")
                .param("id", payment.paymentId())
                .param("customer", payment.customerId())
                .param("purpose", payment.purpose().name())
                .param("ref", payment.purposeRefId())
                .param("amount", payment.amountMinor())
                .param("currency", payment.currency())
                .param("gateway", payment.gateway())
                .param("key", payment.idempotencyKey())
                .param("hash", payment.requestHash())
                .param("payBy", utc(payment.payBy()))
                .param("chargeAmount", payment.charge().amountMinor())
                .param("chargeCurrency", payment.charge().currency())
                .param("fxRate", payment.charge().rate())
                .param("fxSource", payment.charge().source())
                .param("fxQuoteId", payment.charge().fxQuoteId())
                .update() == 1;
    }

    public Optional<PaymentRecord> lockByKey(UUID customerId, String idempotencyKey) {
        return db.sql("SELECT " + COLUMNS + " FROM payment_transaction "
                        + "WHERE customer_id = ? AND idempotency_key = ? FOR UPDATE")
                .params(customerId, idempotencyKey).query(PaymentRepository::row).optional();
    }

    public Optional<PaymentRecord> findByKey(UUID customerId, String idempotencyKey) {
        return db.sql("SELECT " + COLUMNS + " FROM payment_transaction WHERE customer_id = ? AND idempotency_key = ?")
                .params(customerId, idempotencyKey).query(PaymentRepository::row).optional();
    }

    public Optional<PaymentRecord> lock(UUID paymentId) {
        return db.sql("SELECT " + COLUMNS + " FROM payment_transaction WHERE payment_id = ? FOR UPDATE")
                .params(paymentId).query(PaymentRepository::row).optional();
    }

    public Optional<PaymentRecord> find(UUID paymentId) {
        return db.sql("SELECT " + COLUMNS + " FROM payment_transaction WHERE payment_id = ?")
                .params(paymentId).query(PaymentRepository::row).optional();
    }

    public Optional<PaymentRecord> findByOrderReference(String gateway, String orderReference) {
        return db.sql("SELECT " + COLUMNS + " FROM payment_transaction WHERE gateway = ? AND psp_order_reference = ?")
                .params(gateway, orderReference).query(PaymentRepository::row).optional();
    }

    /**
     * Serialises, per order, claiming a new attempt and recording a winner (transaction-scoped advisory lock).
     * Take it before any row lock of that order.
     */
    public void lockOrder(PaymentPurpose purpose, UUID purposeRefId) {
        db.sql("SELECT pg_advisory_xact_lock(hashtext(?))").params(orderLockKey(purpose, purposeRefId))
                .query().listOfRows();
    }

    public static String orderLockKey(PaymentPurpose purpose, UUID purposeRefId) {
        return "cp-payment-order:" + purpose.name() + ":" + purposeRefId;
    }

    public boolean hasWinner(PaymentPurpose purpose, UUID purposeRefId) {
        return db.sql("SELECT count(*) FROM payment_transaction WHERE purpose = ? AND purpose_ref_id = ? AND winner")
                .params(purpose.name(), purposeRefId).query(Integer.class).single() > 0;
    }

    /** The order's attempt whose outcome is still open, if any (at most one, index {@code one_open}). */
    public Optional<PaymentRecord> findOpen(PaymentPurpose purpose, UUID purposeRefId) {
        return db.sql("SELECT " + COLUMNS + " FROM payment_transaction WHERE purpose = ? AND purpose_ref_id = ? "
                        + "AND status IN ('CREATED', 'PAYER_ACTION_REQUIRED', 'PAYMENT_PENDING', "
                        + "'UNKNOWN_REQUIRES_RECONCILIATION')")
                .params(purpose.name(), purposeRefId).query(PaymentRepository::row).optional();
    }

    /**
     * Attempts whose money outcome PayPal still has to confirm and that are due for another question (M2-31, D19):
     * a pending capture, an unknown answer, or a capture request left by a worker that crashed (its lease has
     * lapsed). An attempt never asked before is due once it has been quiet since {@code firstBefore}.
     */
    public List<UUID> dueForReconciliation(Instant now, Instant firstBefore, int limit) {
        return db.sql("""
                        SELECT payment_id FROM payment_transaction
                        WHERE (status IN ('PAYMENT_PENDING', 'UNKNOWN_REQUIRES_RECONCILIATION')
                               OR (status = 'PAYER_ACTION_REQUIRED' AND capture_requested_at IS NOT NULL
                                   AND (capture_lease_until IS NULL OR capture_lease_until < now())))
                          AND ((next_reconcile_at IS NULL AND updated_at <= ?) OR next_reconcile_at <= ?)
                        ORDER BY coalesce(next_reconcile_at, updated_at)
                        LIMIT ?""")
                .params(utc(firstBefore), utc(now), limit).query(UUID.class).list();
    }

    /**
     * PayPal's answer settled nothing: ask again after {@code backoff} doubled per earlier question, at most
     * {@code maxBackoff}.
     */
    public void scheduleReconcile(UUID paymentId, java.time.Duration backoff, java.time.Duration maxBackoff) {
        db.sql("""
                        UPDATE payment_transaction
                        SET next_reconcile_at = now() + least(
                                make_interval(secs => ? * power(2, least(reconcile_attempts, 20))),
                                make_interval(secs => ?)),
                            reconcile_attempts = reconcile_attempts + 1
                        WHERE payment_id = ?""")
                .params(backoff.toMillis() / 1000.0, maxBackoff.toMillis() / 1000.0, paymentId).update();
    }

    /** {@code CREATED → PAYER_ACTION_REQUIRED} once PayPal has opened the order. */
    public void openCheckout(UUID paymentId, String orderReference, String checkoutUrl) {
        db.sql("""
                        UPDATE payment_transaction
                        SET status = 'PAYER_ACTION_REQUIRED', psp_order_reference = ?, checkout_url = ?, updated_at = now()
                        WHERE payment_id = ? AND status = 'CREATED'""")
                .params(orderReference, checkoutUrl, paymentId).update();
    }

    /**
     * Takes the capture lease of one attempt unless another worker holds an unexpired one (database clock). Only
     * the holder sends a capture POST. Callers hold the row lock.
     */
    public boolean takeCaptureLease(UUID paymentId, UUID leaseId, java.time.Duration ttl) {
        return db.sql("""
                        UPDATE payment_transaction
                        SET capture_lease_id = ?, capture_lease_until = now() + (? * interval '1 millisecond'),
                            updated_at = now()
                        WHERE payment_id = ? AND (capture_lease_until IS NULL OR capture_lease_until < now())""")
                .params(leaseId, ttl.toMillis(), paymentId).update() == 1;
    }

    public void releaseCaptureLease(UUID paymentId, UUID leaseId) {
        db.sql("""
                        UPDATE payment_transaction SET capture_lease_id = NULL, capture_lease_until = NULL
                        WHERE payment_id = ? AND capture_lease_id = ?""")
                .params(paymentId, leaseId).update();
    }

    public void markCaptureRequested(UUID paymentId) {
        db.sql("UPDATE payment_transaction SET capture_requested_at = now(), updated_at = now() WHERE payment_id = ?")
                .params(paymentId).update();
    }

    /** The PSP said the order is not approved: back to the buyer, and the expiry sweep may close it again. */
    public void awaitApproval(UUID paymentId) {
        db.sql("""
                        UPDATE payment_transaction
                        SET status = 'PAYER_ACTION_REQUIRED', capture_requested_at = NULL, updated_at = now()
                        WHERE payment_id = ?""")
                .params(paymentId).update();
    }

    public void close(UUID paymentId, PaymentStatus status, FailureCause cause, String captureReference) {
        db.sql("""
                        UPDATE payment_transaction
                        SET status = ?, failure_code = ?, failure_message = ?,
                            psp_capture_reference = coalesce(?, psp_capture_reference), updated_at = now()
                        WHERE payment_id = ?""")
                .params(status.name(), cause.code(), cause.message(), captureReference, paymentId).update();
    }

    public void pending(UUID paymentId, PaymentStatus status, String captureReference) {
        db.sql("""
                        UPDATE payment_transaction
                        SET status = ?, psp_capture_reference = coalesce(?, psp_capture_reference), updated_at = now()
                        WHERE payment_id = ?""")
                .params(status.name(), captureReference, paymentId).update();
    }

    /** Outcome unknown, or known but not trusted (for example a different amount): kept for reconciliation. */
    public void unknown(UUID paymentId, FailureCause cause, String captureReference) {
        db.sql("""
                        UPDATE payment_transaction
                        SET status = 'UNKNOWN_REQUIRES_RECONCILIATION', failure_code = ?, failure_message = ?,
                            psp_capture_reference = coalesce(?, psp_capture_reference), updated_at = now()
                        WHERE payment_id = ?""")
                .params(cause == null ? null : cause.code(), cause == null ? null : cause.message(), captureReference,
                        paymentId)
                .update();
    }

    public void succeed(UUID paymentId, String captureReference, long gatewayAmountMinor, String gatewayCurrency,
                        Instant capturedAt, boolean winner, FailureCause note) {
        db.sql("""
                        UPDATE payment_transaction
                        SET status = 'SUCCEEDED', psp_capture_reference = ?, gateway_amount_minor = ?,
                            gateway_currency = ?, captured_at = ?, winner = ?, failure_code = ?, failure_message = ?,
                            updated_at = now()
                        WHERE payment_id = ?""")
                .params(captureReference, gatewayAmountMinor, gatewayCurrency, utc(capturedAt), winner,
                        note == null ? null : note.code(), note == null ? null : note.message(), paymentId)
                .update();
    }

    /**
     * Closes attempts nobody approved before {@code payBy}. Rows with a capture request are skipped: PayPal may
     * have charged them, so they settle through capture or reconciliation instead.
     */
    public List<UUID> expireUnapproved(Instant now, FailureCause cause) {
        return db.sql("""
                        UPDATE payment_transaction
                        SET status = 'EXPIRED', failure_code = ?, failure_message = ?, updated_at = now()
                        WHERE status IN ('CREATED', 'PAYER_ACTION_REQUIRED') AND capture_requested_at IS NULL
                          AND pay_by <= ?
                        RETURNING payment_id""")
                .params(cause.code(), cause.message(), utc(now)).query(UUID.class).list();
    }

    private static PaymentRecord row(ResultSet rs, int row) throws SQLException {
        return new PaymentRecord(
                rs.getObject("payment_id", UUID.class),
                rs.getObject("customer_id", UUID.class),
                PaymentPurpose.valueOf(rs.getString("purpose")),
                rs.getObject("purpose_ref_id", UUID.class),
                rs.getLong("amount_minor"),
                rs.getString("currency"),
                rs.getString("gateway"),
                PaymentStatus.valueOf(rs.getString("status")),
                rs.getString("idempotency_key"),
                rs.getString("request_hash"),
                instant(rs, "pay_by"),
                rs.getString("psp_order_reference"),
                rs.getString("checkout_url"),
                instant(rs, "capture_requested_at"),
                rs.getObject("capture_lease_id", UUID.class),
                rs.getString("psp_capture_reference"),
                rs.getObject("gateway_amount_minor", Long.class),
                rs.getString("gateway_currency"),
                rs.getString("failure_code"),
                rs.getString("failure_message"),
                rs.getBoolean("winner"),
                instant(rs, "captured_at"),
                instant(rs, "created_at"),
                instant(rs, "updated_at"),
                rs.getLong("charge_amount_minor"),
                rs.getString("charge_currency"),
                fxRate(rs.getBigDecimal("fx_rate")),
                rs.getString("fx_source"),
                rs.getString("fx_quote_id"));
    }

    private static BigDecimal fxRate(BigDecimal stored) {
        return stored == null ? null : FxRates.normal(stored);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
