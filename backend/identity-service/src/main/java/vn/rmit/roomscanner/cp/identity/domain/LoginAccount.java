package vn.rmit.roomscanner.cp.identity.domain;

import java.time.OffsetDateTime;
import java.util.UUID;

public record LoginAccount(UUID userId, String role, String email, String passwordHash, String status,OffsetDateTime activeLockUntil) {
    public boolean isLocked() {
        return activeLockUntil != null;
    }

    public boolean isActive() {
        return "ACTIVE".equals(status);
    }

    public boolean hasLocalPassword() {
        return passwordHash != null;
    }
}
