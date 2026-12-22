package vn.rmit.roomscanner.cp.notification;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.client.RestClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;

import com.fasterxml.jackson.databind.JsonNode;

import vn.rmit.roomscanner.cp.notification.mail.CustomerContacts;
import vn.rmit.roomscanner.cp.notification.dto.BookingDetails;
import vn.rmit.roomscanner.cp.notification.service.BookingNotifications;
import vn.rmit.roomscanner.cp.notification.service.EmailDelivery;

@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false",
        "cp.notification.email.provider=smtp"})
class NotificationMailpitTests extends NotificationTestDatabase {
    private static final GenericContainer<?> MAILPIT = new GenericContainer<>("axllent/mailpit:v1.29")
            .withExposedPorts(1025, 8025);

    static {
        MAILPIT.start();
    }

    @DynamicPropertySource
    static void mail(DynamicPropertyRegistry registry) {
        registry.add("SMTP_HOST", MAILPIT::getHost);
        registry.add("SMTP_PORT", () -> MAILPIT.getMappedPort(1025));
    }

    @Autowired
    private BookingNotifications notifications;

    @Autowired
    private EmailDelivery delivery;

    @MockitoBean
    private CustomerContacts contacts;

    @Test
    void theConfirmationEmailArrives() throws Exception {
        UUID customer = UUID.randomUUID();
        String email = customer + "@example.com";
        String bookingId = UUID.randomUUID().toString();
        org.mockito.Mockito.when(contacts.emailOf(org.mockito.ArgumentMatchers.any()))
                .thenAnswer(call -> call.getArgument(0) + "@example.com");
        notifications.confirmed(new BookingDetails(bookingId, customer, "Khách sạn Hương",
                LocalDate.of(2027, 1, 10), LocalDate.of(2027, 1, 12), 12000, "USD"));
        delivery.sendDue();

        RestClient mailpit = RestClient.create("http://" + MAILPIT.getHost() + ":" + MAILPIT.getMappedPort(8025));
        JsonNode messages = null;
        for (int attempt = 0; attempt < 50 && (messages == null || messages.isEmpty()); attempt++) {
            Thread.sleep(100);
            messages = mailpit.get()
                    .uri(uri -> uri.path("/api/v1/search").queryParam("query", "to:" + email).build())
                    .retrieve().body(JsonNode.class).path("messages");
        }
        assertThat(messages).hasSize(1);
        JsonNode message = mailpit.get().uri("/api/v1/message/{id}", messages.get(0).path("ID").asText())
                .retrieve().body(JsonNode.class);
        assertThat(message.path("Subject").asText()).isEqualTo("Your RoomScanner booking is confirmed");
        assertThat(message.path("Text").asText()).contains(bookingId, "Khách sạn Hương", "120.00 USD");
    }
}
