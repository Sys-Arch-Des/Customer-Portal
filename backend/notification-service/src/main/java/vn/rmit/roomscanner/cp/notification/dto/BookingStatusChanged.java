package vn.rmit.roomscanner.cp.notification.dto;

import java.time.LocalDate;
import java.util.UUID;

/* Payload of {@code booking.status.changed} (contract §8.16), limited to the fields Notification uses.
 * {@code returnStatus} (M2-40) is optional: the customer's return payment after a cancellation, null when unknown or
 * sent by an older Booking.
 */
public record BookingStatusChanged(String bookingId, UUID customerId, String providerName, LocalDate checkIn,
                                   LocalDate checkOut, Money total, String status, Long reservationVersion,
                                   String returnStatus) {
    // {@code amount} is in minor units.
    public record Money(Long amount, String currency) {
    }

    private static final int MAX_BOOKING_ID = 64; // the column length

    // Only {@code providerName} may be missing.
    public boolean isValid() {
        return bookingId != null && bookingId.length() <= MAX_BOOKING_ID && customerId != null
                && checkIn != null && checkOut != null && total != null && total.amount() != null
                && total.currency() != null && status != null && reservationVersion != null;
    }

    public BookingDetails details() {
        return new BookingDetails(bookingId, customerId, providerName, checkIn, checkOut, total.amount(),
                total.currency());
    }
}
