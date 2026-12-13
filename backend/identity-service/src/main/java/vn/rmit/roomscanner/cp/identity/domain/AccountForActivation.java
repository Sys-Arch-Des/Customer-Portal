package vn.rmit.roomscanner.cp.identity.domain;

public record AccountForActivation(String email, String status) {

    public boolean isPendingActivation() {
        return "PENDING_ACTIVATION".equals(status);
    }
}