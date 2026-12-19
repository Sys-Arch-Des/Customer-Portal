package vn.rmit.roomscanner.cp.identity.dto;

import java.time.Instant;
import java.util.UUID;

public record LoginResponse(Customer customer, String accessToken, Instant accessTokenExpiresAt,
    String refreshToken, Instant refreshTokenExpiresAt, String tokenType) {

    public record Customer(UUID customerId, String role, String email) {
    }

    public static LoginResponse bearer(Customer customer, String accessToken, Instant accessTokenExpiresAt,
            String refreshToken, Instant refreshTokenExpiresAt) {
        return new LoginResponse(customer, accessToken, accessTokenExpiresAt, refreshToken, refreshTokenExpiresAt,
                "Bearer");
    }
}
