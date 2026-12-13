package vn.rmit.roomscanner.cp.identity.dto;

public record RegisterResponse(String customerId, String email, String accountStatus, boolean activationEmailSent) {}
