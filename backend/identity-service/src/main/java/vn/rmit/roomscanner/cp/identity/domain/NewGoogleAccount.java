package vn.rmit.roomscanner.cp.identity.domain;

import java.time.LocalDate;
import java.util.UUID;

public record NewGoogleAccount(
        UUID userId,
        String email,
        String phoneDialCode,
        String phoneNumber,
        String countryOfResidence,
        LocalDate birthday,
        String displayName,
        String googleSubject,
        byte[] passportCiphertext) {
}