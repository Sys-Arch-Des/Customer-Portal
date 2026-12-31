package vn.rmit.roomscanner.cp.booking.repository;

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
import vn.rmit.roomscanner.cp.booking.repository.QuoteRepository.QuoteRecord;

/** {@code booking_order} and its {@code booking_status_history}. Callers hold a transaction. */
@Repository
public class OrderRepository {

    public record OrderRecord(UUID orderId, UUID customerId, String quoteId, OrderStatus status, String currency,
                              long totalMinor, Instant quoteExpiresAt, String paymentProvider, UUID paymentId,
                              Instant closedAt, String closeReason, String platformCode, String providerId,
                              java.time.LocalDate checkIn) {

        public boolean closed() {
            return closedAt != null;
        }
    }

    public record Stay(UUID orderId, String bookingId, String orderStatus, String platformId, String providerId,
                       String providerName, LocalDate checkIn, LocalDate checkOut, String reservationStatus,
                       String reviewEligibilityStatus, OffsetDateTime reviewEligibleFrom, String propertyTimeZone,
                       boolean reviewed) {}

    /** One row per accepted reservation or definitive rejection. Never return unpaid or uncertain orders. */
    public List<Stay> stays(UUID customer, UUID cursor, int limit) {
        String seek = cursor == null ? "" : """
                AND (created_at, booking_id) < (SELECT created_at, booking_id FROM booking_order
                    WHERE customer_id = :customer AND booking_id = :cursor)
                """;
        var query = db.sql("""
                SELECT booking_id AS order_id, pp_reservation_id AS booking_id, status AS order_status,
                    platform_code AS platform_id, pp_provider_id AS provider_id,
                    COALESCE(NULLIF(TRIM(provider_name), ''), pp_provider_id) AS provider_name,
                    check_in_date AS check_in, check_out_date AS check_out, pp_reservation_status AS reservation_status,
                    pp_review_eligibility AS review_eligibility_status, pp_review_eligible_from AS review_eligible_from,
                    pp_property_time_zone AS property_time_zone,
                    EXISTS (SELECT 1 FROM booking_active_review a
                            WHERE a.customer_id = o.customer_id::text AND a.platform_id = o.platform_code
                              AND a.booking_id = o.pp_reservation_id AND a.active) AS reviewed
                FROM booking_order o
                WHERE customer_id = :customer AND status IN ('BOOKING_ACCEPTED', 'BOOKING_REJECTED',
                    'COMPENSATION_PENDING', 'COMPENSATED', 'COMPENSATION_FAILED')
                %s
                ORDER BY created_at DESC, o.booking_id DESC LIMIT :count
                """.formatted(seek)).param("customer", customer).param("count", limit);
        if (cursor != null) query.param("cursor", cursor);
        return query.query(Stay.class).list();
    }

    private final JdbcClient db;

    public OrderRepository(JdbcClient db) {
        this.db = db;
    }

    /** Creates the order for a held quote in {@link OrderStatus#PAYMENT_PENDING} and records the first status. */
    public void create(UUID orderId, QuoteRecord quote, String originPlatform, String paymentProvider) {
        db.sql("""
                INSERT INTO booking_order (booking_id, customer_id, origin_platform, platform_code, fulfilment_route,
                    final_quote_request_id, pp_quote_id, pp_provider_id, pp_branch_id, pp_room_id, membership_tier,
                    pp_discount_package_id, check_in_date, check_out_date, room_quantity, adult_count, child_count,
                    currency, subtotal_minor, discount_minor, total_minor, quote_expires_at, payment_provider, status,
                    provider_name, room_name)
                SELECT ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'PAYMENT_PENDING',
                    q.provider_name, q.room_name
                FROM booking_quote q WHERE q.quote_request_id = ?
                """).params(orderId, quote.customerId(), originPlatform, quote.platformCode(),
                        quote.fulfilmentRoute(), quote.quoteRequestId(), quote.quoteId(), quote.providerId(),
                        quote.branchId(), quote.roomId(), quote.membership(), quote.discountPackageId(),
                        quote.checkIn(), quote.checkOut(), quote.quantity(), quote.adults(), quote.children(),
                        quote.currency(), quote.subtotalMinor(), quote.discountMinor(), quote.totalMinor(),
                        OffsetDateTime.ofInstant(quote.expiresAt(), ZoneOffset.UTC), paymentProvider,
                        quote.quoteRequestId())
                .update();
        db.sql("""
                INSERT INTO booking_status_history (booking_id, from_status, to_status, actor, reason)
                VALUES (?, NULL, 'PAYMENT_PENDING', 'CUSTOMER', 'Order created from quote')
                """).param(orderId).update();
    }

    public Optional<OrderRecord> find(UUID orderId) {
        return db.sql(SELECT + " WHERE booking_id = ?").param(orderId).query(this::map).optional();
    }

    public Optional<OrderRecord> findByQuoteId(String quoteId) {
        return db.sql(SELECT + " WHERE pp_quote_id = ?").param(quoteId).query(this::map).optional();
    }

    /** Links the first payment attempt once; a later attempt never replaces it here. */
    public void attachPayment(UUID orderId, UUID paymentId) {
        db.sql("""
                UPDATE booking_order SET payment_id = ?, version = version + 1, updated_at = now()
                WHERE booking_id = ? AND payment_id IS NULL
                """).params(paymentId, orderId).update();
    }

    /**
     * Closes an unpaid order after Payment's definitive refusal. Its status stays {@code PAYMENT_PENDING}
     * (contract §8.10 has no closed status); {@code closed_at} records that no payment can follow.
     */
    public void close(UUID orderId, String reason) {
        db.sql("""
                UPDATE booking_order SET closed_at = now(), close_reason = ?, version = version + 1, updated_at = now()
                WHERE booking_id = ? AND closed_at IS NULL AND payment_id IS NULL AND status = 'PAYMENT_PENDING'
                """).params(reason, orderId).update();
    }

    private static final String SELECT = """
            SELECT booking_id, customer_id, pp_quote_id, status, currency, total_minor, quote_expires_at,
                payment_provider, payment_id, closed_at, close_reason, platform_code, pp_provider_id, check_in_date
            FROM booking_order""";

    private OrderRecord map(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        OffsetDateTime closedAt = rs.getObject("closed_at", OffsetDateTime.class);
        return new OrderRecord(rs.getObject("booking_id", UUID.class), rs.getObject("customer_id", UUID.class),
                rs.getString("pp_quote_id"), OrderStatus.valueOf(rs.getString("status")), rs.getString("currency"),
                rs.getLong("total_minor"), rs.getObject("quote_expires_at", OffsetDateTime.class).toInstant(),
                rs.getString("payment_provider"), rs.getObject("payment_id", UUID.class),
                closedAt == null ? null : closedAt.toInstant(), rs.getString("close_reason"),
                rs.getString("platform_code"), rs.getString("pp_provider_id"),
                rs.getObject("check_in_date", java.time.LocalDate.class));
    }
}
