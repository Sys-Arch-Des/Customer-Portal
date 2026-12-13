package vn.rmit.roomscanner.cp.identity.dto;

import java.time.Instant;

public record ActivateResponse(String customerId, String accountStatus, Instant activatedAt) {}