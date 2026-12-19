package vn.rmit.roomscanner.cp.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;

import com.fasterxml.jackson.databind.JsonNode;

@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false",
        "cp.identity.mail.provider=smtp"})
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class MailpitDeliveryTests extends IdentityTestDatabases {
    static final GenericContainer<?> MAILPIT = new GenericContainer<>("axllent/mailpit:v1.29")
            .withExposedPorts(1025, 8025);

    static {
        MAILPIT.start();
    }

    private static final Pattern TOKEN = Pattern.compile("token=([A-Za-z0-9._-]+)");

    @DynamicPropertySource
    static void routingRedisAndMail(DynamicPropertyRegistry registry) {
        registry.add("ROUTING_REDIS_HOST", RegistrationFlowTests.ROUTING_REDIS::getHost);
        registry.add("ROUTING_REDIS_PORT", () -> RegistrationFlowTests.ROUTING_REDIS.getMappedPort(6379));
        registry.add("SMTP_HOST", MAILPIT::getHost);
        registry.add("SMTP_PORT", () -> MAILPIT.getMappedPort(1025));
    }

    private final JdbcTemplate shardVn = shardJdbc(SHARD_VN, "identity_shard_vn");
    private final RestClient mailpit =
            RestClient.create("http://" + MAILPIT.getHost() + ":" + MAILPIT.getMappedPort(8025));

    @Autowired
    private MockMvc mvc;

    @Test
    void theReplacementLinkFromTheLocalMailSinkActivatesExactlyOnce(CapturedOutput output) throws Exception {
        String email = "user_" + UUID.randomUUID().toString().substring(0, 8) + "@example.com";
        String phone = "+849" + ThreadLocalRandom.current().nextInt(10_000_000, 99_999_999);
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON).content("""
                        {"email": "%s", "phone": "%s", "countryOfResidence": "VN", "birthday": "2000-06-15",
                         "password": "Passw0rd!", "passportNumber": null}
                        """.formatted(email, phone)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.activationEmailSent").value(true));
        String first = tokensMailedTo(email, 1).get(0);

        // Past the 60 s cooldown, ask for a replacement through the real SMTP mailer.
        shardVn.update("""
                UPDATE account_token SET created_at = created_at - interval '2 minutes'
                WHERE user_id = (SELECT user_id FROM user_account WHERE email = ?)
                """, email);
        mvc.perform(post("/api/v1/auth/resend-activation").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\": \"" + email + "\"}"))
                .andExpect(status().isAccepted());
        String replacement = tokensMailedTo(email, 2).get(1);

        activate(first)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("ACTIVATION_TOKEN_INVALID"));
        activate(replacement)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accountStatus").value("ACTIVE"));
        activate(replacement)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("ACTIVATION_TOKEN_ALREADY_USED"));

        assertThat(output.getAll()).doesNotContain(first).doesNotContain(replacement);
    }

    private ResultActions activate(String token) throws Exception {
        return mvc.perform(post("/api/v1/auth/activate").contentType(MediaType.APPLICATION_JSON)
                .content("{\"activationToken\": \"" + token + "\"}"));
    }

    //Tokens in the emails Mailpit received for this address, oldest first
    private List<String> tokensMailedTo(String email, int expected) throws InterruptedException {
        for (int attempt = 0; attempt < 50; attempt++) {
            JsonNode found = mailpit.get()
                    .uri(uri -> uri.path("/api/v1/search").queryParam("query", "to:" + email).build())
                    .retrieve()
                    .body(JsonNode.class);
            JsonNode messages = found.path("messages");
            if (messages.size() >= expected) {
                List<String> tokens = new ArrayList<>();
                for (JsonNode summary : messages) {
                    JsonNode message = mailpit.get().uri("/api/v1/message/{id}", summary.path("ID").asText())
                            .retrieve()
                            .body(JsonNode.class);
                    Matcher token = TOKEN.matcher(message.path("Text").asText());
                    assertThat(token.find()).isTrue();
                    tokens.add(0, token.group(1));   // the API lists newest first
                }
                return tokens;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Mailpit never received " + expected + " emails for " + email);
    }
}
