package vn.rmit.roomscanner.cp.booking.repository;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** HTTP-21 reads one owned order, including orders still waiting for payment or PP. */
@Repository
public class BookingDetailsRepository {
    public record Details(UUID orderId, String orderStatus, UUID paymentId, String bookingId,
                          String reservationStatus, String providerName, String roomName,
                          LocalDate checkIn, LocalDate checkOut, int quantity, int adults, int children,
                          String cancellationStatus, String refusalCode, String customerReturnStatus) {}

    private final JdbcClient db;

    public BookingDetailsRepository(JdbcClient db) {
        this.db = db;
    }

    public Optional<Details> find(UUID customer, UUID orderId) {
        // The M2-40 migration adds the cancellation table and PP payment mirror together.
        // Until it lands there is no return outcome to report, even for a cancelled stay.
        boolean mirror = db.sql("SELECT to_regclass('booking_cancellation') IS NOT NULL")
                .query(Boolean.class).single();
        // HTTP-22 may replay the original acceptance. Read the decision and reason from the same request.
        String outcomes = mirror ? """
                c.status AS cancellation_status, c.refusal_code, o.return_payout_status AS customer_return_status
                """ : "NULL::text AS cancellation_status, NULL::text AS refusal_code, NULL::text AS customer_return_status";
        String latest = mirror ? """
                LEFT JOIN LATERAL (
                    SELECT status, refusal_code FROM booking_cancellation
                    WHERE order_id = o.booking_id AND customer_id = o.customer_id
                    ORDER BY created_at DESC, cancellation_id DESC LIMIT 1
                ) c ON true
                """ : "";
        return db.sql("""
                SELECT o.booking_id AS order_id, o.status AS order_status, o.payment_id,
                       o.pp_reservation_id AS booking_id, o.pp_reservation_status AS reservation_status,
                       o.provider_name, o.room_name, o.check_in_date AS check_in, o.check_out_date AS check_out,
                       o.room_quantity AS quantity, o.adult_count AS adults, o.child_count AS children, %s
                FROM booking_order o
                %s
                WHERE o.customer_id = ? AND o.booking_id = ?
                """.formatted(outcomes, latest)).params(customer, orderId).query(Details.class).optional();
    }
}
