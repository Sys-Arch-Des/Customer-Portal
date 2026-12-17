package vn.rmit.roomscanner.cp.identity.domain;

public record GoogleIdentity(
        String subject,
        String email,
        String name) {
}