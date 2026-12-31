package vn.rmit.roomscanner.cp.membership.repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

// Table event_favorite. A removed favourite keeps its row, and saving again creates a new ID.
@Repository
public class FavouriteRepository {
    private final JdbcClient db;

    public FavouriteRepository(JdbcClient db) {
        this.db = db;
    }

    // Saves the favourite and returns its ID. A repeated save returns the same ID and keeps the first notifyOn.
    // Empty when the event does not exist or was deleted. FOR SHARE makes a concurrent delete wait for this save.
    public Optional<UUID> save(UUID customerId, UUID eventId, Instant notifyOn) {
        db.sql("""
                        INSERT INTO event_favorite (favorite_id, customer_id, event_id, notify_on)
                        SELECT ?, ?, e.event_id, ? FROM regional_event e
                        WHERE e.event_id = ? AND e.status = 'PUBLISHED' FOR SHARE
                        ON CONFLICT (customer_id, event_id) WHERE removed_at IS NULL DO NOTHING""")
                .params(UUID.randomUUID(), customerId, utc(notifyOn), eventId).update();
        return findActive(customerId, eventId);
    }

    public Optional<UUID> findActive(UUID customerId, UUID eventId) {
        return db.sql("""
                        SELECT favorite_id FROM event_favorite
                        WHERE customer_id = ? AND event_id = ? AND removed_at IS NULL""")
                .params(customerId, eventId)
                .query((rs, row) -> rs.getObject("favorite_id", UUID.class)).optional();
    }

    public List<UUID> findAllActive(UUID eventId) {
        return db.sql("SELECT favorite_id FROM event_favorite WHERE event_id = ? AND removed_at IS NULL")
                .params(eventId).query((rs, row) -> rs.getObject("favorite_id", UUID.class)).list();
    }

    public long countActive(UUID eventId) {
        return db.sql("SELECT count(*) AS favourites FROM event_favorite WHERE event_id = ? AND removed_at IS NULL")
                .params(eventId).query((rs, row) -> rs.getLong("favourites")).single();
    }

    // False when the customer has no active favourite for the event.
    public boolean remove(UUID customerId, UUID eventId, Instant now) {
        return db.sql("""
                        UPDATE event_favorite SET removed_at = ?
                        WHERE customer_id = ? AND event_id = ? AND removed_at IS NULL""")
                .params(utc(now), customerId, eventId).update() == 1;
    }

    // Removes every active favourite of a deleted event and returns how many there were.
    public int removeAll(UUID eventId, Instant now) {
        return db.sql("UPDATE event_favorite SET removed_at = ? WHERE event_id = ? AND removed_at IS NULL")
                .params(utc(now), eventId).update();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
