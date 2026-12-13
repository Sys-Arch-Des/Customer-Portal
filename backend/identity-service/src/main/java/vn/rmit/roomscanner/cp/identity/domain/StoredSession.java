package vn.rmit.roomscanner.cp.identity.domain;

import java.time.OffsetDateTime;
import java.util.UUID;

public record StoredSession
(UUID sessionId, UUID userId, String role, String email, String status,
    byte[] refreshTokenHash, OffsetDateTime refreshExpiresAt, OffsetDateTime revokedAt, boolean unexpired) {
        
    public boolean isUsable() {
        return revokedAt == null && unexpired && "ACTIVE".equals(status);
    }
}