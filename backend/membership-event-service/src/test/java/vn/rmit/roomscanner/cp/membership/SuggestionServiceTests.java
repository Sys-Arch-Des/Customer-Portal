package vn.rmit.roomscanner.cp.membership;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import com.fasterxml.jackson.databind.JsonNode;

import vn.rmit.roomscanner.cp.membership.domain.MembershipPlan;
import vn.rmit.roomscanner.cp.membership.domain.RegionalEvent;
import vn.rmit.roomscanner.cp.membership.repository.EventRepository;
import vn.rmit.roomscanner.cp.membership.repository.FavouriteRepository;
import vn.rmit.roomscanner.cp.membership.repository.MembershipRepository;
import vn.rmit.roomscanner.cp.membership.service.SuggestionService;
import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;

// PP-07a requests as they are written to the outbox.
@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false"})
class SuggestionServiceTests extends MembershipTestDatabase {
    private static final LocalDate START = LocalDate.now().plusDays(30);

    @Autowired
    private SuggestionService service;

    @Autowired
    private EventRepository events;

    @Autowired
    private FavouriteRepository favourites;

    @Autowired
    private MembershipRepository memberships;

    @Autowired
    private EnvelopeCodec codec;

    @Autowired
    private JdbcTemplate jdbc;

    private final UUID customer = UUID.randomUUID();

    @BeforeEach
    void premium() {
        MembershipPlan plan = memberships.findPlanOnSale(MembershipPlan.PREMIUM_ANNUAL).orElseThrow();
        UUID purchase = UUID.randomUUID();
        Instant start = Instant.now().minus(Duration.ofDays(1));
        memberships.insertPending(purchase, customer, plan);
        memberships.activate(purchase, UUID.randomUUID(), start, start.plus(Duration.ofDays(365)));
    }

    @Test
    void aDueFavouriteIsSentToThePartnerOnceWithoutTheCustomer() {
        RegionalEvent event = event();
        UUID favourite = save(event, Instant.now());

        service.sweep();
        service.sweep();

        List<KafkaEnvelope<JsonNode>> sent = sent(favourite);
        assertThat(sent).hasSize(1);
        assertThat(sent.getFirst().type()).isEqualTo("event.suggestions.request");
        assertThat(sent.getFirst().attempt()).isEqualTo(1);
        JsonNode payload = sent.getFirst().payload();
        Set<String> fields = new HashSet<>();
        payload.fieldNames().forEachRemaining(fields::add);
        assertThat(fields).containsExactlyInAnyOrder("favoriteId", "eventId", "eventName", "city", "country",
                "startsAt", "endsAt", "searchLink");
        assertThat(payload.get("favoriteId").asText()).isEqualTo(favourite.toString());
        assertThat(payload.get("eventId").asText()).isEqualTo(event.eventId().toString());
        assertThat(payload.get("city").asText()).isEqualTo("hcmc");
        assertThat(payload.get("startsAt").asText()).isEqualTo(event.startsAt().toString());
        assertThat(payload.get("searchLink").asText()).isEqualTo("/search?country=VN&city=hcmc");
        assertThat(payload.toString()).doesNotContain(customer.toString());
    }

    @Test
    void aFavouriteIsNotSentBeforeItsMilestone() {
        UUID favourite = save(event(), Instant.now().plus(Duration.ofDays(1)));

        service.sweep();

        assertThat(sent(favourite)).isEmpty();
    }

    @Test
    void anUnansweredRequestIsSentFourTimesAndThenMoreSlowly() {
        UUID favourite = save(event(), Instant.now());
        service.sweep();

        for (int resend = 1; resend <= 3; resend++) {
            assertThat(nextAttempt(favourite)).isCloseTo(Instant.now().plusSeconds(5), within(4, ChronoUnit.SECONDS));
            replyTimeoutPasses(favourite);
            service.sweep();
        }

        List<KafkaEnvelope<JsonNode>> sent = sent(favourite);
        assertThat(sent).extracting(KafkaEnvelope::attempt).containsExactly(1, 2, 3, 4);
        assertThat(sent).extracting(KafkaEnvelope::correlationId).containsOnly(sent.getFirst().correlationId());
        assertThat(sent).extracting(KafkaEnvelope::messageId).doesNotHaveDuplicates();
        assertThat(nextAttempt(favourite)).isCloseTo(Instant.now().plus(Duration.ofMinutes(15)),
                within(1, ChronoUnit.MINUTES));
    }

    @Test
    void anEditedEventIsAskedAgainUnderANewCorrelationId() {
        RegionalEvent event = event();
        UUID favourite = save(event, Instant.now());
        service.sweep();
        events.update(new RegionalEvent(event.eventId(), "Moved Festival", event.description(),
                events.findCity("da-nang").orElseThrow(), null, event.venue(), event.startDate(), event.endDate(), 1));

        replyTimeoutPasses(favourite);
        service.sweep();

        List<KafkaEnvelope<JsonNode>> sent = sent(favourite);
        assertThat(sent).hasSize(2);
        assertThat(sent.get(1).correlationId()).isNotEqualTo(sent.get(0).correlationId());
        assertThat(sent.get(1).attempt()).isEqualTo(1);
        assertThat(sent.get(1).payload().get("eventName").asText()).isEqualTo("Moved Festival");
        assertThat(sent.get(1).payload().get("city").asText()).isEqualTo("da-nang");
        assertThat(jdbc.queryForList("SELECT status FROM suggestion_request WHERE favorite_id = ? ORDER BY created_at",
                String.class, favourite)).containsExactly("SKIPPED", "PENDING");
    }

    @Test
    void aRemovedFavouriteIsNotSentAgain() {
        RegionalEvent event = event();
        UUID favourite = save(event, Instant.now());
        service.sweep();
        favourites.remove(customer, event.eventId(), Instant.now());

        replyTimeoutPasses(favourite);
        service.sweep();

        assertThat(sent(favourite)).hasSize(1);
    }

    private UUID save(RegionalEvent event, Instant notifyOn) {
        return favourites.save(customer, event.eventId(), notifyOn).orElseThrow();
    }

    private RegionalEvent event() {
        RegionalEvent event = new RegionalEvent(UUID.randomUUID(), "City Festival", "Annual festival",
                events.findCity("hcmc").orElseThrow(), null, "Nguyen Hue", START, START.plusDays(1), 1);
        events.insert(event, UUID.randomUUID());
        return event;
    }

    private void replyTimeoutPasses(UUID favourite) {
        jdbc.update("UPDATE suggestion_request SET next_attempt_at = now() - interval '1 minute' "
                + "WHERE favorite_id = ? AND status = 'PENDING'", favourite);
    }

    private Instant nextAttempt(UUID favourite) {
        return jdbc.queryForObject("SELECT next_attempt_at FROM suggestion_request "
                + "WHERE favorite_id = ? AND status = 'PENDING'", OffsetDateTime.class, favourite).toInstant();
    }

    private List<KafkaEnvelope<JsonNode>> sent(UUID favourite) {
        return jdbc.queryForList("SELECT envelope::text FROM outbox_event "
                        + "WHERE topic = 'rs.cp.event.favorite.request' AND message_key = ? ORDER BY id",
                String.class, favourite.toString()).stream().map(codec::decode).toList();
    }
}
