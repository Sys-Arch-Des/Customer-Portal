package vn.rmit.roomscanner.cp.identity.dto;

public record ResendActivationResponse(String message) {
    public static final ResendActivationResponse ACCEPTED = new ResendActivationResponse(
            "If this email is waiting for activation, we will try to send a new link."
        + "If it does not arrive in a few minutes, you can ask again.");
}
