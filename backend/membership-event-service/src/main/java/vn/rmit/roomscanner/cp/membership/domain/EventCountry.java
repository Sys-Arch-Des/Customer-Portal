package vn.rmit.roomscanner.cp.membership.domain;

import java.time.ZoneId;

// The two countries of the squad. Event dates are local dates in the country's time zone.
public enum EventCountry {
    VN("Asia/Ho_Chi_Minh"),
    TH("Asia/Bangkok");

    private final ZoneId zone;

    EventCountry(String zone) {
        this.zone = ZoneId.of(zone);
    }

    public ZoneId zone() {
        return zone;
    }
}
