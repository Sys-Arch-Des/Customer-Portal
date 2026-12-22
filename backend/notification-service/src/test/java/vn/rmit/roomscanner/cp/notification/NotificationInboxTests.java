package vn.rmit.roomscanner.cp.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;

import java.time.LocalDate;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import vn.rmit.roomscanner.cp.notification.dto.BookingDetails;
import vn.rmit.roomscanner.cp.notification.service.BookingNotifications;

@AutoConfigureMockMvc
@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false"})
class NotificationInboxTests extends NotificationTestDatabase {
    private static final String PATH = "/api/v1/notifications";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private BookingNotifications notifications;

    @Test
    void listsNewestFirstAndFollowsTheCursor() throws Exception {
        UUID customer = UUID.randomUUID();
        confirm(customer, "First Hotel");
        confirm(customer, "Second Hotel");
        confirm(customer, "Third Hotel");

        JsonNode first = data(send(get(PATH).param("limit", "2"), customer));
        JsonNode second = data(send(get(PATH).param("limit", "2")
                .param("cursor", first.get("nextCursor").asText()), customer));

        assertThat(first.get("items")).hasSize(2);
        assertThat(first.at("/items/0/message").asText())
                .isEqualTo("Your booking at Third Hotel from 2027-01-10 to 2027-01-12 is confirmed.");
        assertThat(first.at("/items/0/isRead").asBoolean()).isFalse();
        assertThat(second.get("items")).hasSize(1);
        assertThat(second.at("/items/0/message").asText()).contains("First Hotel");
        assertThat(second.get("nextCursor").isNull()).isTrue();
    }

    @Test
    void marksANotificationReadAndAcceptsTheSameRequestAgain() throws Exception {
        UUID customer = UUID.randomUUID();
        confirm(customer, "Example Hotel");
        String id = data(send(get(PATH), customer)).at("/items/0/notificationId").asText();

        assertThat(data(send(patch(PATH + "/" + id + "/read"), customer)).get("isRead").asBoolean()).isTrue();
        assertThat(send(patch(PATH + "/" + id + "/read"), customer).getStatus()).isEqualTo(200);
        assertThat(data(send(get(PATH), customer)).at("/items/0/isRead").asBoolean()).isTrue();
    }

    @Test
    void anotherCustomerCanNeitherSeeNorMarkIt() throws Exception {
        UUID owner = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        confirm(owner, "Example Hotel");
        String id = data(send(get(PATH), owner)).at("/items/0/notificationId").asText();

        assertThat(data(send(get(PATH), other)).get("items")).isEmpty();
        assertThat(send(patch(PATH + "/" + id + "/read"), other).getStatus()).isEqualTo(404);
        assertThat(data(send(get(PATH), owner)).at("/items/0/isRead").asBoolean()).isFalse();
    }

    @Test
    void refusesBadInputAndMissingIdentity() throws Exception {
        UUID customer = UUID.randomUUID();

        assertThat(send(get(PATH).param("limit", "51"), customer).getStatus()).isEqualTo(400);
        assertThat(send(get(PATH).param("limit", "x"), customer).getStatus()).isEqualTo(400);
        assertThat(send(get(PATH).param("cursor", "zz"), customer).getStatus()).isEqualTo(400);
        assertThat(mvc.perform(get(PATH)).andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(mvc.perform(get(PATH).header("X-User-Id", customer).header("X-User-Role", "ADMIN"))
                .andReturn().getResponse().getStatus()).isEqualTo(403);
    }

    private void confirm(UUID customer, String providerName) {
        notifications.confirmed(new BookingDetails(UUID.randomUUID().toString(), customer, "minh@example.com",
                providerName, LocalDate.of(2027, 1, 10), LocalDate.of(2027, 1, 12), 12000, "USD"));
    }

    private MockHttpServletResponse send(MockHttpServletRequestBuilder request, UUID customer) throws Exception {
        return mvc.perform(request.header("X-User-Id", customer).header("X-User-Role", "CUSTOMER"))
                .andReturn().getResponse();
    }

    private JsonNode data(MockHttpServletResponse response) throws Exception {
        assertThat(response.getStatus()).isEqualTo(200);
        return json.readTree(response.getContentAsString()).get("data");
    }
}
