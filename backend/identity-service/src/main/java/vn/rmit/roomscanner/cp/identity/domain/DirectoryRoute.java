package vn.rmit.roomscanner.cp.identity.domain;

import java.util.UUID;

public record  DirectoryRoute(UUID userId, short shardId, String routingState) {
    public boolean isActive() {
        return "ACTIVE".equals(routingState);
    }

    public boolean isPending() {
        return "PENDING".equals(routingState);
    }

    public boolean isMigrating() {
        return "MIGRATING".equals(routingState);
    }
}
