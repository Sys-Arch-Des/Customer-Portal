package vn.rmit.roomscanner.cp.identity.domain;

import java.time.OffsetDateTime;
import java.util.UUID;

public record StoredToken(UUID tokenId, OffsetDateTime expiresAt, OffsetDateTime usedAt) {}