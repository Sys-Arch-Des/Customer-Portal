package vn.rmit.roomscanner.cp.identity.domain;

import java.time.OffsetDateTime;
import java.util.UUID;

public record LoginAccount(UUID userId, String role, String email, String passwordHash, String status,
        OffsetDateTime activeLockUntil, String authProvider, String ssoSubject) {
            
    //Google's account ID for a Google SSO account, null for a local account
    public String googleSubject() {
        return "GOOGLE".equals(authProvider) ? ssoSubject : null;
    }
    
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
