package vn.rmit.roomscanner.cp.membership;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import vn.rmit.roomscanner.cp.membership.repository.FavouriteRepository;

// HTTP-12 through the controller, the error envelope and the real database.
@AutoConfigureMockMvc
@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false"})
class AdminEventApiTests extends MembershipTestDatabase {
    private static final String EVENTS = "/api/v1/admin/events";
    private static final String FESTIVAL = """
            {"name": "Hung Kings' Temple Festival", "description": "Annual national festival", "city": "viet-tri",
             "province": "Phu Tho", "venue": "Hung Temple", "startDate": "2027-04-12", "endDate": "2027-04-14"}""";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private FavouriteRepository favourites;

    @Test
    void anAdminCreatesAnEventWithItsLocation() throws Exception {
        MockHttpServletResponse response = admin(post(EVENTS), FESTIVAL);

        assertThat(response.getStatus()).isEqualTo(201);
        JsonNode created = data(response);
        assertThat(created.get("name").asText()).isEqualTo("Hung Kings' Temple Festival");
        assertThat(created.get("city").asText()).isEqualTo("viet-tri");
        assertThat(created.get("cityName").asText()).isEqualTo("Viet Tri");
        assertThat(created.get("province").asText()).isEqualTo("Phu Tho");
        assertThat(created.get("country").asText()).isEqualTo("VN");
        assertThat(created.get("venue").asText()).isEqualTo("Hung Temple");
        assertThat(created.get("startDate").asText()).isEqualTo("2027-04-12");
        assertThat(created.get("startsAt").asText()).isEqualTo("2027-04-11T17:00:00Z");
        assertThat(created.get("endsAt").asText()).isEqualTo("2027-04-14T16:59:59Z");
        assertThat(created.get("favouriteCount").asLong()).isZero();
        assertThat(listed(created.get("eventId").asText())).isEqualTo(created);
    }

    @Test
    void anEditChangesOnlyTheFieldsThatWereSent() throws Exception {
        String id = create();
        favourites.save(UUID.randomUUID(), UUID.fromString(id), Instant.now());

        MockHttpServletResponse response = admin(patch(EVENTS + "/" + id), """
                {"description": "Offerings and a procession", "province": ""}""");

        assertThat(response.getStatus()).isEqualTo(200);
        JsonNode edited = data(response);
        assertThat(edited.get("description").asText()).isEqualTo("Offerings and a procession");
        assertThat(edited.get("province").isNull()).isTrue();
        assertThat(edited.get("name").asText()).isEqualTo("Hung Kings' Temple Festival");
        assertThat(edited.get("favouriteCount").asLong()).isEqualTo(1);
        assertThat(listed(id)).isEqualTo(edited);
    }

    @Test
    void aDeletedEventDisappearsWithItsFavourites() throws Exception {
        String id = create();
        UUID customer = UUID.randomUUID();
        favourites.save(customer, UUID.fromString(id), Instant.now());

        assertThat(admin(delete(EVENTS + "/" + id), null).getStatus()).isEqualTo(204);

        assertThat(listed(id)).isNull();
        assertThat(favourites.findActive(customer, UUID.fromString(id))).isEmpty();
        assertNotFound(admin(delete(EVENTS + "/" + id), null));
        assertNotFound(admin(patch(EVENTS + "/" + id), "{}"));
    }

    @Test
    void everyInvalidFieldIsReportedAtOnce() throws Exception {
        MockHttpServletResponse response = admin(post(EVENTS), """
                {"name": " ", "description": "%s", "city": "", "startDate": "2027-04-12"}"""
                .formatted("x".repeat(2001)));

        assertThat(response.getStatus()).isEqualTo(400);
        JsonNode error = json.readTree(response.getContentAsString()).get("error");
        assertThat(error.get("code").asText()).isEqualTo("VALIDATION_ERROR");
        assertThat(error.get("fieldErrors").findValuesAsText("field"))
                .containsExactlyInAnyOrder("name", "description", "venue", "city", "endDate");
    }

    @Test
    void anEventCannotEndBeforeItStarts() throws Exception {
        String id = create();

        MockHttpServletResponse response = admin(patch(EVENTS + "/" + id), """
                {"endDate": "2027-04-11"}""");

        assertThat(response.getStatus()).isEqualTo(400);
        JsonNode problem = json.readTree(response.getContentAsString()).at("/error/fieldErrors/0");
        assertThat(problem.get("field").asText()).isEqualTo("endDate");
        assertThat(problem.get("message").asText()).isEqualTo("End date must not be before start date.");
        assertThat(listed(id).get("endDate").asText()).isEqualTo("2027-04-14");
    }

    @Test
    void unreadableRequestsAreRefused() throws Exception {
        assertThat(admin(post(EVENTS), "{\"startDate\": \"12/04/2027\"}").getStatus()).isEqualTo(400);
        assertThat(admin(post(EVENTS), "not json").getStatus()).isEqualTo(400);
        assertNotFound(admin(delete(EVENTS + "/not-a-uuid"), null));
        assertNotFound(admin(patch(EVENTS + "/" + UUID.randomUUID()), "{}"));
    }

    @Test
    void theFormOffersThePartnersCities() throws Exception {
        MockHttpServletResponse response = admin(get(EVENTS + "/cities"), null);

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(data(response).get("items").findValuesAsText("code")).contains("hcmc", "viet-tri", "new-york");
    }

    @Test
    void onlyAdminsManageEvents() throws Exception {
        String id = create();

        for (MockHttpServletRequestBuilder request : requests(id)) {
            assertThat(call(request, "CUSTOMER", FESTIVAL).getStatus()).isEqualTo(403);
        }
        for (MockHttpServletRequestBuilder request : requests(id)) {
            assertThat(mvc.perform(request.contentType(MediaType.APPLICATION_JSON).content(FESTIVAL)).andReturn()
                    .getResponse().getStatus()).isEqualTo(401);
        }
        assertThat(listed(id)).isNotNull();
    }

    private static List<MockHttpServletRequestBuilder> requests(String id) {
        return List.of(get(EVENTS), get(EVENTS + "/cities"), post(EVENTS), patch(EVENTS + "/" + id),
                delete(EVENTS + "/" + id));
    }

    private String create() throws Exception {
        return data(admin(post(EVENTS), FESTIVAL)).get("eventId").asText();
    }

    // The event in the admin list, or null when it is not there.
    private JsonNode listed(String id) throws Exception {
        for (JsonNode event : data(admin(get(EVENTS), null)).get("items")) {
            if (id.equals(event.get("eventId").asText())) {
                return event;
            }
        }
        return null;
    }

    private void assertNotFound(MockHttpServletResponse response) throws Exception {
        assertThat(response.getStatus()).isEqualTo(404);
        assertThat(json.readTree(response.getContentAsString()).at("/error/code").asText())
                .isEqualTo("EVENT_NOT_FOUND");
    }

    private MockHttpServletResponse admin(MockHttpServletRequestBuilder request, String body) throws Exception {
        return call(request, "ADMIN", body);
    }

    private MockHttpServletResponse call(MockHttpServletRequestBuilder request, String role, String body)
            throws Exception {
        request.header("X-User-Id", UUID.randomUUID().toString()).header("X-User-Role", role);
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mvc.perform(request).andReturn().getResponse();
    }

    private JsonNode data(MockHttpServletResponse response) throws Exception {
        return json.readTree(response.getContentAsString()).get("data");
    }
}