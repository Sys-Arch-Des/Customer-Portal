package vn.rmit.roomscanner.cp.notification.domain;

// Codes of the rows seeded in {@code notification_template}. The row decides the channel and the text.
public enum TemplateCode {
    BOOKING_CONFIRMED_EMAIL,
    BOOKING_CONFIRMED,
    BOOKING_CANCELLED,
    MEMBERSHIP_ACTIVATED_EMAIL,
    MEMBERSHIP_EXPIRED_EMAIL,
    // The return payment after a cancellation reached a final outcome (M2-40, V4).
    BOOKING_RETURN_SUCCEEDED,
    BOOKING_RETURN_FAILED,
    BOOKING_RETURN_UNSUPPORTED,
    EVENT_SUGGESTIONS,
}