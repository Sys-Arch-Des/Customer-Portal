package vn.rmit.roomscanner.cp.identity.dto;

public record ResendActivationResponse(String message) {
    public static final ResendActivationResponse ACCEPTED = new ResendActivationResponse(
            "If this email is waiting for activation, a new link has been sent.");
}
