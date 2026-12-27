package vn.rmit.roomscanner.cp.membership.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import vn.rmit.roomscanner.cp.membership.domain.EventCountry;
import vn.rmit.roomscanner.cp.membership.domain.RegionalEvent;

// Table regional_event. Every read skips deleted (CANCELLED) events.
@Repository
public class EventRepository {
    // An event as one customer sees it.
    public record CustomerEvent(RegionalEvent event, boolean favourite) {
    }

    // An event in the admin list, with its number of active favourites.
    public record AdminEvent(RegionalEvent event, long favourites) {
    }

    private static final String COLUMNS = """
            e.event_id, e.title, e.description, e.pp_city_code, e.city_name, e.province, e.country_code, e.venue,
            e.start_date, e.end_date, e.version""";

    private final JdbcClient db;

    public EventRepository(JdbcClient db) {
        this.db = db;
    }

    public void insert(RegionalEvent event, UUID adminId) {
        db.sql("""
                        INSERT INTO regional_event (event_id, title, description, pp_city_code, city_name, province,
                            country_code, venue, start_date, end_date, created_by)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(event.eventId(), event.name(), event.description(), event.cityCode(), event.cityName(),
                        event.province(), event.country().name(), event.venue(), event.startDate(), event.endDate(),
                        adminId)
                .update();
    }

    public Optional<RegionalEvent> find(UUID eventId) {
        return db.sql("SELECT " + COLUMNS + " FROM regional_event e WHERE e.event_id = ? AND e.status = 'PUBLISHED'")
                .params(eventId).query(EventRepository::event).optional();
    }

    // Locks the event, so two edits never overwrite each other. The caller holds a transaction.
    public Optional<RegionalEvent> lock(UUID eventId) {
        return db.sql("SELECT " + COLUMNS + " FROM regional_event e WHERE e.event_id = ? AND e.status = 'PUBLISHED' "
                        + "FOR UPDATE")
                .params(eventId).query(EventRepository::event).optional();
    }

    // Saves the new details and increases the version. False when the event does not exist or was deleted.
    public boolean update(RegionalEvent event) {
        return db.sql("""
                        UPDATE regional_event
                        SET title = ?, description = ?, pp_city_code = ?, city_name = ?, province = ?,
                            country_code = ?, venue = ?, start_date = ?, end_date = ?, version = version + 1,
                            updated_at = now()
                        WHERE event_id = ? AND status = 'PUBLISHED'""")
                .params(event.name(), event.description(), event.cityCode(), event.cityName(), event.province(),
                        event.country().name(), event.venue(), event.startDate(), event.endDate(), event.eventId())
                .update() == 1;
    }

    // Deletes the event for everyone. The caller also removes its favourites in the same transaction.
    public boolean cancel(UUID eventId) {
        return db.sql("""
                        UPDATE regional_event SET status = 'CANCELLED', version = version + 1, updated_at = now()
                        WHERE event_id = ? AND status = 'PUBLISHED'""")
                .params(eventId).update() == 1;
    }

    // Events that have not ended on the given day, soonest first.
    public List<CustomerEvent> findOpen(UUID customerId, LocalDate today) {
        return db.sql("SELECT " + COLUMNS + """
                        , f.favorite_id IS NOT NULL AS favourite
                        FROM regional_event e
                        LEFT JOIN event_favorite f
                            ON f.event_id = e.event_id AND f.customer_id = ? AND f.removed_at IS NULL
                        WHERE e.status = 'PUBLISHED' AND e.end_date >= ?
                        ORDER BY e.start_date, e.title, e.event_id""")
                .params(customerId, today)
                .query((rs, row) -> new CustomerEvent(event(rs, row), rs.getBoolean("favourite"))).list();
    }

    // Every event for the admin, past ones included, latest first.
    public List<AdminEvent> findAll() {
        return db.sql("SELECT " + COLUMNS + """
                        , (SELECT count(*) FROM event_favorite f
                           WHERE f.event_id = e.event_id AND f.removed_at IS NULL) AS favourites
                        FROM regional_event e
                        WHERE e.status = 'PUBLISHED'
                        ORDER BY e.start_date DESC, e.title, e.event_id""")
                .query((rs, row) -> new AdminEvent(event(rs, row), rs.getLong("favourites"))).list();
    }

    private static RegionalEvent event(ResultSet rs, int rowNumber) throws SQLException {
        return new RegionalEvent(rs.getObject("event_id", UUID.class), rs.getString("title"),
                rs.getString("description"), rs.getString("pp_city_code"), rs.getString("city_name"),
                rs.getString("province"), EventCountry.valueOf(rs.getString("country_code")), rs.getString("venue"),
                rs.getObject("start_date", LocalDate.class), rs.getObject("end_date", LocalDate.class),
                rs.getLong("version"));
    }
}
