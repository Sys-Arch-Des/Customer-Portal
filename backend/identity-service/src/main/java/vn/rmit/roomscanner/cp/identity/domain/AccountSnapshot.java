package vn.rmit.roomscanner.cp.identity.domain;

import java.util.List;
import java.util.Map;

public record AccountSnapshot(Map<String, Object> account, List<Map<String, Object>> sessions,
        List<Map<String, Object>> tokens, List<Map<String, Object>> loginFailures, String registrationClaim) {

    public String email() {
        return (String) account.get("email");
    }
}