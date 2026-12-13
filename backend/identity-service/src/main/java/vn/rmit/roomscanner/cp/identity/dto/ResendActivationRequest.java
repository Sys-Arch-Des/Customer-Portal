package vn.rmit.roomscanner.cp.identity.dto;

import jakarta.validation.constraints.NotBlank;
import vn.rmit.roomscanner.cp.identity.validation.ValidEmail;

public record ResendActivationRequest(@NotBlank(message = "Enter your email.") @ValidEmail String email) {}
