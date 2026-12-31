package vn.rmit.roomscanner.cp.booking.repository;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import vn.rmit.roomscanner.cp.booking.domain.OrderStatus;

/**
 * {@code booking_order} after checkout (M2-30): the verified payment, PP-04, PP-06b, the CP-01 reservation snapshot
 * and the one refund after a definitive rejection. Callers hold a transaction; every move is guarded by the status
 * it starts from, so a late or repeated message never moves an order twice.
 */
@Repository
public class PaidOrderRepository {

    public record PaidOrder(UUID orderId, UUID customerId, String platformCode, OrderStatus status, Instant closedAt,
                            UUID quoteRequestId, String quoteId, String providerId, String branchId, String roomId,
                            String providerName, String roomName, String membership, LocalDate checkIn,
                            LocalDate checkOut, int quantity, int adults, int children, String currency,
                            long totalMinor, String paymentProvider, UUID paymentId, String captureReference,
                            String merchantReference, Long gatewayAmountMinor, String gatewayCurrency, Instant paidAt,
                            String reservationId, String reservationStatus, long reservationVersion,
                            String rejectionCode, String compensationOperationId, int reconcileAttempts,
                            int compensationAttempts, BigDecimal fxRate, String fxQuoteId, String ppPaymentStatus,
                            String returnPayoutStatus, String paymentStatus) {
    }

    /**
     * The payment mirror of the newest applied snapshot (PP v0.6 §4.5). Values PP may send but CP's column does
     * not allow are dropped by the caller before they get here.
     */
    public record PaymentMirror(String paymentStatus, String returnPayoutStatus, String returnPayoutReference,
                                String refundReference) {
    }

    /** The winner Payment reported (payment.attempt.succeeded), with the rate it locked for a VND quote (D28). */
    public record VerifiedPayment(UUID paymentId, String captureReference, String merchantReference,
                                  long gatewayAmountMinor, String gatewayCurrency, Instant paidAt, BigDecimal fxRate,
                                  String fxQuoteId, String paymentStatus) {
    }

    /** A reservation snapshot that passed the version check. */
    public record Reservation(String reservationId, String status, long version, String reviewEligibility,
                              Instant reviewEligibleFrom, String propertyTimeZone) {
    }

    private static final String COLUMNS = """
            booking_id, customer_id, platform_code, status, closed_at, final_quote_request_id, pp_quote_id,
            pp_provider_id, pp_branch_id, pp_room_id, provider_name, room_name, membership_tier, check_in_date,
            check_out_date, room_quantity, adult_count, child_count, currency, total_minor, payment_provider,
            payment_id, payment_capture_reference, payment_merchant_reference, gateway_amount_minor,
            gateway_currency, paid_at, pp_reservation_id, pp_reservation_status, last_pp_outcome_version,
            rejection_code, compensation_operation_id, reconcile_attempts, compensation_attempts, fx_rate,
            fx_quote_id, pp_payment_status, return_payout_status, payment_status""";

    private final JdbcClient db;

    public PaidOrderRepository(JdbcClient db) {
        this.db = db;
    }

    public Optional<PaidOrder> lock(UUID orderId) {
        return db.sql("SELECT " + COLUMNS + " FROM booking_order WHERE booking_id = ? FOR UPDATE")
                .param(orderId).query(PaidOrderRepository::map).optional();
    }

    /** The order without a lock, for reads such as Payment's binding check. */
    public Optional<PaidOrder> find(UUID orderId) {
        return db.sql("SELECT " + COLUMNS + " FROM booking_order WHERE booking_id = ?")
                .param(orderId).query(PaidOrderRepository::map).optional();
    }

    /** The customer's order that PP accepted as reservation {@code bookingId}, locked (HTTP-22). */
    public Optional<PaidOrder> lockByReservation(UUID customerId, String bookingId) {
        return db.sql("SELECT " + COLUMNS + """
                 FROM booking_order WHERE customer_id = ? AND pp_reservation_id = ?
                ORDER BY created_at LIMIT 1 FOR UPDATE""")
                .params(customerId, bookingId).query(PaidOrderRepository::map).optional();
    }

    /** Stores the payment mirror that came with a snapshot {@link #applyReservation} has just applied. */
    public void applyPaymentMirror(UUID orderId, PaymentMirror mirror) {
        db.sql("""
                UPDATE booking_order SET pp_payment_status = ?, return_payout_status = ?, return_payout_reference = ?,
                    refund_reference = ?, payment_mirror_at = now(), updated_at = now()
                WHERE booking_id = ?
                """).params(mirror.paymentStatus(), mirror.returnPayoutStatus(), mirror.returnPayoutReference(),
                        mirror.refundReference(), orderId).update();
    }

    /**
     * Moves the order and records the move. Returns false when the order is no longer in {@code from}
     * (another worker or message moved it first).
     */
    public boolean move(UUID orderId, OrderStatus from, OrderStatus to, String reason, String sourceMessageId) {
        from.moveTo(to);
        int moved = db.sql("""
                UPDATE booking_order SET status = ?, version = version + 1, updated_at = now()
                WHERE booking_id = ? AND status = ?
                """).params(to.name(), orderId, from.name()).update();
        if (moved == 1) {
            history(orderId, from.name(), to.name(), "SYSTEM", reason, sourceMessageId, null);
        }
        return moved == 1;
    }

    /** Stores the winner on a payable order and moves it to PAYMENT_VERIFIED. */
    public boolean verifyPayment(UUID orderId, VerifiedPayment payment, String sourceMessageId) {
        int updated = db.sql("""
                UPDATE booking_order SET payment_id = ?, payment_capture_reference = ?, payment_merchant_reference = ?,
                    gateway_amount_minor = ?, gateway_currency = ?, paid_at = ?,
                    fx_rate = ?, fx_quote_id = ?, payment_status = ?,
                    status = 'PAYMENT_VERIFIED', version = version + 1, updated_at = now()
                WHERE booking_id = ? AND status = 'PAYMENT_PENDING' AND closed_at IS NULL
                """).params(payment.paymentId(), payment.captureReference(), payment.merchantReference(),
                        payment.gatewayAmountMinor(), payment.gatewayCurrency(), utc(payment.paidAt()),
                        payment.fxRate(), payment.fxQuoteId(), payment.paymentStatus(), orderId)
                .update();
        if (updated == 1) {
            history(orderId, "PAYMENT_PENDING", "PAYMENT_VERIFIED", "SYSTEM", "Winning payment verified by Payment",
                    sourceMessageId, null);
        }
        return updated == 1;
    }

    /**
     * Adopts a newer reservation snapshot. Returns false for an older or equal reservationVersion. A snapshot without
     * {@code propertyTimeZone} or {@code reviewEligibleFrom} (a PP-05 reply carries neither) keeps the stored value.
     */
    public boolean applyReservation(UUID orderId, Reservation reservation, String previousStatus, String channelMessageId) {
        int updated = db.sql("""
                UPDATE booking_order SET pp_reservation_id = ?, pp_reservation_status = ?, last_pp_outcome_version = ?,
                    pp_review_eligibility = ?,
                    pp_review_eligible_from = COALESCE(?, pp_review_eligible_from),
                    pp_property_time_zone = COALESCE(?, pp_property_time_zone),
                    version = version + 1, updated_at = now()
                WHERE booking_id = ? AND last_pp_outcome_version < ?
                    AND (pp_reservation_id IS NULL OR pp_reservation_id = ?)
                """).params(reservation.reservationId(), reservation.status(), reservation.version(),
                        reservation.reviewEligibility(), utc(reservation.reviewEligibleFrom()),
                        reservation.propertyTimeZone(), orderId, reservation.version(), reservation.reservationId())
                .update();
        if (updated == 1) {
            history(orderId, previousStatus, reservation.status(), "SYSTEM",
                    "PP reservation snapshot v" + reservation.version(), channelMessageId, reservation.version());
        }
        return updated == 1;
    }

    /** PP-04 had no definitive answer: reconcile now, then with backoff. */
    public void scheduleReconcile(UUID orderId, Instant at) {
        db.sql("UPDATE booking_order SET reconcile_next_at = ?, updated_at = now() WHERE booking_id = ?")
                .params(utc(at), orderId).update();
    }

    /** Orders whose reconciliation is due, locked so only one instance asks PP-06b. */
    public List<UUID> lockDueReconciliations(Instant now, int limit) {
        return db.sql("""
                SELECT booking_id FROM booking_order
                WHERE status = 'RECONCILIATION_REQUIRED' AND reconcile_next_at <= ?
                ORDER BY reconcile_next_at LIMIT ? FOR UPDATE SKIP LOCKED
                """).params(utc(now), limit).query(UUID.class).list();
    }

    public void reconcileAsked(UUID orderId, Instant next) {
        db.sql("""
                UPDATE booking_order SET reconcile_attempts = reconcile_attempts + 1, reconcile_next_at = ?,
                    updated_at = now() WHERE booking_id = ?
                """).params(utc(next), orderId).update();
    }

    /** The rejection is definitive. Leave the order rejected for operators, outside both retry queues. */
    public void flagCaptureConflict(UUID orderId) {
        int updated = db.sql("""
                UPDATE booking_order SET rejection_code = 'CAPTURE_ALREADY_USED',
                    reconcile_next_at = NULL, compensation_next_at = NULL
                WHERE booking_id = ? AND status = 'BOOKING_REJECTED'
                """).param(orderId).update();
        if (updated != 1) {
            throw new IllegalStateException("Cannot record capture conflict for order " + orderId);
        }
    }

    /** BOOKING_REJECTED → COMPENSATION_PENDING with the stable refund operation, due now. */
    public boolean startCompensation(UUID orderId, String rejectionCode, String operationId) {
        int updated = db.sql("""
                UPDATE booking_order SET rejection_code = ?, compensation_operation_id = ?,
                    compensation_next_at = now(), reconcile_next_at = NULL, status = 'COMPENSATION_PENDING',
                    version = version + 1, updated_at = now()
                WHERE booking_id = ? AND status = 'BOOKING_REJECTED'
                """).params(rejectionCode, operationId, orderId).update();
        if (updated == 1) {
            history(orderId, "BOOKING_REJECTED", "COMPENSATION_PENDING", "SYSTEM",
                    "Refund once after PP " + rejectionCode, null, null);
        }
        return updated == 1;
    }

    /** Exclude capture conflicts queued by earlier releases, even when their lease expires. */
    public List<UUID> claimDueCompensations(Instant now, java.time.Duration lease, int limit) {
        return db.sql("""
                UPDATE booking_order SET compensation_next_at = ?, compensation_attempts = compensation_attempts + 1
                WHERE booking_id IN (
                    SELECT booking_id FROM booking_order
                    WHERE status = 'COMPENSATION_PENDING' AND compensation_next_at <= ?
                      AND rejection_code IS DISTINCT FROM 'CAPTURE_ALREADY_USED'
                    ORDER BY compensation_next_at LIMIT ? FOR UPDATE SKIP LOCKED)
                RETURNING booking_id
                """).params(utc(now.plus(lease)), utc(now), limit).query(UUID.class).list();
    }

    public void compensationRetryAt(UUID orderId, Instant at, String failure) {
        db.sql("""
                UPDATE booking_order SET compensation_next_at = ?, compensation_failure = ?, updated_at = now()
                WHERE booking_id = ? AND status = 'COMPENSATION_PENDING'
                """).params(utc(at), failure, orderId).update();
    }

    /** COMPENSATION_PENDING → COMPENSATED or COMPENSATION_FAILED with Payment's final answer. */
    public boolean finishCompensation(UUID orderId, boolean refunded, String reference, String failure) {
        String to = refunded ? "COMPENSATED" : "COMPENSATION_FAILED";
        int updated = db.sql("""
                UPDATE booking_order SET status = ?, compensation_reference = ?, compensation_failure = ?,
                    compensation_next_at = NULL, version = version + 1, updated_at = now()
                WHERE booking_id = ? AND status = 'COMPENSATION_PENDING'
                """).params(to, reference, failure, orderId).update();
        if (updated == 1) {
            history(orderId, "COMPENSATION_PENDING", to, "SYSTEM",
                    refunded ? "Refund confirmed by Payment" : "Refund failed: " + failure, null, null);
        }
        return updated == 1;
    }

    private void history(UUID orderId, String from, String to, String actor, String reason, String messageId,
                         Long ppVersion) {
        db.sql("""
                INSERT INTO booking_status_history (booking_id, from_status, to_status, actor, reason, source_channel,
                    source_message_id, pp_outcome_version)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (source_channel, source_message_id) DO NOTHING
                """).params(orderId, from, to, actor, reason == null ? null
                        : reason.length() > 255 ? reason.substring(0, 255) : reason,
                        messageId == null ? null : "SQUAD_PP", messageId == null ? null
                        : messageId.length() > 64 ? messageId.substring(0, 64) : messageId, ppVersion)
                .update();
    }

    private static PaidOrder map(ResultSet rs, int row) throws SQLException {
        return new PaidOrder(rs.getObject("booking_id", UUID.class), rs.getObject("customer_id", UUID.class),
                rs.getString("platform_code"), OrderStatus.valueOf(rs.getString("status")),
                instant(rs, "closed_at"), rs.getObject("final_quote_request_id", UUID.class),
                rs.getString("pp_quote_id"), rs.getString("pp_provider_id"), rs.getString("pp_branch_id"),
                rs.getString("pp_room_id"), rs.getString("provider_name"), rs.getString("room_name"),
                rs.getString("membership_tier"), rs.getObject("check_in_date", LocalDate.class),
                rs.getObject("check_out_date", LocalDate.class), rs.getInt("room_quantity"), rs.getInt("adult_count"),
                rs.getInt("child_count"), rs.getString("currency"), rs.getLong("total_minor"),
                rs.getString("payment_provider"), rs.getObject("payment_id", UUID.class),
                rs.getString("payment_capture_reference"), rs.getString("payment_merchant_reference"),
                rs.getObject("gateway_amount_minor", Long.class), rs.getString("gateway_currency"),
                instant(rs, "paid_at"), rs.getString("pp_reservation_id"), rs.getString("pp_reservation_status"),
                rs.getLong("last_pp_outcome_version"), rs.getString("rejection_code"),
                rs.getString("compensation_operation_id"), rs.getInt("reconcile_attempts"),
                rs.getInt("compensation_attempts"), rate(rs.getBigDecimal("fx_rate")), rs.getString("fx_quote_id"),
                rs.getString("pp_payment_status"), rs.getString("return_payout_status"), rs.getString("payment_status"));
    }

    /** 25400.00000000 → 25400: PP-04 sends the rate as a plain JSON number. */
    private static BigDecimal rate(BigDecimal stored) {
        if (stored == null) {
            return null;
        }
        BigDecimal stripped = stored.stripTrailingZeros();
        return stripped.scale() < 0 ? stripped.setScale(0) : stripped;
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
