package vn.rmit.roomscanner.cp.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

import vn.rmit.roomscanner.cp.identity.mail.ActivationMailer;
import vn.rmit.roomscanner.cp.identity.repository.RoutingCacheRepository;

import java.net.URI;
import java.util.Map;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * M2-13 acceptance criteria end to end: HTTP-01 and HTTP-02 against the real directory, both shards and
 * Routing Redis. Only the email provider is replaced.
 */
@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false"})
@AutoConfigureMockMvc
class RegistrationFlowTests extends IdentityTestDatabases {

    static final GenericContainer<?> ROUTING_REDIS = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
            .withExposedPorts(6379);

    static {
        ROUTING_REDIS.start();
    }

    @DynamicPropertySource
    static void routingRedisAndKeys(DynamicPropertyRegistry registry) {
        registry.add("ROUTING_REDIS_HOST", ROUTING_REDIS::getHost);
        registry.add("ROUTING_REDIS_PORT", () -> ROUTING_REDIS.getMappedPort(6379));
        registry.add("PASSPORT_KEY_V1", () -> "00".repeat(32));
        registry.add("PASSPORT_ENABLED", () -> "true");
    }

    private final JdbcTemplate shardVn = shardJdbc(SHARD_VN, "identity_shard_vn");
    private final JdbcTemplate shardTh = shardJdbc(SHARD_TH, "identity_shard_th");

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate directory;

    @Autowired
    private StringRedisTemplate redis;

    @MockitoBean
    private ActivationMailer mailer;

    @BeforeEach
    void mailerAcceptsEveryEmail() {
        when(mailer.sendActivation(anyString(), anyString(), any())).thenReturn(true);
    }

    @Test
    void createsAPendingVietnameseAccountOnShardOneOnly() throws Exception {
        String email = uniqueEmail();
        register(body(email, uniquePhone(), "VN", "Passw0rd!", "\"B1234567\""))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.email").value(email))
                .andExpect(jsonPath("$.data.accountStatus").value("PENDING_ACTIVATION"))
                .andExpect(jsonPath("$.data.activationEmailSent").value(true))
                .andExpect(jsonPath("$.data.password").doesNotExist())
                .andExpect(jsonPath("$.data.passportNumber").doesNotExist());

        assertThat(directory.queryForObject(
                "SELECT shard_id || ':' || routing_state FROM account_directory WHERE email_normalized = ?",
                String.class, email)).isEqualTo("1:ACTIVE");
        assertThat(countAccounts(shardVn, email)).isEqualTo(1);
        assertThat(countAccounts(shardTh, email)).isZero();

        var row = shardVn.queryForMap(
                "SELECT status, password_hash, passport_ciphertext FROM user_account WHERE email = ?", email);
        assertThat(row.get("status")).isEqualTo("PENDING_ACTIVATION");
        assertThat((String) row.get("password_hash")).startsWith("$2").doesNotContain("Passw0rd!");
        assertThat(new String((byte[]) row.get("passport_ciphertext"), StandardCharsets.ISO_8859_1))
                .doesNotContain("B1234567");

        assertThat(redis.opsForValue().get(RoutingCacheRepository.emailKey(email))).isEqualTo("1");
        verify(mailer).sendActivation(eq(email), anyString(), any());
    }

    @Test
    void offersOnlyUnitedStatesAndVietnamAndRejectsNewThaiAccounts() throws Exception {
        mvc.perform(get("/api/v1/auth/countries"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].code").value("US"))
                .andExpect(jsonPath("$.data[0].name").value("United States"))
                .andExpect(jsonPath("$.data[0].dialingCode").value("+1"))
                .andExpect(jsonPath("$.data[1].code").value("VN"));
        register(body(uniqueEmail(), uniquePhone(), "TH", "Passw0rd!", "null"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.fieldErrors[0].field").value("countryOfResidence"));
    }

    @Test
    void placesAUsAccountOnShardTwo() throws Exception {
        String email = uniqueEmail();
        register(body(email, uniquePhone(), "US", "Passw0rd!", "null")).andExpect(status().isCreated());

        assertThat(countAccounts(shardTh, email)).isEqualTo(1);
        assertThat(countAccounts(shardVn, email)).isZero();
    }

    @Test
    void rejectsTheSameEmailInAnotherCase() throws Exception {
        String email = uniqueEmail();
        register(body(email, uniquePhone(), "VN", "Passw0rd!", "null")).andExpect(status().isCreated());

        register(body(email.toUpperCase(), uniquePhone(), "US", "Passw0rd!", "null"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("EMAIL_ALREADY_IN_USE"))
                .andExpect(jsonPath("$.error.fieldErrors[0].field").value("email"));

        assertThat(countAccounts(shardTh, email)).isZero();
    }

    @Test
    void rejectsAPhoneThatIsAlreadyRegistered() throws Exception {
        String phone = uniquePhone();
        register(body(uniqueEmail(), phone, "VN", "Passw0rd!", "null")).andExpect(status().isCreated());

        register(body(uniqueEmail(), phone, "VN", "Passw0rd!", "null"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("PHONE_ALREADY_IN_USE"));
    }

    @Test
    void directRequestWithAWeakPasswordIsRejectedAndCreatesNothing() throws Exception {
        String email = uniqueEmail();
        register(body(email, uniquePhone(), "VN", "abcdefgh", "null"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.error.fieldErrors[0].field").value("password"));

        assertThat(directory.queryForObject(
                "SELECT count(*) FROM account_directory WHERE email_normalized = ?", Integer.class, email)).isZero();
    }

    @Test
    void rejectsAFieldThatIsNotPermitted() throws Exception {
        String json = body(uniqueEmail(), uniquePhone(), "VN", "Passw0rd!", "null")
                .replace("}", ", \"displayName\": \"Minh\"}");
        register(json)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.fieldErrors[0].field").value("displayName"));
    }

    @Test
    void rejectsACountryThatIsNotInTheList() throws Exception {
        register(body(uniqueEmail(), uniquePhone(), "ZZ", "Passw0rd!", "null"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.fieldErrors[0].field").value("countryOfResidence"));
    }

    @Test
    void activatesOnceWithTheEmailedLink() throws Exception {
        String email = uniqueEmail();
        register(body(email, uniquePhone(), "VN", "Passw0rd!", "null")).andExpect(status().isCreated());
        String token = emailedToken(email);

        activate(token)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accountStatus").value("ACTIVE"))
                .andExpect(jsonPath("$.data.activatedAt").isNotEmpty());
        assertThat(shardVn.queryForObject("SELECT status FROM user_account WHERE email = ?", String.class, email))
                .isEqualTo("ACTIVE");

        activate(token)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("ACTIVATION_TOKEN_ALREADY_USED"));
    }

    //The email link must match what the SPA's /activate page reads
    @Test
    void emailedLinkOpensTheActivationPageWithTheTokenParameter() throws Exception {
        String email = uniqueEmail();
        register(body(email, uniquePhone(), "VN", "Passw0rd!", "null")).andExpect(status().isCreated());

        ArgumentCaptor<String> link = ArgumentCaptor.forClass(String.class);
        verify(mailer).sendActivation(eq(email), link.capture(), any());
        URI uri = URI.create(link.getValue());
        Map<String, String> query = UriComponentsBuilder.fromUri(uri).build().getQueryParams().toSingleValueMap();

        assertThat(uri.getPath()).isEqualTo("/activate");
        assertThat(query).containsOnlyKeys("token");

        activate(query.get("token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accountStatus").value("ACTIVE"));
    }

    @Test
    void refusesAnExpiredLinkAndKeepsTheAccountPending() throws Exception {
        String email = uniqueEmail();
        register(body(email, uniquePhone(), "VN", "Passw0rd!", "null")).andExpect(status().isCreated());
        String token = emailedToken(email);
        shardVn.update("""
                UPDATE account_token SET expires_at = now() - interval '1 minute'
                WHERE user_id = (SELECT user_id FROM user_account WHERE email = ?)
                """, email);

        activate(token)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("ACTIVATION_TOKEN_EXPIRED"));
        assertThat(shardVn.queryForObject("SELECT status FROM user_account WHERE email = ?", String.class, email))
                .isEqualTo("PENDING_ACTIVATION");
    }

    @Test
    void refusesATamperedLink() throws Exception {
        String email = uniqueEmail();
        register(body(email, uniquePhone(), "VN", "Passw0rd!", "null")).andExpect(status().isCreated());
        String token = emailedToken(email);

        activate(token.substring(0, token.length() - 2) + "xx")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("ACTIVATION_TOKEN_INVALID"));
    }

    @Test
    void passwordOverBcryptsByteLimitIsAFieldErrorNotAServerError() throws Exception {
        String email = uniqueEmail();
        String password = "Aa1!" + "é".repeat(35);   // 39 characters, 74 UTF-8 bytes

        register(body(email, uniquePhone(), "VN", password, "null"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.error.fieldErrors[0].field").value("password"));

        assertThat(directory.queryForObject(
                "SELECT count(*) FROM account_directory WHERE email_normalized = ?", Integer.class, email)).isZero();
    }

    private ResultActions register(String json) throws Exception {
        return mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private ResultActions activate(String token) throws Exception {
        return mvc.perform(post("/api/v1/auth/activate").contentType(MediaType.APPLICATION_JSON)
                .content("{\"activationToken\": \"" + token + "\"}"));
    }

    /** The token from the link handed to the mailer for this address. */
    private String emailedToken(String email) {
        ArgumentCaptor<String> link = ArgumentCaptor.forClass(String.class);
        verify(mailer).sendActivation(eq(email), link.capture(), any());
        return link.getValue().substring(link.getValue().indexOf("token=") + "token=".length());
    }

    private static int countAccounts(JdbcTemplate shard, String email) {
        return shard.queryForObject("SELECT count(*) FROM user_account WHERE lower(email) = lower(?)",
                Integer.class, email);
    }

    private static String body(String email, String phone, String country, String password, String passportJson) {
        return """
                {"email": "%s", "phone": "%s", "countryOfResidence": "%s", "birthday": "2000-06-15",
                 "password": "%s", "passportNumber": %s}
                """.formatted(email, phone, country, password, passportJson);
    }

    private static String uniqueEmail() {
        return "user_" + UUID.randomUUID().toString().substring(0, 8) + "@example.com";
    }

    private static String uniquePhone() {
        return "+849" + ThreadLocalRandom.current().nextInt(10_000_000, 99_999_999);
    }
}
