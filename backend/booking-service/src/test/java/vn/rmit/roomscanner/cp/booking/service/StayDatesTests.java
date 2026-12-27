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

/** M2-67: HTTP-18 refuses past check-in dates (property time, UTC+7) and stays over 30 nights (D25). */
class StayDatesTests {

    // 17:30 UTC on 9 Jan is already 00:30 on 10 Jan in Vietnam and Thailand
    private static final Clock JUST_AFTER_VN_MIDNIGHT = Clock.fixed(Instant.parse("2027-01-09T17:30:00Z"), ZoneOffset.UTC);

    @Test
    void checkInTodayInPropertyTimeIsAllowedEvenWhileItIsStillYesterdayInUtc() {
        assertThat(QuoteService.validate(stay("2027-01-10", "2027-01-11"), JUST_AFTER_VN_MIDNIGHT).checkIn())
                .isEqualTo(LocalDate.parse("2027-01-10"));
    }

    @Test
    void checkInBeforeTodayIsRefusedWith422OnCheckIn() {
        assertThatThrownBy(() -> QuoteService.validate(stay("2027-01-09", "2027-01-11"), JUST_AFTER_VN_MIDNIGHT))
                .isInstanceOfSatisfying(BookingException.class, e -> {
                    assertThat(e.status().value()).isEqualTo(422);
                    assertThat(e.code()).isEqualTo("VALIDATION_ERROR");
                    assertThat(e.fieldErrors()).extracting(BookingException.FieldError::field).containsExactly("checkIn");
                });
    }

    @Test
    void thirtyNightsIsAllowedAndThirtyOneIsRefusedOnCheckOut() {
        assertThat(QuoteService.validate(stay("2027-01-10", "2027-02-09"), JUST_AFTER_VN_MIDNIGHT)).isNotNull();
        assertThatThrownBy(() -> QuoteService.validate(stay("2027-01-10", "2027-02-10"), JUST_AFTER_VN_MIDNIGHT))
                .isInstanceOfSatisfying(BookingException.class, e -> {
                    assertThat(e.status().value()).isEqualTo(422);
                    assertThat(e.fieldErrors()).extracting(BookingException.FieldError::field).containsExactly("checkOut");
                });
    }

    private static QuoteRequest stay(String checkIn, String checkOut) {
        return new QuoteRequest(null, "room-1", LocalDate.parse(checkIn), LocalDate.parse(checkOut), 1, 2, 0);
    }
}
