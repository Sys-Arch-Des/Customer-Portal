package vn.rmit.roomscanner.cp.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import vn.rmit.roomscanner.cp.identity.mail.ActivationMailer;
import vn.rmit.roomscanner.cp.identity.repository.AccountDirectoryRepository;

@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false",
        "cp.identity.activation-resend-interval=0s"})
@AutoConfigureMockMvc
class ActivationRecoveryTests extends IdentityTestDatabases {
    @DynamicPropertySource
    static void routingRedis(DynamicPropertyRegistry registry) {
        registry.add("ROUTING_REDIS_HOST", RegistrationFlowTests.ROUTING_REDIS::getHost);
        registry.add("ROUTING_REDIS_PORT", () -> RegistrationFlowTests.ROUTING_REDIS.getMappedPort(6379));
    }

    private final JdbcTemplate shardVn = shardJdbc(SHARD_VN, "identity_shard_vn");

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate directory;

    @MockitoBean
    private ActivationMailer mailer;

    @MockitoSpyBean
    private AccountDirectoryRepository directoryRoutes;

    @BeforeEach
    void mailerAcceptsEveryEmail() {
        when(mailer.sendActivation(anyString(), anyString(), any())).thenReturn(true);
    }

    @Test
    void finishesRegistrationWhenTheDirectoryFailsAfterTheShardCommits() throws Exception {
        String email = uniqueEmail();
        doThrow(new DataAccessResourceFailureException("directory down")).when(directoryRoutes).markActive(any());

        register(email, uniquePhone())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.activationEmailSent").value(true));
        assertThat(routeState(email)).isEqualTo("PENDING");

        doCallRealMethod().when(directoryRoutes).markActive(any());
        activate(emailedTokens(email).get(0))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accountStatus").value("ACTIVE"));
        assertThat(routeState(email)).isEqualTo("ACTIVE");
    }

    @Test
    void resendFinishesAPendingRouteAndSendsANewLink() throws Exception {
        String email = uniqueEmail();
        doThrow(new DataAccessResourceFailureException("directory down")).when(directoryRoutes).markActive(any());
        register(email, uniquePhone()).andExpect(status().isCreated());
        doCallRealMethod().when(directoryRoutes).markActive(any());

        resend(email).andExpect(status().isAccepted());

        assertThat(routeState(email)).isEqualTo("ACTIVE");
        activate(emailedTokens(email).get(1)).andExpect(status().isOk());
    }

    @Test
    void resendsAFreshLinkWhenTheFirstEmailFailed() throws Exception {
        String email = uniqueEmail();
        when(mailer.sendActivation(eq(email), anyString(), any())).thenReturn(false, true);

        register(email, uniquePhone())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.activationEmailSent").value(false));
        resend(email).andExpect(status().isAccepted());

        List<String> tokens = emailedTokens(email);
        assertThat(tokens).hasSize(2);
        activate(tokens.get(0))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("ACTIVATION_TOKEN_INVALID"));
        activate(tokens.get(1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accountStatus").value("ACTIVE"));
    }

    @Test
    void resendsAFreshLinkAfterTheOldOneExpired() throws Exception {
        String email = uniqueEmail();
        register(email, uniquePhone()).andExpect(status().isCreated());
        shardVn.update("""
                UPDATE account_token SET expires_at = now() - interval '1 minute'
                WHERE user_id = (SELECT user_id FROM user_account WHERE email = ?)
                """, email);
        activate(emailedTokens(email).get(0)).andExpect(status().isBadRequest());

        resend(email).andExpect(status().isAccepted());

        activate(emailedTokens(email).get(1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accountStatus").value("ACTIVE"));
    }

    @Test
    void resendAnswersTheSameForAnUnknownOrActiveEmailAndSendsNothing() throws Exception {
        String unknown = uniqueEmail();
        resend(unknown)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.message").isNotEmpty());
        verify(mailer, never()).sendActivation(eq(unknown), anyString(), any());

        String active = uniqueEmail();
        register(active, uniquePhone()).andExpect(status().isCreated());
        activate(emailedTokens(active).get(0)).andExpect(status().isOk());
        resend(active).andExpect(status().isAccepted());
        assertThat(emailedTokens(active)).hasSize(1);
    }

    @Test
    void releasesAnAbandonedReservationSoTheEmailCanRegisterAgain() throws Exception {
        String email = uniqueEmail();
        directory.update("""
                INSERT INTO account_directory (user_id, email_normalized, phone_e164, shard_id, routing_state, created_at)
                VALUES (?, ?, ?, 1, 'PENDING', now() - interval '1 hour')
                """, UUID.randomUUID(), email, uniquePhone());

        register(email, uniquePhone()).andExpect(status().isCreated());

        assertThat(routeState(email)).isEqualTo("ACTIVE");
    }

    @Test
    void doesNotActivateOrUseTheTokenWhenTheAccountIsNoLongerPending() throws Exception {
        String email = uniqueEmail();
        register(email, uniquePhone()).andExpect(status().isCreated());
        shardVn.update("UPDATE user_account SET status = 'DISABLED' WHERE email = ?", email);

        activate(emailedTokens(email).get(0))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("ACCOUNT_NOT_PENDING_ACTIVATION"));

        assertThat(shardVn.queryForObject("SELECT status FROM user_account WHERE email = ?",
                String.class, email)).isEqualTo("DISABLED");
        assertThat(shardVn.queryForObject("""
                SELECT count(*) FROM account_token t JOIN user_account a USING (user_id)
                WHERE a.email = ? AND t.used_at IS NOT NULL
                """, Integer.class, email)).isZero();
    }

        @Test
    void withTheDefaultConfigurationAPassportIsRejectedBeforeAnythingIsWritten() throws Exception {
        String email = uniqueEmail();
        String json = """
                {"email": "%s", "phone": "%s", "countryOfResidence": "VN", "birthday": "2000-06-15",
                 "password": "Passw0rd!", "passportNumber": "B1234567"}
                """.formatted(email, uniquePhone());

        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("PASSPORT_NOT_ACCEPTED"))
                .andExpect(jsonPath("$.error.fieldErrors[0].field").value("passportNumber"));

        assertThat(directory.queryForObject("SELECT count(*) FROM account_directory WHERE email_normalized = ?",
                Integer.class, email)).isZero();
    }

    private ResultActions register(String email, String phone) throws Exception {
        String json = """
                {"email": "%s", "phone": "%s", "countryOfResidence": "VN", "birthday": "2000-06-15",
                 "password": "Passw0rd!", "passportNumber": null}
                """.formatted(email, phone);
        return mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private ResultActions activate(String token) throws Exception {
        return mvc.perform(post("/api/v1/auth/activate").contentType(MediaType.APPLICATION_JSON)
                .content("{\"activationToken\": \"" + token + "\"}"));
    }

    private ResultActions resend(String email) throws Exception {
        return mvc.perform(post("/api/v1/auth/resend-activation").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\": \"" + email + "\"}"));
    }

    /** Every token mailed to this address, oldest first. */
    private List<String> emailedTokens(String email) {
        ArgumentCaptor<String> link = ArgumentCaptor.forClass(String.class);
        verify(mailer, atLeastOnce()).sendActivation(eq(email), link.capture(), any());
        return link.getAllValues().stream()
                .map(value -> value.substring(value.indexOf("token=") + "token=".length()))
                .toList();
    }

    private String routeState(String email) {
        return directory.queryForObject("SELECT routing_state FROM account_directory WHERE email_normalized = ?",
                String.class, email);
    }

    private static String uniqueEmail() {
        return "user_" + UUID.randomUUID().toString().substring(0, 8) + "@example.com";
    }

    private static String uniquePhone() {
        return "+849" + ThreadLocalRandom.current().nextInt(10_000_000, 99_999_999);
    }
}
