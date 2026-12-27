package vn.rmit.roomscanner.cp.booking.service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;

/**
 * Stay date rules shared with Search (M2-67): check-in is today or later in property time, and a stay is at most
 * 30 nights (CP contract D25). VN and TH properties are both UTC+7, so one zone gives the property's "today".
 */
public final class StayDates {

    public static final ZoneId PROPERTY_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    public static final int MAX_NIGHTS = 30;

    private StayDates() {
    }

    public static LocalDate today(Clock clock) {
        return LocalDate.now(clock.withZone(PROPERTY_ZONE));
    }

    /** True when checkIn is before today in property time. */
    public static boolean startsInThePast(LocalDate checkIn, Clock clock) {
        return checkIn.isBefore(today(clock));
    }

    /** True when the stay has more than 30 nights. Call only after checkOut > checkIn. */
    public static boolean tooLong(LocalDate checkIn, LocalDate checkOut) {
        return ChronoUnit.DAYS.between(checkIn, checkOut) > MAX_NIGHTS;
    }
}
