package vn.rmit.roomscanner.cp.membership.domain;

import java.time.Instant;
import java.time.ZoneOffset;

public record MembershipPlan(String code, String name, long priceMinor, String currency, int durationMonths)  {
    public static final String PREMIUM_ANNUAL = "PREMIUM_ANNUAL";
    // End of a period that starts at {@code start}: the same UTC date and time, {@code durationMonths} later.
    public Instant periodEnd(Instant start) {
        return start.atOffset(ZoneOffset.UTC).plusMonths(durationMonths).toInstant();
    }
}
