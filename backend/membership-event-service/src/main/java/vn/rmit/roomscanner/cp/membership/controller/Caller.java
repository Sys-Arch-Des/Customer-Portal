package vn.rmit.roomscanner.cp.membership.controller;

import java.util.UUID;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;

import vn.rmit.roomscanner.cp.membership.domain.MembershipException;

// Who is calling. The Gateway strips client identity headers and injects the verified JWE claims (M2-18).
final class Caller {
    private Caller() {
    }

    static UUID customer(HttpHeaders headers) {
        return withRole(headers, "CUSTOMER", "A customer account is required.");
    }

    static UUID admin(HttpHeaders headers) {
        return withRole(headers, "ADMIN", "An admin account is required.");
    }

    private static UUID withRole(HttpHeaders headers, String role, String message) {
        String id = headers.getFirst("X-User-Id");
        if (id == null || id.isBlank()) {
            throw unauthorized();
        }
        if (!role.equals(headers.getFirst("X-User-Role"))) {
            throw new MembershipException(HttpStatus.FORBIDDEN, "FORBIDDEN", message);
        }
        try {
            return UUID.fromString(id);
        } catch (IllegalArgumentException invalid) {
            throw unauthorized();
        }
    }

    private static MembershipException unauthorized() {
        return new MembershipException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Sign in to continue.");
    }
}
