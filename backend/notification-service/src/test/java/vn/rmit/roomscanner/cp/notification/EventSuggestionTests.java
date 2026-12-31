package vn.rmit.roomscanner.cp.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.notification.dto.BookingDetails;
import vn.rmit.roomscanner.cp.notification.messaging.MembershipStatusListener;
import vn.rmit.roomscanner.cp.notification.service.BookingNotifications;

// event.suggestions.ready from Membership to HTTP-14 (CP-EVENT-M03).
@AutoConfigureMockMvc
@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false"})
class EventSuggestionTests extends NotificationTestDatabase {
    private static final String PATH = "/api/v1/notifications";

    @Autowired
    private MembershipStatusListener listener;

    @Autowired
    private BookingNotifications bookings;

    @Autowired
    private EnvelopeCodec codec;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper json;

    private final UUID customer = UUID.randomUUID();
    private final UUID favourite = UUID.randomUUID();
    private final UUID event = UUID.randomUUID();

    @Test
    void showsTheEventItsLocationTheProvidersAndTheSearchLink() throws Exception {
        listener.onMessage(message(ready()));

        JsonNode item = inbox(customer).get(0);
        assertThat(item.get("type").asText()).isEqualTo("EVENT_SUGGESTIONS");
        assertThat(item.get("sourceType").asText()).isEqualTo("EVENT");
        assertThat(item.get("title").asText()).isEqualTo("Places to stay for City Festival");
        assertThat(item.get("message").asText())
                .isEqualTo("City Festival is at Nguyen Hue, Ho Chi Minh City, from 2099-03-20 to 2099-03-21.");
        assertThat(item.get("eventId").asText()).isEqualTo(event.toString());
        assertThat(item.get("favoriteId").asText()).isEqualTo(favourite.toString());
        assertThat(item.get("searchLink").asText()).isEqualTo("/search?country=VN&city=hcmc");
        assertThat(item.at("/event/name").asText()).isEqualTo("City Festival");
        assertThat(item.at("/event/venue").asText()).isEqualTo("Nguyen Hue");
        assertThat(item.at("/event/startDate").asText()).isEqualTo("2099-03-20");
        assertThat(item.at("/event/startsAt").asText()).isEqualTo("2099-03-19T17:00:00Z");
        assertThat(item.get("suggestedProviders")).hasSize(2);
        assertThat(item.at("/suggestedProviders/0/name").asText()).isEqualTo("Example Hotel");
        assertThat(item.at("/suggestedProviders/0/category").asText()).isEqualTo("HOTEL");
        assertThat(item.at("/suggestedProviders/0/logoUrl").asText()).isEqualTo("https://example.com/p-1.webp");
        assertThat(item.at("/suggestedProviders/0/pricePerNight/amount").asLong()).isEqualTo(8500);
        assertThat(item.at("/suggestedProviders/0/overallRating").asDouble()).isEqualTo(4.6);
        assertThat(item.at("/suggestedProviders/1/logoUrl").isNull()).isTrue();
    }

    @Test
    void keepsTheDetailsAfterItWasRead() throws Exception {
        listener.onMessage(message(ready()));
        String id = inbox(customer).get(0).get("notificationId").asText();

        JsonNode read = data(send(patch(PATH + "/" + id + "/read"), customer));

        assertThat(read.get("isRead").asBoolean()).isTrue();
        assertThat(read.get("suggestedProviders")).hasSize(2);
    }

    @Test
    void storesOneNotificationPerFavouriteForItsCustomerOnly() throws Exception {
        listener.onMessage(message(ready()));
        listener.onMessage(message(ready())); // the same favourite in a new message

        assertThat(inbox(customer)).hasSize(1);
        assertThat(inbox(UUID.randomUUID())).isEmpty();
    }

    @Test
    void skipsAMessageWithoutARequiredField() throws Exception {
        Map<String, Object> incomplete = ready();
        incomplete.remove("searchLink");

        listener.onMessage(message(incomplete));

        assertThat(inbox(customer)).isEmpty();
    }

    @Test
    void skipsADelayedSuggestionForAnEndedEventButKeepsStoredOnes() throws Exception {
        listener.onMessage(message(ready()));
        Map<String, Object> late = ready();
        late.put("favoriteId", UUID.randomUUID());
        late.put("startsAt", Instant.now().minus(Duration.ofDays(2)).toString());
        late.put("endsAt", Instant.now().minusSeconds(1).toString());

        listener.onMessage(message(late));

        JsonNode items = inbox(customer);
        assertThat(items).hasSize(1);
        assertThat(items.get(0).get("favoriteId").asText()).isEqualTo(favourite.toString());
    }

    @Test
    void bookingNotificationsHaveNoEventFields() throws Exception {
        bookings.confirmed(new BookingDetails(UUID.randomUUID().toString(), customer, "Example Hotel",
                LocalDate.of(2027, 1, 10), LocalDate.of(2027, 1, 12), 12000, "USD"));

        JsonNode item = inbox(customer).get(0);
        assertThat(item.has("event")).isFalse();
        assertThat(item.has("suggestedProviders")).isFalse();
        assertThat(item.has("searchLink")).isFalse();
    }

    private String message(Map<String, Object> payload) {
        return codec.encode(KafkaEnvelope.event("event.suggestions.ready", favourite.toString(), payload));
    }

    private Map<String, Object> ready() {
        Map<String, Object> hotel = Map.of("providerId", "p-1", "name", "Example Hotel", "category", "HOTEL",
                "logoUrl", "https://example.com/p-1.webp", "pricePerNight", Map.of("amount", 8500, "currency", "USD"),
                "overallRating", 4.6);
        Map<String, Object> homestay = Map.of("providerId", "p-2", "name", "Example Homestay", "category", "HOMESTAY",
                "pricePerNight", Map.of("amount", 7000, "currency", "USD"));
        Map<String, Object> ready = new HashMap<>();
        ready.put("favoriteId", favourite);
        ready.put("customerId", customer);
        ready.put("eventId", event);
        ready.put("eventName", "City Festival");
        ready.put("city", "hcmc");
        ready.put("cityName", "Ho Chi Minh City");
        ready.put("country", "VN");
        ready.put("venue", "Nguyen Hue");
        ready.put("startDate", "2099-03-20");
        ready.put("endDate", "2099-03-21");
        ready.put("startsAt", "2099-03-19T17:00:00Z");
        ready.put("endsAt", "2099-03-21T16:59:59Z");
        ready.put("searchLink", "/search?country=VN&city=hcmc");
        ready.put("providers", List.of(hotel, homestay));
        return ready;
    }

    private JsonNode inbox(UUID owner) throws Exception {
        return data(send(get(PATH), owner)).get("items");
    }

    private MockHttpServletResponse send(MockHttpServletRequestBuilder request, UUID owner) throws Exception {
        return mvc.perform(request.header("X-User-Id", owner).header("X-User-Role", "CUSTOMER"))
                .andReturn().getResponse();
    }

    private JsonNode data(MockHttpServletResponse response) throws Exception {
        assertThat(response.getStatus()).isEqualTo(200);
        return json.readTree(response.getContentAsString()).get("data");
    }
}
