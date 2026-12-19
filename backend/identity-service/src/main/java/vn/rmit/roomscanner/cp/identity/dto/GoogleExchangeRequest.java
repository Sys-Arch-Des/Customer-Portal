package vn.rmit.roomscanner.cp.identity.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

//HTTP-04 step 1: the result of Google's authorization redirect
public record GoogleExchangeRequest(
        @NotBlank(message = "Google did not return an authorization code.")
        @Size(max = 2048, message = "The authorization code is too long.") String authorizationCode,
        @NotBlank(message = "Enter the redirect URI.") String redirectUri) {
}