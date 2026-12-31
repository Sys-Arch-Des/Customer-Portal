package vn.rmit.roomscanner.cp.membership;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import vn.rmit.roomscanner.cp.membership.domain.MembershipPlan;
import vn.rmit.roomscanner.cp.membership.domain.RegionalEvent;
import vn.rmit.roomscanner.cp.membership.repository.EventRepository;
import vn.rmit.roomscanner.cp.membership.repository.MembershipRepository;

// HTTP-11 and HTTP-13 through the controller, the error envelope and the real database.
@AutoConfigureMockMvc
@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false"})
class EventApiTests extends MembershipTestDatabase {
    private static final String EVENTS = "/api/v1/events";
    // Events start or end at least two days from today, so the time zone of the machine does not matter.
    private static final LocalDate TODAY = LocalDate.now();

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private EventRepository events;

    @Autowired
    private MembershipRepository memberships;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void aPremiumCustomerSeesOpenEventsAndTheirDetails() throws Exception {
        UUID customer = premium();
        RegionalEvent ongoing = create(TODAY.minusDays(2), TODAY.plusDays(2));
        RegionalEvent upcoming = create(TODAY.plusDays(200), TODAY.plusDays(201));
        RegionalEvent past = create(TODAY.minusDays(9), TODAY.minusDays(7));

        List<String> listed = data(call(get(EVENTS), customer)).get("items").findValuesAsText("eventId");
        JsonNode details = data(call(get(EVENTS + "/" + upcoming.eventId()), customer));

        assertThat(listed).containsSubsequence(ongoing.eventId().toString(), upcoming.eventId().toString())
                .doesNotContain(past.eventId().toString());
        assertThat(details.get("name").asText()).isEqualTo("Hung Kings' Temple Festival");
        assertThat(details.get("city").asText()).isEqualTo("viet-tri");
        assertThat(details.get("cityName").asText()).isEqualTo("Viet Tri");
        assertThat(details.get("country").asText()).isEqualTo("VN");
        assertThat(details.get("venue").asText()).isEqualTo("Hung Temple");
        assertThat(details.get("startDate").asText()).isEqualTo(upcoming.startDate().toString());
        assertThat(details.get("startsAt").asText()).isEqualTo(upcoming.startsAt().toString());
        assertThat(details.get("isFavourite").asBoolean(true)).isFalse();
    }

    @Test
    void standardAndExpiredCustomersGetNoEventContent() throws Exception {
        RegionalEvent event = create(TODAY.plusDays(10), TODAY.plusDays(11));
        UUID standard = UUID.randomUUID();
        UUID expired = member(Instant.now().minus(Duration.ofDays(366)), Instant.now().minusSeconds(1));

        for (UUID customer : List.of(standard, expired)) {
            for (MockHttpServletRequestBuilder request : requests(event)) {
                MockHttpServletResponse response = call(request, customer);
                assertThat(response.getStatus()).isEqualTo(403);
                assertThat(code(response)).isEqualTo("PREMIUM_REQUIRED");
                assertThat(response.getContentAsString()).doesNotContain("Hung");
            }
            assertThat(favourites(customer)).isZero();
        }
    }

    @Test
    void guestsAndAdminsAreRefused() throws Exception {
        RegionalEvent event = create(TODAY.plusDays(10), TODAY.plusDays(11));

        for (MockHttpServletRequestBuilder request : requests(event)) {
            assertThat(mvc.perform(request).andReturn().getResponse().getStatus()).isEqualTo(401);
        }
        for (MockHttpServletRequestBuilder request : requests(event)) {
            assertThat(call(request, premium(), "ADMIN").getStatus()).isEqualTo(403);
        }
    }

    @Test
    void aFavouriteIsStillThereAfterAReload() throws Exception {
        UUID customer = premium();
        RegionalEvent event = create(TODAY.plusDays(10), TODAY.plusDays(11));

        MockHttpServletResponse response = call(post(favourite(event)), customer);

        assertThat(response.getStatus()).isEqualTo(202);
        JsonNode saved = data(response);
        assertThat(saved.get("eventId").asText()).isEqualTo(event.eventId().toString());
        assertThat(saved.get("isFavourite").asBoolean()).isTrue();
        assertThat(saved.get("suggestionStatus").asText()).isEqualTo("QUEUED");
        assertThat(isFavourite(customer, event)).isTrue();
        assertThat(isFavourite(premium(), event)).isFalse();
    }

    @Test
    void repeatedAndParallelSavesKeepOneFavourite() throws Exception {
        UUID customer = premium();
        RegionalEvent event = create(TODAY.plusDays(10), TODAY.plusDays(11));
        Set<String> ids = new HashSet<>();

        try (ExecutorService pool = Executors.newFixedThreadPool(6)) {
            List<Future<MockHttpServletResponse>> saves = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                saves.add(pool.submit(() -> call(post(favourite(event)), customer)));
            }
            for (Future<MockHttpServletResponse> save : saves) {
                ids.add(data(save.get()).get("favoriteId").asText());
            }
        }

        assertThat(ids).hasSize(1);
        assertThat(favourites(customer)).isEqualTo(1);
    }

    @Test
    void aRemovedFavouriteCanBeSavedAgainUnderANewId() throws Exception {
        UUID customer = premium();
        RegionalEvent event = create(TODAY.plusDays(10), TODAY.plusDays(11));
        String first = data(call(post(favourite(event)), customer)).get("favoriteId").asText();

        assertThat(call(delete(favourite(event)), customer).getStatus()).isEqualTo(204);
        assertThat(call(delete(favourite(event)), customer).getStatus()).isEqualTo(204);
        assertThat(isFavourite(customer, event)).isFalse();

        assertThat(data(call(post(favourite(event)), customer)).get("favoriteId").asText()).isNotEqualTo(first);
    }

    @Test
    void theTwoMonthMilestoneMatchesTheExampleOfTheSrs() {
        RegionalEvent festival = event(LocalDate.of(2027, 4, 12), LocalDate.of(2027, 4, 14));

        // 11 February 2027, 00:00 in Vietnam.
        assertThat(festival.suggestionsDueAt()).isEqualTo(Instant.parse("2027-02-10T17:00:00Z"));
    }

    @Test
    void suggestionsAreDueAtTheMilestoneOrNowWhenItHasPassed() throws Exception {
        UUID customer = premium();
        RegionalEvent later = create(TODAY.plusDays(200), TODAY.plusDays(201));
        RegionalEvent soon = create(TODAY.plusDays(30), TODAY.plusDays(31));
        RegionalEvent ongoing = create(TODAY.minusDays(2), TODAY.plusDays(2));

        for (RegionalEvent event : List.of(later, soon, ongoing)) {
            assertThat(call(post(favourite(event)), customer).getStatus()).isEqualTo(202);
        }

        assertThat(notifyOn(customer, later)).isEqualTo(later.suggestionsDueAt());
        assertThat(notifyOn(customer, soon)).isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
        assertThat(notifyOn(customer, ongoing)).isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
    }

    @Test
    void endedAndUnknownEventsCannotBeFavourites() throws Exception {
        UUID customer = premium();
        RegionalEvent past = create(TODAY.minusDays(9), TODAY.minusDays(7));

        MockHttpServletResponse ended = call(post(favourite(past)), customer);
        MockHttpServletResponse unknown = call(post(EVENTS + "/" + UUID.randomUUID() + "/favourite"), customer);

        assertThat(ended.getStatus()).isEqualTo(409);
        assertThat(code(ended)).isEqualTo("EVENT_ENDED");
        assertThat(unknown.getStatus()).isEqualTo(404);
        assertThat(code(unknown)).isEqualTo("EVENT_NOT_FOUND");
        assertThat(call(get(EVENTS + "/not-a-uuid"), customer).getStatus()).isEqualTo(404);
        assertThat(favourites(customer)).isZero();
    }

    private static List<MockHttpServletRequestBuilder> requests(RegionalEvent event) {
        return List.of(get(EVENTS), get(EVENTS + "/" + event.eventId()), post(favourite(event)),
                delete(favourite(event)));
    }

    private static String favourite(RegionalEvent event) {
        return EVENTS + "/" + event.eventId() + "/favourite";
    }

    private RegionalEvent create(LocalDate start, LocalDate end) {
        RegionalEvent event = event(start, end);
        events.insert(event, UUID.randomUUID());
        return event;
    }

    private RegionalEvent event(LocalDate start, LocalDate end) {
        return new RegionalEvent(UUID.randomUUID(), "Hung Kings' Temple Festival", "Annual national festival",
                events.findCity("viet-tri").orElseThrow(), "Phu Tho", "Hung Temple", start, end, 1);
    }

    private UUID premium() {
        return member(Instant.now().minusSeconds(60), Instant.now().plus(Duration.ofDays(365)));
    }

    private UUID member(Instant from, Instant until) {
        UUID customer = UUID.randomUUID();
        UUID purchase = UUID.randomUUID();
        memberships.insertPending(purchase, customer,
                memberships.findPlanOnSale(MembershipPlan.PREMIUM_ANNUAL).orElseThrow());
        assertThat(memberships.activate(purchase, UUID.randomUUID(), from, until)).isTrue();
        return customer;
    }

    private boolean isFavourite(UUID customer, RegionalEvent event) throws Exception {
        return data(call(get(EVENTS + "/" + event.eventId()), customer)).get("isFavourite").asBoolean();
    }

    private int favourites(UUID customer) {
        return jdbc.queryForObject("SELECT count(*) FROM event_favorite WHERE customer_id = ?", Integer.class,
                customer);
    }

    private Instant notifyOn(UUID customer, RegionalEvent event) {
        return jdbc.queryForObject("SELECT notify_on FROM event_favorite WHERE customer_id = ? AND event_id = ?",
                OffsetDateTime.class, customer, event.eventId()).toInstant();
    }

    private MockHttpServletResponse call(MockHttpServletRequestBuilder request, UUID customer) throws Exception {
        return call(request, customer, "CUSTOMER");
    }

    private MockHttpServletResponse call(MockHttpServletRequestBuilder request, UUID user, String role)
            throws Exception {
        return mvc.perform(request.header("X-User-Id", user.toString()).header("X-User-Role", role)).andReturn()
                .getResponse();
    }

    private String code(MockHttpServletResponse response) throws Exception {
        return json.readTree(response.getContentAsString()).at("/error/code").asText();
    }

    private JsonNode data(MockHttpServletResponse response) throws Exception {
        return json.readTree(response.getContentAsString()).get("data");
    }
}
