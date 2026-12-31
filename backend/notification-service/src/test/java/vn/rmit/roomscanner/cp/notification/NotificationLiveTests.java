package vn.rmit.roomscanner.cp.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Type;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Base64;
import java.util.Date;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.List;
import java.time.Duration;

import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.messaging.converter.MappingJackson2MessageConverter;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.messaging.simp.user.SimpUserRegistry;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import org.testcontainers.containers.GenericContainer;

import com.fasterxml.jackson.databind.JsonNode;
import com.nimbusds.jose.EncryptionMethod;
import com.nimbusds.jose.JWEAlgorithm;
import com.nimbusds.jose.JWEHeader;
import com.nimbusds.jose.crypto.DirectEncrypter;
import com.nimbusds.jwt.EncryptedJWT;
import com.nimbusds.jwt.JWTClaimsSet;

import vn.rmit.roomscanner.cp.notification.domain.TemplateCode;
import vn.rmit.roomscanner.cp.notification.dto.BookingDetails;
import vn.rmit.roomscanner.cp.notification.service.BookingNotifications;
import vn.rmit.roomscanner.cp.notification.dto.EventSuggestions;
import vn.rmit.roomscanner.cp.notification.dto.EventSuggestionsReady;
import vn.rmit.roomscanner.cp.notification.service.EventNotifications;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "eureka.client.enabled=false",
        "cp.messaging.outbox.relay-enabled=false",
        "cp.notification.live-check-interval=500ms"})
class NotificationLiveTests extends NotificationTestDatabase{
    private static final String KEY = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=";
    private static final String UPDATES = "/user/queue/booking-updates";

    private static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    static {
        REDIS.start();
    }

    @DynamicPropertySource
    static void live(DynamicPropertyRegistry registry) {
        registry.add("REVOCATION_REDIS_HOST", REDIS::getHost);
        registry.add("REVOCATION_REDIS_PORT", () -> REDIS.getMappedPort(6379));
        registry.add("JWE_KEY_BASE64", () -> KEY);
    }

    @LocalServerPort
    private int port;

    @Autowired
    private BookingNotifications notifications;

    @Autowired
    private EventNotifications suggestions;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private SimpUserRegistry users;

    @Test
    void pushesOnceAndOnlyToTheOwner() throws Exception {
        UUID owner = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        Client ownerClient = subscribed(owner, UUID.randomUUID().toString());
        Client otherClient = subscribed(other, UUID.randomUUID().toString());
        BookingDetails booking = new BookingDetails(UUID.randomUUID().toString(), owner,
                "Example Hotel", LocalDate.of(2027, 1, 10), LocalDate.of(2027, 1, 12), 12000, "USD");

        notifications.confirmed(booking);
        notifications.confirmed(booking);

        JsonNode pushed = ownerClient.messages.poll(5, TimeUnit.SECONDS);
        assertThat(pushed).isNotNull();
        assertThat(pushed.get("type").asText()).isEqualTo("BOOKING_CONFIRMED");
        assertThat(pushed.get("sourceId").asText()).isEqualTo(booking.bookingId());
        assertThat(ownerClient.messages.poll(1, TimeUnit.SECONDS)).as("a repeated outcome is not pushed").isNull();
        assertThat(otherClient.messages).isEmpty();
    }

    // M2-40 AC 3: a PP-side cancellation and the actual return outcome arrive live, each once.
    @Test
    void pushesTheCancellationAndTheReturnOutcomeOnceEach() throws Exception {
        UUID owner = UUID.randomUUID();
        Client client = subscribed(owner, UUID.randomUUID().toString());
        BookingDetails booking = new BookingDetails(UUID.randomUUID().toString(), owner,
                "Example Hotel", LocalDate.of(2027, 1, 10), LocalDate.of(2027, 1, 12), 12000, "USD");

        notifications.cancelled(booking);
        notifications.cancelled(booking);
        notifications.returnOutcome(booking, TemplateCode.BOOKING_RETURN_SUCCEEDED);
        notifications.returnOutcome(booking, TemplateCode.BOOKING_RETURN_SUCCEEDED);

        JsonNode cancelled = client.messages.poll(5, TimeUnit.SECONDS);
        JsonNode returned = client.messages.poll(5, TimeUnit.SECONDS);
        assertThat(cancelled).isNotNull();
        assertThat(cancelled.get("type").asText()).isEqualTo("BOOKING_CANCELLED");
        assertThat(returned).isNotNull();
        assertThat(returned.get("type").asText()).isEqualTo("BOOKING_RETURN_SUCCEEDED");
        assertThat(returned.get("title").asText()).isEqualTo("Your return payment is complete");
        assertThat(returned.get("message").asText()).isEqualTo("The payment provider confirmed the return for your "
                + "cancelled booking at Example Hotel from 2027-01-10 to 2027-01-12.");
        assertThat(client.messages.poll(1, TimeUnit.SECONDS)).as("repeats are not pushed").isNull();
    }

    @Test
    void pushesStaySuggestionsWithTheirDetails() throws Exception {
        UUID customer = UUID.randomUUID();
        Client client = subscribed(customer, UUID.randomUUID().toString());

        suggestions.suggest(ready(customer, Instant.now().minusSeconds(1))); // ended, so it is not pushed
        suggestions.suggest(ready(customer, Instant.now().plus(Duration.ofDays(1))));

        JsonNode pushed = client.messages.poll(5, TimeUnit.SECONDS);
        assertThat(pushed).isNotNull();
        assertThat(pushed.get("type").asText()).isEqualTo("EVENT_SUGGESTIONS");
        assertThat(pushed.at("/suggestedProviders/0/name").asText()).isEqualTo("Example Hotel");
        assertThat(pushed.get("searchLink").asText()).isEqualTo("/search?country=VN&city=hcmc");
        assertThat(client.messages.poll(1, TimeUnit.SECONDS)).as("only the event that is still open").isNull();
    }

    private static EventSuggestionsReady ready(UUID customer, Instant endsAt) {
        return new EventSuggestionsReady(UUID.randomUUID(), customer, UUID.randomUUID(), "City Festival", "hcmc",
                "Ho Chi Minh City", "VN", "Nguyen Hue", LocalDate.now(), LocalDate.now(),
                endsAt.minus(Duration.ofDays(1)), endsAt, "/search?country=VN&city=hcmc",
                List.of(new EventSuggestions.Provider("p-1", "Example Hotel", "HOTEL", null,
                        new EventSuggestions.Money(8500, "USD"), 4.6)));
    }

    @Test
    void refusesAConnectionWithoutAValidCustomerToken() throws Exception {
        UUID customer = UUID.randomUUID();
        String session = UUID.randomUUID().toString();
        String expired = token(customer, "CUSTOMER", session, Instant.now().minusSeconds(5));
        String admin = token(customer, "ADMIN", session, Instant.now().plusSeconds(900));

        assertThatThrownBy(() -> connect(new Client(), null)).isInstanceOf(Exception.class);
        assertThatThrownBy(() -> connect(new Client(), expired)).isInstanceOf(Exception.class);
        assertThatThrownBy(() -> connect(new Client(), admin)).isInstanceOf(Exception.class);
    }

    @Test
    void closesTheConnectionAfterLogout() throws Exception {
        String session = UUID.randomUUID().toString();
        Client client = subscribed(UUID.randomUUID(), session);

        redis.opsForValue().set("revoked:sid:" + session, "1");

        assertThat(client.closed.await(5, TimeUnit.SECONDS)).isTrue();
    }

    private Client subscribed(UUID customer, String session) throws Exception {
        Client client = new Client();
        connect(client, token(customer, "CUSTOMER", session, Instant.now().plusSeconds(900)))
                .subscribe(UPDATES, client);
        Instant deadline = Instant.now().plusSeconds(5);
        while (users.findSubscriptions(s -> s.getSession().getUser().getName().equals(customer.toString())).isEmpty()) {
            assertThat(Instant.now()).as("subscribed in time").isBefore(deadline);
            Thread.sleep(50);
        }
        Thread.sleep(200); // the broker registers the subscription on another thread
        return client;
    }

    private StompSession connect(Client client, String token) throws Exception {
        WebSocketStompClient stomp = new WebSocketStompClient(new StandardWebSocketClient());
        stomp.setMessageConverter(new MappingJackson2MessageConverter());
        StompHeaders headers = new StompHeaders();
        if (token != null) {
            headers.add("Authorization", "Bearer " + token);
        }
        return stomp.connectAsync("ws://localhost:" + port + "/ws", new WebSocketHttpHeaders(), headers, client)
                .get(5, TimeUnit.SECONDS);
    }

    private static String token(UUID customer, String role, String session, Instant expiresAt) throws Exception {
        EncryptedJWT jwt = new EncryptedJWT(new JWEHeader(JWEAlgorithm.DIR, EncryptionMethod.A256GCM),
                new JWTClaimsSet.Builder().subject(customer.toString()).claim("role", role).claim("sid", session)
                        .expirationTime(Date.from(expiresAt)).build());
        jwt.encrypt(new DirectEncrypter(new SecretKeySpec(Base64.getDecoder().decode(KEY), "AES")));
        return jwt.serialize();
    }

    private static final class Client extends StompSessionHandlerAdapter {

        private final BlockingQueue<JsonNode> messages = new LinkedBlockingQueue<>();
        private final CountDownLatch closed = new CountDownLatch(1);

        @Override
        public Type getPayloadType(StompHeaders headers) {
            return JsonNode.class;
        }

        @Override
        public void handleFrame(StompHeaders headers, Object payload) {
            if (payload instanceof JsonNode message) {
                messages.add(message);
            }
        }

        @Override
        public void handleTransportError(StompSession session, Throwable error) {
            closed.countDown();
        }
    }
}
