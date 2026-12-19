package vn.rmit.roomscanner.cp.identity.domain;

import java.util.UUID;

//A shard move recorded on the directory row, so another request can finish or undo it (CP-PROFILE-U02)
public record MigrationState(UUID userId, short sourceShardId, short targetShardId, String oldPhoneE164) {
}