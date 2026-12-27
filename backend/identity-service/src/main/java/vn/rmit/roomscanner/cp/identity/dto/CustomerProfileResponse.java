package vn.rmit.roomscanner.cp.identity.dto;

import java.time.LocalDate;
import java.util.UUID;

import vn.rmit.roomscanner.cp.identity.domain.CustomerProfile;

public record CustomerProfileResponse(UUID customerId, String email, String phone, String countryOfResidence,
        LocalDate birthday, String displayName, String passportNumber, String avatarUrl, String signInMethod) {

    public static CustomerProfileResponse of(CustomerProfile profile) {
        return new CustomerProfileResponse(profile.userId(), profile.email(),
                profile.phoneDialCode() + profile.phoneNumber(), profile.countryOfResidence(), profile.birthday(),
                profile.displayName(), null, profile.avatarUrl(), profile.authProvider());
    }
}