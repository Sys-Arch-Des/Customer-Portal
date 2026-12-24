package vn.rmit.roomscanner.cp.booking.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import vn.rmit.roomscanner.cp.booking.repository.OrderRepository.Stay;

class BookingListTests {
    private final Stay stay = new Stay(UUID.randomUUID(), "b1", "BOOKING_ACCEPTED", "platform-14",
            "p1", "Pine House", LocalDate.parse("2026-12-01"), LocalDate.parse("2026-12-03"),
            "APPROVED", "ELIGIBLE", OffsetDateTime.parse("2026-12-01T00:00:00+07:00"), "Asia/Ho_Chi_Minh");

    @Test
    void eligibilityTakesPrecedenceUntilReviewedAndCheckoutIsExclusiveInPropertyTime() {
        Instant eligible = stay.reviewEligibleFrom().toInstant();
        Instant checkout = Instant.parse("2026-12-02T17:00:00Z");
        assertThat(BookingList.item(stay, eligible.minusSeconds(1), false).group()).isEqualTo("PENDING_AND_ACTIVE");
        assertThat(BookingList.item(stay, eligible, false).group()).isEqualTo("NOT_REVIEWED");
        assertThat(BookingList.item(stay, checkout, false).group()).isEqualTo("NOT_REVIEWED");
        assertThat(BookingList.item(stay, checkout.minusSeconds(1), true).group()).isEqualTo("PENDING_AND_ACTIVE");
        assertThat(BookingList.item(stay, checkout, true).group()).isEqualTo("PAST");
    }
}
