package vn.rmit.roomscanner.cp.identity.dto;

import jakarta.validation.constraints.NotBlank;

public record ActivateRequest(@NotBlank(message = "The activation link is incomplete.") String activationToken) {}