package vn.rmit.roomscanner.cp.membership;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import com.fasterxml.jackson.databind.JsonNode;

import vn.rmit.roomscanner.cp.membership.domain.MembershipPlan;
import vn.rmit.roomscanner.cp.membership.domain.RegionalEvent;
import vn.rmit.roomscanner.cp.membership.messaging.SuggestionReplyListener;
import vn.rmit.roomscanner.cp.membership.repository.EventRepository;
import vn.rmit.roomscanner.cp.membership.repository.FavouriteRepository;
import vn.rmit.roomscanner.cp.membership.repository.MembershipRepository;
import vn.rmit.roomscanner.cp.membership.service.SuggestionService;
import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;

// PP's replies to PP-07a, and which of them reach the customer.
@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false"})
class SuggestionReplyTests extends MembershipTestDatabase {
    private static final LocalDate START = LocalDate.now().plusDays(30);

    @Autowired
    private SuggestionService service;

    @Autowired
    private SuggestionReplyListener listener;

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
    private RegionalEvent event;
    private UUID favourite;

    // A Premium customer whose favourite was just sent to PP.
    @BeforeEach
    void requested() {
        MembershipPlan plan = memberships.findPlanOnSale(MembershipPlan.PREMIUM_ANNUAL).orElseThrow();
        UUID purchase = UUID.randomUUID();
        Instant start = Instant.now().minus(Duration.ofDays(1));
        memberships.insertPending(purchase, customer, plan);
        memberships.activate(purchase, UUID.randomUUID(), start, start.plus(Duration.ofDays(365)));
        event = new RegionalEvent(UUID.randomUUID(), "City Festival", "Annual festival",
                events.findCity("hcmc").orElseThrow(), null, "Nguyen Hue", START, START.plusDays(1), 1);
        events.insert(event, UUID.randomUUID());
        favourite = favourites.save(customer, event.eventId(), Instant.now()).orElseThrow();
        service.sweep();
    }

    @Test
    void theTopTwoProvidersAreAnnouncedToTheCustomer() {
        listener.onMessage(answer(List.of(provider("p-1", "https://cdn.example.com/1.webp", 4.6),
                provider("p-2", "http://cdn.example.com/2.webp", null), provider("p-3", null, 4.0))));

        JsonNode ready = announced().getFirst();
        assertThat(ready.get("customerId").asText()).isEqualTo(customer.toString());
        assertThat(ready.get("favoriteId").asText()).isEqualTo(favourite.toString());
        assertThat(ready.get("eventName").asText()).isEqualTo("City Festival");
        assertThat(ready.get("cityName").asText()).isEqualTo("Ho Chi Minh City");
        assertThat(ready.get("venue").asText()).isEqualTo("Nguyen Hue");
        assertThat(ready.get("startDate").asText()).isEqualTo(START.toString());
        assertThat(ready.get("searchLink").asText()).isEqualTo("/search?country=VN&city=hcmc");
        assertThat(ready.get("providers").findValuesAsText("providerId")).containsExactly("p-1", "p-2");
        JsonNode first = ready.at("/providers/0");
        assertThat(first.get("name").asText()).isEqualTo("Hotel p-1");
        assertThat(first.get("category").asText()).isEqualTo("HOTEL");
        assertThat(first.get("logoUrl").asText()).isEqualTo("https://cdn.example.com/1.webp");
        assertThat(first.at("/pricePerNight/amount").asLong()).isEqualTo(8500);
        assertThat(first.get("overallRating").asDouble()).isEqualTo(4.6);
        assertThat(ready.at("/providers/1/logoUrl").isNull()).isTrue();
        assertThat(ready.at("/providers/1/overallRating").isNull()).isTrue();
        assertThat(request()).isEqualTo("ANSWERED");
        assertThat(schedule()).isEqualTo("DELIVERED");
    }

    @Test
    void aRepeatedReplyIsAnnouncedOnce() {
        String reply = answer(List.of(provider("p-1", null, 4.6)));

        listener.onMessage(reply);
        listener.onMessage(reply);
        listener.onMessage(answer(List.of(provider("p-2", null, 4.0)))); // the answer to a resend

        assertThat(announced()).hasSize(1);
    }

    @Test
    void aCityWithoutProvidersIsStillAnnounced() {
        listener.onMessage(answer(List.of()));

        assertThat(announced()).singleElement()
                .satisfies(ready -> assertThat(ready.get("providers").isEmpty()).isTrue());
    }

    @Test
    void aReplyForARemovedFavouriteIsSkippedAlsoWhenItWasSavedAgain() {
        String reply = answer(List.of(provider("p-1", null, 4.6)));
        favourites.remove(customer, event.eventId(), Instant.now());
        favourites.save(customer, event.eventId(), Instant.now());

        listener.onMessage(reply);

        assertThat(announced()).isEmpty();
        assertThat(request()).isEqualTo("SKIPPED");
    }

    @Test
    void aReplyAboutAnEditedEventIsSkippedAndAskedAgain() {
        String reply = answer(List.of(provider("p-1", null, 4.6)));
        events.update(new RegionalEvent(event.eventId(), "Moved Festival", event.description(),
                events.findCity("da-nang").orElseThrow(), null, event.venue(), START, START, 1));

        listener.onMessage(reply);

        assertThat(announced()).isEmpty();
        assertThat(request()).isEqualTo("SKIPPED");
        service.sweep();
        assertThat(request()).isEqualTo("PENDING");
        listener.onMessage(answer(List.of(provider("p-9", null, 4.6))));
        assertThat(announced()).singleElement()
                .satisfies(ready -> assertThat(ready.get("city").asText()).isEqualTo("da-nang"));
    }

    @Test
    void aCustomerWhosePremiumEndedIsNotNotified() {
        String reply = answer(List.of(provider("p-1", null, 4.6)));
        jdbc.update("UPDATE membership_subscription SET period_end = now() - interval '1 second' "
                + "WHERE customer_id = ?", customer);

        listener.onMessage(reply);
        service.sweep();

        assertThat(announced()).isEmpty();
        assertThat(request()).isEqualTo("SKIPPED");
        assertThat(schedule()).isEqualTo("SCHEDULED");
    }

    @Test
    void onlyAFinalErrorEndsTheRequest() {
        listener.onMessage(reply(Map.of("error",
                Map.of("code", "TEMPORARILY_UNAVAILABLE", "message", "Later.", "retryable", true))));
        assertThat(request()).isEqualTo("PENDING");

        listener.onMessage(reply(Map.of("error",
                Map.of("code", "EVENT_ENDED", "message", "Ended.", "retryable", false))));
        assertThat(request()).isEqualTo("FAILED");
        assertThat(schedule()).isEqualTo("FAILED");
        assertThat(announced()).isEmpty();
    }

    @Test
    void aFinalErrorAboutAnOlderVersionIsSkippedAndAskedAgain() {
        String refusal = reply(Map.of("error",
                Map.of("code", "EVENT_ENDED", "message", "Ended.", "retryable", false)));
        String first = correlationId();
        events.update(new RegionalEvent(event.eventId(), "Moved Festival", event.description(),
                events.findCity("da-nang").orElseThrow(), null, event.venue(), START.plusDays(5), START.plusDays(6),
                1));

        listener.onMessage(refusal);

        assertThat(request()).isEqualTo("SKIPPED");
        assertThat(schedule()).isEqualTo("SCHEDULED");
        service.sweep();
        assertThat(request()).isEqualTo("PENDING");
        assertThat(correlationId()).isNotEqualTo(first);
    }

    @Test
    void repliesThatDoNotBelongToTheRequestAreIgnored() {
        listener.onMessage("not json");
        listener.onMessage(reply(Map.of()));
        listener.onMessage(reply(Map.of("data", Map.of("favoriteId", UUID.randomUUID(), "eventId", event.eventId(),
                "providers", List.of()))));
        listener.onMessage(codec.encode(KafkaEnvelope.event("event.suggestions.response",
                UUID.randomUUID().toString(), Map.of("data", Map.of("favoriteId", favourite, "eventId",
                        event.eventId(), "providers", List.of())))));

        assertThat(announced()).isEmpty();
        assertThat(request()).isEqualTo("PENDING");
    }

    private String answer(List<Map<String, Object>> providers) {
        return reply(Map.of("data", Map.of("favoriteId", favourite, "eventId", event.eventId(),
                "providers", providers)));
    }

    // PP's reply to the latest request of the favourite.
    private String reply(Map<String, Object> payload) {
        return codec.encode(KafkaEnvelope.event("event.suggestions.response", correlationId(), payload));
    }

    private String correlationId() {
        return jdbc.queryForObject("SELECT correlation_id::text FROM suggestion_request "
                + "WHERE favorite_id = ? ORDER BY created_at DESC LIMIT 1", String.class, favourite);
    }

    private static Map<String, Object> provider(String id, String logoUrl, Double rating) {
        Map<String, Object> provider = new HashMap<>(); // Map.of refuses null
        provider.put("providerId", id);
        provider.put("name", "Hotel " + id);
        provider.put("category", "HOTEL");
        provider.put("logoUrl", logoUrl);
        provider.put("pricePerNight", Map.of("amount", 8500, "currency", "USD"));
        provider.put("overallRating", rating);
        return provider;
    }

    private String request() {
        return jdbc.queryForObject("SELECT status FROM suggestion_request WHERE favorite_id = ? "
                + "ORDER BY created_at DESC LIMIT 1", String.class, favourite);
    }

    private String schedule() {
        return jdbc.queryForObject("SELECT notify_status FROM event_favorite WHERE favorite_id = ?", String.class,
                favourite);
    }

    private List<JsonNode> announced() {
        return jdbc.queryForList("SELECT envelope::text FROM outbox_event WHERE topic = 'rs.cp.membership.events' "
                        + "AND message_type = 'event.suggestions.ready' AND message_key = ? ORDER BY id",
                String.class, customer.toString()).stream().map(json -> codec.decode(json).payload()).toList();
    }
}
