package vn.rmit.roomscanner.cp.notification.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import vn.rmit.roomscanner.cp.notification.domain.TemplateCode;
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
            return;
        }
        // Repeated for each return update; the cancellation notification itself is stored once (dedup key).
        notifications.cancelled(event.details());
        TemplateCode outcome = returnTemplate(event.returnStatus());
        if (outcome != null) {
            notifications.returnOutcome(event.details(), outcome);
        }
    }

    // Final return outcomes the customer is told about. PENDING is part of the cancellation; the rest stays silent.
    static TemplateCode returnTemplate(String returnStatus) {
        if (returnStatus == null) {
            return null;
        }
        return switch (returnStatus) {
            case "SUCCEEDED" -> TemplateCode.BOOKING_RETURN_SUCCEEDED;
            case "FAILED" -> TemplateCode.BOOKING_RETURN_FAILED;
            case "UNSUPPORTED" -> TemplateCode.BOOKING_RETURN_UNSUPPORTED;
            default -> null;
        };
    }
}
