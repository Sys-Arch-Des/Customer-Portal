package vn.rmit.roomscanner.cp.booking.domain;

/** CP's view of one PP-08 quote request and its inventory hold. */
public enum QuoteStatus {
    /** Sent or about to be sent; no definitive PP answer yet. */
    REQUESTED,
    /** PP holds the rooms until {@code expiresAt}. */
    HELD,
    /** PP gave a definitive rejection, kept in {@code error_code}. */
    UNAVAILABLE,
    /** No reply after every resend. PP may still hold rooms; a retry with the same ID settles it. */
    UNKNOWN,
    /** PP-10 queued after explicit abandonment or definitive closure. */
    RELEASE_REQUESTED,
    RELEASED,
    EXPIRED,
    /** PP reported that the hold became a reservation. */
    CONVERTED
}
