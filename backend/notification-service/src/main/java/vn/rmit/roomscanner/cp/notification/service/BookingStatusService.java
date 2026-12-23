package vn.rmit.roomscanner.cp.notification.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import vn.rmit.roomscanner.cp.notification.dto.BookingStatusChanged;
import vn.rmit.roomscanner.cp.notification.repository.BookingStatusRepository;

//Applies a booking status once per {@code (bookingId, reservationVersion)} and never goes back to an older one.
@Service
public class BookingStatusService {
    private static final Logger log = LoggerFactory.getLogger(BookingStatusService.class);

    private final BookingStatusRepository seen;
    private final BookingNotifications notifications;

    public BookingStatusService(BookingStatusRepository seen, BookingNotifications notifications) {
        this.seen = seen;
        this.notifications = notifications;
    }

    @Transactional
    public void apply(BookingStatusChanged event) {
        boolean confirmed = "CONFIRMED".equals(event.status());
        if (!confirmed && !"CANCELLED".equals(event.status())) {
            log.warn("Booking {} has status {}, which Notification does not handle", event.bookingId(), event.status());
            return;
        }
        if (!seen.advance(event.bookingId(), event.reservationVersion())) {
            log.info("Skipped booking {} version {}: already handled or older", event.bookingId(),
                    event.reservationVersion());
            return;
        }
        if (confirmed) {
            notifications.confirmed(event.details());
        } else {
            notifications.cancelled(event.details());
        }
    }
}
