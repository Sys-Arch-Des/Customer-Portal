package vn.rmit.roomscanner.cp.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import vn.rmit.roomscanner.cp.identity.mail.ActivationMailer;

@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false"})
@AutoConfigureMockMvc
class ResendActivationTests extends IdentityTestDatabases {
    @DynamicPropertySource
    static void routingRedis(DynamicPropertyRegistry registry) {
        registry.add("ROUTING_REDIS_HOST", RegistrationFlowTests.ROUTING_REDIS::getHost);
        registry.add("ROUTING_REDIS_PORT", () -> RegistrationFlowTests.ROUTING_REDIS.getMappedPort(6379));
    }

    private final JdbcTemplate shardVn = shardJdbc(SHARD_VN, "identity_shard_vn");

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private ActivationMailer mailer;

    @BeforeEach
    void mailerAcceptsEveryEmail() {
        when(mailer.sendActivation(anyString(), anyString(), any())).thenReturn(true);
    }

    @Test
    void concurrentResendsSendOnlyOneNewLink() throws Exception {
        String email = registerAndAgeTheFirstLink();

        int requests = 5;
        ExecutorService pool = Executors.newFixedThreadPool(requests);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < requests; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    return resend(email).andReturn().getResponse().getStatus();
                }));
            }
            start.countDown();
            for (Future<Integer> result : results) {
                assertThat(result.get(30, TimeUnit.SECONDS)).isEqualTo(202);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(emailedTokens(email)).hasSize(2);   // the registration link plus exactly one resend
    }

    @Test
    void theOriginalLinkStillWorksWhenTheReplacementEmailFails() throws Exception {
        String email = registerAndAgeTheFirstLink();
        when(mailer.sendActivation(eq(email), anyString(), any())).thenReturn(false);

        resend(email).andExpect(status().isAccepted());

        List<String> tokens = emailedTokens(email);
        assertThat(tokens).hasSize(2);
        activate(tokens.get(1))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("ACTIVATION_TOKEN_INVALID"));
        activate(tokens.get(0))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accountStatus").value("ACTIVE"));
    }

    @Test
    void aFailedReplacementDoesNotStartTheCooldown() throws Exception {
        String email = registerAndAgeTheFirstLink();
        when(mailer.sendActivation(eq(email), anyString(), any())).thenReturn(false, true);

        resend(email).andExpect(status().isAccepted());
        resend(email).andExpect(status().isAccepted());

        List<String> tokens = emailedTokens(email);
        assertThat(tokens).hasSize(3);
        activate(tokens.get(0)).andExpect(status().isBadRequest());
        activate(tokens.get(2))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accountStatus").value("ACTIVE"));
    }

    //Registers a VN account, then moves its first link two minutes back so the cooldown has passed
    private String registerAndAgeTheFirstLink() throws Exception {
        String email = "user_" + UUID.randomUUID().toString().substring(0, 8) + "@example.com";
        String phone = "+849" + ThreadLocalRandom.current().nextInt(10_000_000, 99_999_999);
        String json = """
                {"email": "%s", "phone": "%s", "countryOfResidence": "VN", "birthday": "2000-06-15",
                 "password": "Passw0rd!", "passportNumber": null}
                """.formatted(email, phone);
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isCreated());
        shardVn.update("""
                UPDATE account_token SET created_at = created_at - interval '2 minutes'
                WHERE user_id = (SELECT user_id FROM user_account WHERE email = ?)
                """, email);
        return email;
    }

    private ResultActions activate(String token) throws Exception {
        return mvc.perform(post("/api/v1/auth/activate").contentType(MediaType.APPLICATION_JSON)
                .content("{\"activationToken\": \"" + token + "\"}"));
    }

    private ResultActions resend(String email) throws Exception {
        return mvc.perform(post("/api/v1/auth/resend-activation").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\": \"" + email + "\"}"));
    }

    //Every token mailed to this address, oldest first
    private List<String> emailedTokens(String email) {
        ArgumentCaptor<String> link = ArgumentCaptor.forClass(String.class);
        verify(mailer, atLeastOnce()).sendActivation(eq(email), link.capture(), any());
        return link.getAllValues().stream()
                .map(value -> value.substring(value.indexOf("token=") + "token=".length()))
                .toList();
    }
}
