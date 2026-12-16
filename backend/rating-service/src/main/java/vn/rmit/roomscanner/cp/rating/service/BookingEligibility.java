package vn.rmit.roomscanner.cp.rating.service;

import java.time.Instant;
import java.time.OffsetDateTime;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import vn.rmit.roomscanner.cp.rating.domain.ReviewException;

/** M2-24 stub. Only a trusted projection can establish ownership and property-local eligibility. */
@Component
public class BookingEligibility {
    private final JdbcClient directory;

    public BookingEligibility(JdbcClient directory) {
        this.directory = directory;
    }

    public record Stay(String customerId, String platformId, String providerId, String providerName,
                       String reservationStatus, String eligibilityStatus, OffsetDateTime reviewEligibleFrom,
                       long reservationVersion) {
        public void verify(String customer, String platform, String provider, Instant now) {
            if (!customerId.equals(customer) || !platformId.equals(platform) || !providerId.equals(provider)) {
                throw unavailable();
            }
            if ("CANCELLED".equals(reservationStatus) || "REJECTED".equals(reservationStatus)
                    || "NOT_ELIGIBLE".equals(eligibilityStatus)) {
                throw ineligible();
            }
            if (!("APPROVED".equals(reservationStatus) || "COMPLETED".equals(reservationStatus))
                    || !"ELIGIBLE".equals(eligibilityStatus) || reviewEligibleFrom == null) {
                throw unavailable();
            }
            if (now.isBefore(reviewEligibleFrom.toInstant())) throw ineligible();
        }

        private ReviewException unavailable() {
            return new ReviewException(503, "REVIEW_EVIDENCE_UNAVAILABLE", "Stay verification is unavailable.");
        }

        private ReviewException ineligible() {
            return new ReviewException(409, "REVIEW_NOT_ELIGIBLE", "This stay is not eligible for a review.");
        }
    }

    public Stay require(String booking, String customer, String platform, String provider) {
        Stay stay = directory.sql("SELECT * FROM review_eligibility WHERE source_booking_id = ?")
                .param(booking).query(Stay.class).optional()
                .orElseThrow(() -> new ReviewException(503, "BOOKING_PROJECTION_NOT_READY",
                        "Booking details are not yet available."));
        stay.verify(customer, platform, provider, Instant.now());
        return stay;
    }
}
