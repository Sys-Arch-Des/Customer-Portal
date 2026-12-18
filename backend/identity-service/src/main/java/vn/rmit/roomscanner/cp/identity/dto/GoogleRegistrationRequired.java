package vn.rmit.roomscanner.cp.identity.dto;

import java.time.Instant;
import java.util.List;

//HTTP-04 202 reply: a new Google identity must complete its profile before the account exists
public record GoogleRegistrationRequired(
        String status,
        String registrationToken,
        Instant registrationTokenExpiresAt,
        String email,
        String displayName,
        List<String> requiredFields) {

    public static GoogleRegistrationRequired of(String token, Instant expiresAt, String email, String displayName) {
        return new GoogleRegistrationRequired("REGISTRATION_REQUIRED", token, expiresAt, email, displayName,
                List.of("phone", "countryOfResidence", "birthday"));
    }
}