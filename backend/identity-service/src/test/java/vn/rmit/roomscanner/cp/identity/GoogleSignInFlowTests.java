package vn.rmit.roomscanner.cp.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import com.nimbusds.jose.crypto.DirectDecrypter;
import com.nimbusds.jwt.EncryptedJWT;
import com.nimbusds.jwt.JWTClaimsSet;

import vn.rmit.roomscanner.cp.identity.domain.GoogleIdentity;
import vn.rmit.roomscanner.cp.identity.service.GoogleIdentityVerifier;

@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false"})
@AutoConfigureMockMvc
class GoogleSignInFlowTests extends LoginTestSupport {
    private static final String REDIRECT = "http://localhost:5173/auth/google/callback";

    @MockitoBean
    private GoogleIdentityVerifier google;

    @Autowired
    private JdbcTemplate directory;

    //AC1: a new Google identity is asked for the missing fields, then gets a persistent account on its shard
    @Test
    void newGoogleIdentityCompletesItsProfileAndGetsAnAccountOnTheShardOfItsCountry() throws Exception {
        GoogleIdentity identity = googleSignsIn();

        MvcResult first = exchange()
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.status").value("REGISTRATION_REQUIRED"))
                .andExpect(jsonPath("$.data.email").value(identity.email()))
                .andExpect(jsonPath("$.data.requiredFields", contains("phone", "countryOfResidence", "birthday")))
                .andReturn();

        MvcResult registered = register(field(first, "$.data.registrationToken"), usPhone(), "US")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.customer.email").value(identity.email()))
                .andExpect(jsonPath("$.data.customer.role").value("CUSTOMER"))
                .andExpect(jsonPath("$.data.refreshToken").value(startsWith("2."))) // United States = shard 2
                .andReturn();

        // Persistent: the next Google sign-in finds the same account and signs in directly.
        exchange()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.customer.customerId")
                        .value(field(registered, "$.data.customer.customerId")))
                .andExpect(jsonPath("$.data.refreshToken").value(startsWith("2.")));
    }

    @Test
    void rejectsRetiredResidenceDuringGoogleRegistration() throws Exception {
        googleSignsIn();
        MvcResult first = exchange().andExpect(status().isAccepted()).andReturn();
        register(field(first, "$.data.registrationToken"), usPhone(), "TH")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.fieldErrors[0].field").value("countryOfResidence"));
    }

    //AC2: an SSO account has no local password, so password login fails like any wrong password
    @Test
    void googleAccountCannotUsePasswordLogin() throws Exception {
        String phone = vietnamesePhone();
        GoogleIdentity identity = registeredWithGoogle(phone, "VN");

        login(identity.email(), PASSWORD)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("INVALID_CREDENTIALS"));
        login(phone, PASSWORD)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("INVALID_CREDENTIALS"));
    }

    //AC3: the decrypted access JWE has the Google identity, the user ID and the role, also after a refresh
    @Test
    void accessTokenCarriesTheGoogleIdentityUserIdAndRole() throws Exception {
        GoogleIdentity identity = googleSignsIn();
        MvcResult first = exchange().andExpect(status().isAccepted()).andReturn();
        MvcResult signedIn = register(field(first, "$.data.registrationToken"), vietnamesePhone(), "VN")
                .andExpect(status().isCreated()).andReturn();
        String userId = field(signedIn, "$.data.customer.customerId");

        assertGoogleClaims(decrypt(field(signedIn, "$.data.accessToken")), userId, identity.subject());

        MvcResult refreshed = refresh(field(signedIn, "$.data.refreshToken")).andExpect(status().isOk()).andReturn();
        assertGoogleClaims(decrypt(field(refreshed, "$.data.accessToken")), userId, identity.subject());
    }

    @Test
    void localAccountTokenHasNoGoogleClaims() throws Exception {
        Account account = activated("VN");
        JWTClaimsSet claims = decrypt(field(login(account.email(), PASSWORD).andReturn(), "$.data.accessToken"));

        assertThat(claims.getClaim("idp")).isNull();
        assertThat(claims.getClaim("google_sub")).isNull();
    }

    //Contract HTTP-04: a Google email that belongs to a local account is a conflict, never a merge
    @Test
    void googleEmailOfALocalAccountGets409() throws Exception {
        Account local = activated("VN");
        when(google.exchange(anyString(), anyString()))
                .thenReturn(new GoogleIdentity("g-" + UUID.randomUUID(), local.email(), "Local User"));

        exchange()
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("EMAIL_ALREADY_IN_USE"));
    }

    @Test
    void forgedRegistrationTokenGets401() throws Exception {
        register("not-a-registration-token", vietnamesePhone(), "VN")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("GOOGLE_REGISTRATION_EXPIRED"));
    }

    @Test
    void phoneOfAnotherAccountGets409() throws Exception {
        Account local = activated("VN");
        googleSignsIn();
        MvcResult first = exchange().andExpect(status().isAccepted()).andReturn();

        register(field(first, "$.data.registrationToken"), local.phone(), "VN")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("PHONE_ALREADY_IN_USE"));
    }

    @Test
    void staleGoogleReservationWithoutAccountIsReleasedAndRegistrationStartsAgain() throws Exception {
        GoogleIdentity identity = googleSignsIn();
        seedGoogleRoute(identity, "now() - interval '1 hour'");

        exchange()
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.status").value("REGISTRATION_REQUIRED"));
        assertThat(googleRoutes(identity)).isZero();
    }

    @Test
    void freshGoogleReservationStaysUnavailableWhileItsWriterMayStillCommit() throws Exception {
        GoogleIdentity identity = googleSignsIn();
        seedGoogleRoute(identity, "now()");

        exchange()
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value("TEMPORARILY_UNAVAILABLE"));
        assertThat(googleRoutes(identity)).isOne();
    }

    @Test
    void committedGoogleAccountBehindAPendingRouteRecoversTo200() throws Exception {
        GoogleIdentity identity = registeredWithGoogle(vietnamesePhone(), "VN");
        // The shard commit succeeded but marking the route ACTIVE did not.
        directory.update("UPDATE account_directory SET routing_state = 'PENDING' WHERE sso_subject = ?",
                identity.subject());

        exchange()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.customer.email").value(identity.email()));
        assertThat(directory.queryForObject("SELECT routing_state FROM account_directory WHERE sso_subject = ?",
                String.class, identity.subject())).isEqualTo("ACTIVE");
    }

    private void seedGoogleRoute(GoogleIdentity identity, String createdAt) {
        directory.update("""
                INSERT INTO account_directory (user_id, email_normalized, phone_e164, shard_id,
                                               sso_provider, sso_subject, routing_state, created_at)
                VALUES (?, ?, ?, 1, 'GOOGLE', ?, 'PENDING', %s)
                """.formatted(createdAt), UUID.randomUUID(), identity.email(), vietnamesePhone(), identity.subject());
    }

    private int googleRoutes(GoogleIdentity identity) {
        return directory.queryForObject("SELECT count(*) FROM account_directory WHERE sso_subject = ?",
                Integer.class, identity.subject());
    }

    private GoogleIdentity googleSignsIn() {
        String id = UUID.randomUUID().toString().substring(0, 8);
        GoogleIdentity identity = new GoogleIdentity("g-" + id, "google_" + id + "@gmail.com", "Google " + id);
        when(google.exchange(anyString(), anyString())).thenReturn(identity);
        return identity;
    }

    private GoogleIdentity registeredWithGoogle(String phone, String country) throws Exception {
        GoogleIdentity identity = googleSignsIn();
        MvcResult first = exchange().andExpect(status().isAccepted()).andReturn();
        register(field(first, "$.data.registrationToken"), phone, country).andExpect(status().isCreated());
        return identity;
    }

    private ResultActions exchange() throws Exception {
        return mvc.perform(post("/api/v1/auth/google/exchange").contentType(MediaType.APPLICATION_JSON)
                .content("{\"authorizationCode\": \"code-from-google\", \"redirectUri\": \"" + REDIRECT + "\"}"));
    }

    private ResultActions register(String registrationToken, String phone, String country) throws Exception {
        return mvc.perform(post("/api/v1/auth/google/register").contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"registrationToken": "%s", "phone": "%s", "countryOfResidence": "%s",
                         "birthday": "2000-06-15"}
                        """.formatted(registrationToken, phone, country)));
    }

    // The tests run with a key of 32 zero bytes (IdentityTestDatabases), the same key Identity encrypts with.
    private static JWTClaimsSet decrypt(String accessToken) throws Exception {
        EncryptedJWT jwt = EncryptedJWT.parse(accessToken);
        jwt.decrypt(new DirectDecrypter(new SecretKeySpec(new byte[32], "AES")));
        return jwt.getJWTClaimsSet();
    }

    private static void assertGoogleClaims(JWTClaimsSet claims, String userId, String googleSubject)
            throws Exception {
        assertThat(claims.getSubject()).isEqualTo(userId);
        assertThat(claims.getStringClaim("role")).isEqualTo("CUSTOMER");
        assertThat(claims.getStringClaim("idp")).isEqualTo("GOOGLE");
        assertThat(claims.getStringClaim("google_sub")).isEqualTo(googleSubject);
    }

    private static String vietnamesePhone() {
        return "+849" + ThreadLocalRandom.current().nextInt(10_000_000, 99_999_999);
    }

    private static String usPhone() {
        return "+120" + ThreadLocalRandom.current().nextInt(10_000_000, 99_999_999);
    }
}
