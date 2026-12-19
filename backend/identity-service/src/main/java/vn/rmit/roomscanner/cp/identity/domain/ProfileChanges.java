package vn.rmit.roomscanner.cp.identity.domain;

import java.time.LocalDate;

public record ProfileChanges(String phoneDialCode, String phoneNumber, String countryOfResidence,
        LocalDate birthday, boolean keepPassport, byte[] passportCiphertext) {
}