package vn.rmit.roomscanner.cp.membership.domain;

import java.util.UUID;

// A PP-07a request that waits for PP's reply. eventVersion is the version of the event that was sent.
public record SuggestionRequest(UUID correlationId, UUID favoriteId, UUID eventId, long eventVersion, int attempt) {
}