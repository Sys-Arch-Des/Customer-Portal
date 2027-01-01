package vn.rmit.roomscanner.cp.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;

import vn.rmit.roomscanner.cp.booking.domain.BookingException;
import vn.rmit.roomscanner.cp.booking.dto.Bookings.QuoteRequest;

/** M2-67: HTTP-18 refuses past check-in dates (across supported cities) and stays over 30 nights (D25). */
class StayDatesTests {

    // Midnight in Los Angeles in winter.
    private static final Clock LA_MIDNIGHT = Clock.fixed(Instant.parse("2027-01-10T08:00:00Z"), ZoneOffset.UTC);

    @Test
    void checkInCutoffTracksLosAngelesMidnightInWinterAndSummer() {
        for (String midnight : new String[]{"2027-01-10T08:00:00Z", "2027-07-10T07:00:00Z"}) {
            var clock = java.time.Clock.fixed(java.time.Instant.parse(midnight).minusSeconds(1), java.time.ZoneOffset.UTC);
            assertThat(StayDates.today(clock).getDayOfMonth()).isEqualTo(9);
            clock = java.time.Clock.offset(clock, java.time.Duration.ofSeconds(1));
            assertThat(StayDates.today(clock).getDayOfMonth()).isEqualTo(10);
        }
    }

    @Test
    void checkInTodayInLosAngelesIsAllowed() {
        assertThat(QuoteService.validate(stay("2027-01-10", "2027-01-11"), LA_MIDNIGHT).checkIn())
                .isEqualTo(LocalDate.parse("2027-01-10"));
    }

    @Test
    void checkInBeforeTodayIsRefusedWith422OnCheckIn() {
        assertThatThrownBy(() -> QuoteService.validate(stay("2027-01-09", "2027-01-11"), LA_MIDNIGHT))
                .isInstanceOfSatisfying(BookingException.class, e -> {
                    assertThat(e.status().value()).isEqualTo(422);
                    assertThat(e.code()).isEqualTo("VALIDATION_ERROR");
                    assertThat(e.fieldErrors()).extracting(BookingException.FieldError::field).containsExactly("checkIn");
                });
    }

    @Test
    void thirtyNightsIsAllowedAndThirtyOneIsRefusedOnCheckOut() {
        assertThat(QuoteService.validate(stay("2027-01-10", "2027-02-09"), LA_MIDNIGHT)).isNotNull();
        assertThatThrownBy(() -> QuoteService.validate(stay("2027-01-10", "2027-02-10"), LA_MIDNIGHT))
                .isInstanceOfSatisfying(BookingException.class, e -> {
                    assertThat(e.status().value()).isEqualTo(422);
                    assertThat(e.fieldErrors()).extracting(BookingException.FieldError::field).containsExactly("checkOut");
                });
    }

    private static QuoteRequest stay(String checkIn, String checkOut) {
        return new QuoteRequest(null, "room-1", LocalDate.parse(checkIn), LocalDate.parse(checkOut), 1, 2, 0);
    }
}
