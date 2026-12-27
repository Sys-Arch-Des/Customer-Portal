package vn.rmit.roomscanner.cp.booking.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import vn.rmit.roomscanner.cp.booking.repository.OrderRepository.Stay;

class BookingListTests {
    private final Stay stay = new Stay(UUID.randomUUID(), "b1", "BOOKING_ACCEPTED", "platform-14",
            "p1", "Pine House", LocalDate.parse("2026-12-01"), LocalDate.parse("2026-12-03"),
            "APPROVED", "ELIGIBLE", OffsetDateTime.parse("2026-12-01T00:00:00+07:00"), "Asia/Ho_Chi_Minh", false);

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "ICT", "Vietnam"})
    void missingOrUnreadableZoneUsesTheVietnamAndThailandCheckoutBoundary(String zone) {
        Stay pending = pendingStay(zone);
        Instant checkout = Instant.parse("2026-12-02T17:00:00Z");
        assertThat(BookingList.item(pending, checkout.minusSeconds(1), false).group()).isEqualTo("PENDING_AND_ACTIVE");
        assertThat(BookingList.item(pending, checkout, false).group()).isEqualTo("PAST");
    }

    @Test
    void aValidPropertyZoneStillDeterminesCheckout() {
        assertThat(BookingList.item(pendingStay("UTC"), Instant.parse("2026-12-02T17:00:00Z"), false).group())
                .isEqualTo("PENDING_AND_ACTIVE");
    }

    private Stay pendingStay(String zone) {
        return new Stay(stay.orderId(), stay.bookingId(), stay.orderStatus(), stay.platformId(),
                stay.providerId(), stay.providerName(), stay.checkIn(), stay.checkOut(),
                "PENDING", "NOT_ELIGIBLE", null, zone, false);
    }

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
