package vn.rmit.roomscanner.cp.membership.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import vn.rmit.roomscanner.cp.membership.domain.EventCity;
import vn.rmit.roomscanner.cp.membership.domain.RegionalEvent;

// Tables regional_event and event_city. Every read skips deleted (CANCELLED) events.
@Repository
public class EventRepository {

    // An event as one customer sees it.
    public record CustomerEvent(RegionalEvent event, boolean favourite) {
    }

    // An event in the admin list, with its number of active favourites.
    public record AdminEvent(RegionalEvent event, long favourites) {
    }

    private static final String COLUMNS = """
            e.event_id, e.title, e.description, e.province, e.venue, e.start_date, e.end_date, e.version,
            c.city_code, c.name, c.country_code, c.timezone""";

    private static final String EVENTS = " FROM regional_event e JOIN event_city c ON c.city_code = e.city_code ";

    private final JdbcClient db;

    public EventRepository(JdbcClient db) {
        this.db = db;
    }

    // Every city an admin can choose, sorted by country and name.
    public List<EventCity> findCities() {
        return db.sql("SELECT * FROM event_city c ORDER BY c.country_code DESC, c.name")
                .query(EventRepository::city).list();
    }

    public Optional<EventCity> findCity(String cityCode) {
        return db.sql("SELECT * FROM event_city c WHERE c.city_code = ?")
                .params(cityCode).query(EventRepository::city).optional();
    }

    public void insert(RegionalEvent event, UUID adminId) {
        db.sql("""
                        INSERT INTO regional_event (event_id, title, description, city_code, province, venue,
                            start_date, end_date, created_by)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(event.eventId(), event.name(), event.description(), event.city().code(),
                        event.province(), event.venue(), event.startDate(), event.endDate(), adminId)
                .update();
    }

    public Optional<RegionalEvent> find(UUID eventId) {
        return db.sql("SELECT " + COLUMNS + EVENTS + "WHERE e.event_id = ? AND e.status = 'PUBLISHED'")
                .params(eventId).query(EventRepository::event).optional();
    }

    // Locks the event, so two edits never overwrite each other. The caller holds a transaction.
    public Optional<RegionalEvent> lock(UUID eventId) {
        return db.sql("SELECT " + COLUMNS + EVENTS + "WHERE e.event_id = ? AND e.status = 'PUBLISHED' "
                        + "FOR UPDATE OF e")
                .params(eventId).query(EventRepository::event).optional();
    }

    // Saves the new details and increases the version. False when the event does not exist or was deleted.
    public boolean update(RegionalEvent event) {
        return db.sql("""
                        UPDATE regional_event
                        SET title = ?, description = ?, city_code = ?, province = ?, venue = ?, start_date = ?,
                            end_date = ?, version = version + 1, updated_at = now()
                        WHERE event_id = ? AND status = 'PUBLISHED'""")
                .params(event.name(), event.description(), event.city().code(), event.province(),
                        event.venue(), event.startDate(), event.endDate(), event.eventId())
                .update() == 1;
    }

    // Deletes the event for everyone. The caller also removes its favourites in the same transaction.
    public boolean cancel(UUID eventId) {
        return db.sql("""
                        UPDATE regional_event SET status = 'CANCELLED', version = version + 1, updated_at = now()
                        WHERE event_id = ? AND status = 'PUBLISHED'""")
                .params(eventId).update() == 1;
    }

    // Events whose last day is not over yet in their own city, soonest first.
    public List<CustomerEvent> findOpen(UUID customerId, Instant now) {
        return db.sql("SELECT " + COLUMNS + """
                        , f.favorite_id IS NOT NULL AS favourite
                        FROM regional_event e
                        JOIN event_city c ON c.city_code = e.city_code
                        LEFT JOIN event_favorite f
                            ON f.event_id = e.event_id AND f.customer_id = ? AND f.removed_at IS NULL
                        WHERE e.status = 'PUBLISHED'
                            AND CAST(e.end_date + 1 AS timestamp) AT TIME ZONE c.timezone > ?
                        ORDER BY e.start_date, e.title, e.event_id""")
                .params(customerId, now.atOffset(ZoneOffset.UTC))
                .query((rs, row) -> new CustomerEvent(event(rs, row), rs.getBoolean("favourite"))).list();
    }

    // Every event for the admin, past ones included, latest first.
    public List<AdminEvent> findAll() {
        return db.sql("SELECT " + COLUMNS + """
                        , (SELECT count(*) FROM event_favorite f
                           WHERE f.event_id = e.event_id AND f.removed_at IS NULL) AS favourites
                        FROM regional_event e
                        JOIN event_city c ON c.city_code = e.city_code
                        WHERE e.status = 'PUBLISHED'
                        ORDER BY e.start_date DESC, e.title, e.event_id""")
                .query((rs, row) -> new AdminEvent(event(rs, row), rs.getLong("favourites"))).list();
    }

    private static RegionalEvent event(ResultSet rs, int rowNumber) throws SQLException {
        return new RegionalEvent(rs.getObject("event_id", UUID.class), rs.getString("title"),
                rs.getString("description"), city(rs, rowNumber), rs.getString("province"), rs.getString("venue"),
                rs.getObject("start_date", LocalDate.class), rs.getObject("end_date", LocalDate.class),
                rs.getLong("version"));
    }

    private static EventCity city(ResultSet rs, int rowNumber) throws SQLException {
        return new EventCity(rs.getString("city_code"), rs.getString("name"), rs.getString("country_code"),
                ZoneId.of(rs.getString("timezone")));
    }
}
