package vn.rmit.roomscanner.cp.membership.domain;

import java.time.ZoneId;

// A city where events can take place. code is PP's city code, for example hcmc.
public record EventCity(String code, String name, String country, ZoneId zone) {
}
