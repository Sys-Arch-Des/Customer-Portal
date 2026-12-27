package vn.rmit.roomscanner.cp.identity.domain;

import java.time.LocalDate;

public record ProfileChanges(String phoneDialCode, String phoneNumber, String countryOfResidence,
        LocalDate birthday, String displayName, boolean keepPassport, byte[] passportCiphertext) {
}