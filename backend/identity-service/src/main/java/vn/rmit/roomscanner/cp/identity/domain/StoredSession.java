package vn.rmit.roomscanner.cp.identity.domain;

import java.time.OffsetDateTime;
import java.util.UUID;

public record StoredSession
(UUID sessionId, UUID userId, String role, String email, String status,
    byte[] refreshTokenHash, OffsetDateTime refreshExpiresAt, OffsetDateTime revokedAt, boolean unexpired,
    String authProvider, String ssoSubject) {
        
    //A refreshed token keeps the Google identity of a Google SSO account
    public String googleSubject() {
        return "GOOGLE".equals(authProvider) ? ssoSubject : null;
    }
        
    public boolean isUsable() {
        return revokedAt == null && unexpired && "ACTIVE".equals(status);
    }
}