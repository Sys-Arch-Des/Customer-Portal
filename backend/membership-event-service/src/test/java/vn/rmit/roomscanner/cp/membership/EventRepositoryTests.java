package vn.rmit.roomscanner.cp.membership;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

import vn.rmit.roomscanner.cp.membership.domain.EventCity;
import vn.rmit.roomscanner.cp.membership.domain.RegionalEvent;
import vn.rmit.roomscanner.cp.membership.repository.EventRepository;
import vn.rmit.roomscanner.cp.membership.repository.EventRepository.AdminEvent;
import vn.rmit.roomscanner.cp.membership.repository.EventRepository.CustomerEvent;
import vn.rmit.roomscanner.cp.membership.repository.FavouriteRepository;

// Tables regional_event and event_favorite on the real database.
@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false"})
class EventRepositoryTests extends MembershipTestDatabase {
    private static final LocalDate START = LocalDate.of(2027, 4, 12);
    private static final LocalDate END = LocalDate.of(2027, 4, 14);
    private static final Instant NOTIFY_ON = Instant.parse("2027-02-10T17:00:00Z");
    private static final Instant NOW = Instant.parse("2026-12-27T03:00:00Z");

    @Autowired
    private EventRepository events;

    @Autowired
    private FavouriteRepository favourites;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void citiesUseThePartnersCodesAndTheirOwnTimeZone() {
        assertThat(events.findCities()).extracting(EventCity::code).containsExactly("da-nang", "hanoi", "hcmc",
                "viet-tri", "chicago", "los-angeles", "new-york");
        assertThat(city("new-york").country()).isEqualTo("US");
        assertThat(city("new-york").zone()).isEqualTo(ZoneId.of("America/New_York"));
        assertThat(events.findCity("atlantis")).isEmpty();
    }

    @Test
    void anEventIsStoredWithItsLocation() {
        RegionalEvent event = create();

        assertThat(events.find(event.eventId())).contains(event);
    }

    @Test
    void anEventCoversItsWholeLastDayInLocalTime() {
        RegionalEvent event = create();

        assertThat(event.startsAt()).isEqualTo(Instant.parse("2027-04-11T17:00:00Z"));
        assertThat(event.endsAt()).isEqualTo(Instant.parse("2027-04-14T16:59:59Z"));
        assertThat(event.hasEndedAt(Instant.parse("2027-04-14T16:59:59Z"))).isFalse();
        assertThat(event.hasEndedAt(Instant.parse("2027-04-14T17:00:00Z"))).isTrue();
    }

    @Test
    void anEditReplacesTheDetailsAndIncreasesTheVersion() {
        RegionalEvent event = create();
        RegionalEvent edited = new RegionalEvent(event.eventId(), "Winter Lantern Festival", "Lanterns by the lake",
                city("chicago"), null, "Grant Park", START.plusDays(1), END, 1);

        assertThat(events.update(edited)).isTrue();

        assertThat(events.find(event.eventId())).get().satisfies(stored -> {
            assertThat(stored.version()).isEqualTo(2);
            assertThat(stored.name()).isEqualTo("Winter Lantern Festival");
            assertThat(stored.city()).isEqualTo(city("chicago"));
            assertThat(stored.province()).isNull();
            assertThat(stored.startDate()).isEqualTo(START.plusDays(1));
        });
    }

    @Test
    void aDeletedEventIsGoneForEveryone() {
        RegionalEvent event = create();

        assertThat(events.cancel(event.eventId())).isTrue();

        assertThat(events.cancel(event.eventId())).isFalse();
        assertThat(events.update(event)).isFalse();
        assertThat(events.find(event.eventId())).isEmpty();
        assertThat(events.findAll()).extracting(row -> row.event().eventId()).doesNotContain(event.eventId());
        assertThat(events.findOpen(UUID.randomUUID(), NOW)).extracting(row -> row.event().eventId())
                .doesNotContain(event.eventId());
        assertThat(favourites.save(UUID.randomUUID(), event.eventId(), NOTIFY_ON)).isEmpty();
    }

    @Test
    void customersSeeAnEventUntilItsLastDayAndTheAdminAlwaysDoes() {
        RegionalEvent event = create();
        UUID customer = UUID.randomUUID();

        assertThat(events.findOpen(customer, event.endsAt())).extracting(CustomerEvent::event).contains(event);
        assertThat(events.findOpen(customer, event.endsAt().plusSeconds(1))).extracting(CustomerEvent::event)
                .doesNotContain(event);
        assertThat(events.findAll()).extracting(AdminEvent::event).contains(event);
    }

    @Test
    void theLastDayEndsInTheCitysOwnTimeZone() {
        RegionalEvent vietnam = create();
        RegionalEvent newYork = event("new-york", START, END);
        events.insert(newYork, UUID.randomUUID());

        // 14 April is over in Vietnam, but not yet in New York.
        assertThat(events.findOpen(UUID.randomUUID(), Instant.parse("2027-04-14T17:00:00Z")))
                .extracting(CustomerEvent::event).contains(newYork).doesNotContain(vietnam);
    }

    @Test
    void aRepeatedSaveKeepsOneFavourite() {
        RegionalEvent event = create();
        UUID customer = UUID.randomUUID();

        UUID first = favourites.save(customer, event.eventId(), NOTIFY_ON).orElseThrow();
        UUID second = favourites.save(customer, event.eventId(), NOTIFY_ON.plusSeconds(60)).orElseThrow();

        assertThat(second).isEqualTo(first);
        assertThat(events.findAll()).contains(new AdminEvent(event, 1));
        assertThat(events.findOpen(customer, NOW)).contains(new CustomerEvent(event, true));
        assertThat(events.findOpen(UUID.randomUUID(), NOW)).contains(new CustomerEvent(event, false));
    }

    @Test
    void savingAgainAfterRemovalCreatesANewFavourite() {
        RegionalEvent event = create();
        UUID customer = UUID.randomUUID();
        UUID first = favourites.save(customer, event.eventId(), NOTIFY_ON).orElseThrow();

        assertThat(favourites.remove(customer, event.eventId(), NOW)).isTrue();
        assertThat(favourites.remove(customer, event.eventId(), NOW)).isFalse();
        assertThat(favourites.findActive(customer, event.eventId())).isEmpty();

        assertThat(favourites.save(customer, event.eventId(), NOTIFY_ON)).get().isNotEqualTo(first);
    }

    @Test
    void deletingAnEventRemovesOnlyItsFavourites() {
        RegionalEvent event = create();
        RegionalEvent other = create();
        UUID customer = UUID.randomUUID();
        favourites.save(customer, event.eventId(), NOTIFY_ON);
        favourites.save(UUID.randomUUID(), event.eventId(), NOTIFY_ON);
        favourites.save(customer, other.eventId(), NOTIFY_ON);

        assertThat(favourites.removeAll(event.eventId(), NOW)).isEqualTo(2);

        assertThat(favourites.findActive(customer, event.eventId())).isEmpty();
        assertThat(favourites.findActive(customer, other.eventId())).isPresent();
    }

    @Test
    void theDatabaseRefusesASecondActiveFavourite() {
        RegionalEvent event = create();
        UUID customer = UUID.randomUUID();
        favourites.save(customer, event.eventId(), NOTIFY_ON);

        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO event_favorite (favorite_id, customer_id, event_id, notify_on)
                VALUES (?, ?, ?, now())""", UUID.randomUUID(), customer, event.eventId()))
                .isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void theDatabaseRefusesAnEventThatEndsBeforeItStarts() {
        assertThatThrownBy(() -> events.insert(event("viet-tri", START, START.minusDays(1)), UUID.randomUUID()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private RegionalEvent create() {
        RegionalEvent event = event("viet-tri", START, END);
        events.insert(event, UUID.randomUUID());
        return event;
    }

    private EventCity city(String code) {
        return events.findCity(code).orElseThrow();
    }

    private RegionalEvent event(String cityCode, LocalDate start, LocalDate end) {
        return new RegionalEvent(UUID.randomUUID(), "Hung Kings' Temple Festival", "Annual national festival",
                city(cityCode), "Phu Tho", "Hung Temple", start, end, 1);
    }
}
