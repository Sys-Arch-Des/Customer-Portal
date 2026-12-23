package vn.rmit.roomscanner.cp.notification.repository;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

//{@code booking_status_seen}: the latest reservation version handled for each booking.
@Repository
public class BookingStatusRepository {
    private final JdbcClient db;

    public BookingStatusRepository(JdbcClient db) {
        this.db = db;
    }

    // @return false when this version, or a newer one, was handled before
    public boolean advance(String bookingId, long reservationVersion) {
        return db.sql("""
                INSERT INTO booking_status_seen (booking_id, reservation_version) VALUES (:bookingId, :version)
                ON CONFLICT (booking_id) DO UPDATE SET reservation_version = EXCLUDED.reservation_version
                WHERE booking_status_seen.reservation_version < EXCLUDED.reservation_version
                """)
                .param("bookingId", bookingId)
                .param("version", reservationVersion)
                .update() == 1;
    }
}
