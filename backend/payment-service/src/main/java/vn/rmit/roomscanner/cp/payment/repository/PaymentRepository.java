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

import vn.rmit.roomscanner.cp.payment.domain.CaptureMode;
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
                                String fxSource, String fxQuoteId, String payerReference, CaptureMode captureMode,
                                String pspAuthorizationReference, Instant authorizeRequestedAt,
                                Instant authorizedAt) {

        public boolean escrow() {
            return captureMode == CaptureMode.ESCROW;
        }
    }

    /** A new attempt before it reaches the PSP. {@code charge} is what PayPal is asked to charge (D28). */
    public record NewPayment(UUID paymentId, UUID customerId, PaymentPurpose purpose, UUID purposeRefId,
                             long amountMinor, String currency, String gateway, String idempotencyKey,
                             String requestHash, Instant payBy, FxRates.Charge charge, CaptureMode captureMode) {
    }

    private static final String COLUMNS = """
            payment_id, customer_id, purpose, purpose_ref_id, amount_minor, currency, gateway, status,
            idempotency_key, request_hash, pay_by, psp_order_reference, checkout_url, capture_requested_at,
            capture_lease_id,
            psp_capture_reference, gateway_amount_minor, gateway_currency, failure_code, failure_message, winner,
            captured_at, created_at, updated_at, charge_amount_minor, charge_currency, fx_rate, fx_source,
            fx_quote_id, payer_reference, capture_mode, psp_authorization_reference,
            authorize_requested_at, authorized_at""";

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
                            charge_currency, fx_rate, fx_source, fx_quote_id, capture_mode)
                        VALUES (:id, :customer, :purpose, :ref, :amount, :currency, :gateway, 'CREATED', :key, :hash,
                            :payBy, :chargeAmount, :chargeCurrency, :fxRate, :fxSource, :fxQuoteId, :mode)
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
                .param("mode", payment.captureMode().name())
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

    /** The capture mode of the order's first attempt, if it has one (HTTP-30 keeps it, M2-41). */
    public Optional<CaptureMode> firstMode(PaymentPurpose purpose, UUID purposeRefId) {
        return db.sql("""
                        SELECT capture_mode FROM payment_transaction WHERE purpose = ? AND purpose_ref_id = ?
                        ORDER BY created_at, payment_id LIMIT 1""")
                .params(purpose.name(), purposeRefId).query(String.class).optional().map(CaptureMode::valueOf);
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
                               OR (status = 'PAYER_ACTION_REQUIRED'
                                   AND (capture_requested_at IS NOT NULL OR authorize_requested_at IS NOT NULL)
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
                        SET status = 'PAYER_ACTION_REQUIRED', capture_requested_at = NULL,
                            authorize_requested_at = CASE WHEN psp_authorization_reference IS NULL THEN NULL
                                ELSE authorize_requested_at END,
                            updated_at = now()
                        WHERE payment_id = ?""")
                .params(paymentId).update();
    }

    /** M2-41: CP is about to ask PayPal to authorize an escrow order. */
    public void markAuthorizeRequested(UUID paymentId) {
        db.sql("""
                        UPDATE payment_transaction SET authorize_requested_at = now(), updated_at = now()
                        WHERE payment_id = ?""")
                .params(paymentId).update();
    }

    /**
     * M2-41: PayPal holds an authorization for this escrow order. {@code confirmed} is false while PayPal shows it
     * {@code PENDING}: CP then asks again before it captures. The attempt waits for its capture as
     * {@code PAYER_ACTION_REQUIRED} (confirmed) or {@code UNKNOWN_REQUIRES_RECONCILIATION} (pending).
     */
    public void recordAuthorization(UUID paymentId, String authorizationReference, boolean confirmed) {
        db.sql("""
                        UPDATE payment_transaction
                        SET psp_authorization_reference = coalesce(psp_authorization_reference, ?),
                            authorized_at = CASE WHEN ? THEN coalesce(authorized_at, now()) ELSE authorized_at END,
                            status = CASE WHEN ? THEN 'PAYER_ACTION_REQUIRED' ELSE 'UNKNOWN_REQUIRES_RECONCILIATION' END,
                            failure_code = NULL, failure_message = NULL, updated_at = now()
                        WHERE payment_id = ? AND NOT winner AND psp_capture_reference IS NULL
                          AND status IN ('PAYER_ACTION_REQUIRED', 'UNKNOWN_REQUIRES_RECONCILIATION')""")
                .params(authorizationReference, confirmed, confirmed, paymentId).update();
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

    /** A verified capture: {@code SUCCEEDED} for pay-now, {@code CAPTURED_HELD} for escrow (M2-41). */
    public void succeed(UUID paymentId, PaymentStatus status, String captureReference, long gatewayAmountMinor,
                        String gatewayCurrency, Instant capturedAt, boolean winner, FailureCause note) {
        db.sql("""
                        UPDATE payment_transaction
                        SET status = ?, psp_capture_reference = ?, gateway_amount_minor = ?,
                            gateway_currency = ?, captured_at = ?, winner = ?, failure_code = ?, failure_message = ?,
                            updated_at = now()
                        WHERE payment_id = ?""")
                .params(status.name(), captureReference, gatewayAmountMinor, gatewayCurrency, utc(capturedAt), winner,
                        note == null ? null : note.code(), note == null ? null : note.message(), paymentId)
                .update();
    }

    /** A full PP-09 refund ended: {@code REFUND_PENDING -> REFUNDED | REFUND_FAILED} (M2-40). */
    public void finishRefund(UUID paymentId, boolean refunded) {
        db.sql("""
                        UPDATE payment_transaction SET status = ?, updated_at = now()
                        WHERE payment_id = ? AND status = 'REFUND_PENDING'""")
                .params(refunded ? "REFUNDED" : "REFUND_FAILED", paymentId).update();
    }

    /** Stores the PSP's payer ID the first time PayPal shows it (M2-40: the receiver of a RETURN_PAYOUT). */
    public void recordPayer(UUID paymentId, String payerReference) {
        db.sql("UPDATE payment_transaction SET payer_reference = ? WHERE payment_id = ? AND payer_reference IS NULL")
                .params(payerReference, paymentId).update();
    }

    /**
     * Closes attempts nobody approved before {@code payBy}. Rows with a capture request are skipped: PayPal may
     * have charged them, so they settle through capture or reconciliation instead. Escrow rows with an authorize
     * request are skipped too: PayPal may hold an authorization that only {@code SettlementService} voids.
     */
    public List<UUID> expireUnapproved(Instant now, FailureCause cause) {
        return db.sql("""
                        UPDATE payment_transaction
                        SET status = 'EXPIRED', failure_code = ?, failure_message = ?, updated_at = now()
                        WHERE status IN ('CREATED', 'PAYER_ACTION_REQUIRED') AND capture_requested_at IS NULL
                          AND authorize_requested_at IS NULL AND psp_authorization_reference IS NULL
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
                rs.getString("fx_quote_id"),
                rs.getString("payer_reference"),
                CaptureMode.valueOf(rs.getString("capture_mode")),
                rs.getString("psp_authorization_reference"),
                instant(rs, "authorize_requested_at"),
                instant(rs, "authorized_at"));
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
