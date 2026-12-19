package vn.rmit.roomscanner.cp.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;

import vn.rmit.roomscanner.cp.identity.repository.RoutingCacheRepository;

@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false"})
@AutoConfigureMockMvc
class ProfileEditFlowTests extends LoginTestSupport {
    static final String CLOUD = CLOUDINARY_CLOUD;
    static final String SECRET = CLOUDINARY_SECRET;

    @Autowired
    private StringRedisTemplate routingRedis;

    private final JdbcTemplate shardVn = shardJdbc(SHARD_VN, "identity_shard_vn");
    private final JdbcTemplate shardTh = shardJdbc(SHARD_TH, "identity_shard_th");

    // ---------- same shard (CP-PROFILE-S01, U01) ----------

    @Test
    void editOnTheSameShardIsSavedAndReturnedOnTheNextRead() throws Exception {
        Account account = activated("VN");
        String access = accessToken(account);
        String newPhone = newPhone("VN");

        updateMe(access, body(newPhone, "VN", "1999-03-14"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.phone").value(newPhone))
                .andExpect(jsonPath("$.data.birthday").value("1999-03-14"))
                .andExpect(jsonPath("$.data.email").value(account.email()));

        me(access).andExpect(status().isOk()).andExpect(jsonPath("$.data.phone").value(newPhone));
        assertThat(shardVn.queryForObject("SELECT phone_dial_code || phone_number FROM user_account WHERE email = ?",
                String.class, account.email())).isEqualTo(newPhone);
    }

    @Test
    void phoneLoginFollowsTheNewPhoneAndNotTheOldOne() throws Exception {
        Account account = activated("VN");
        String newPhone = newPhone("VN");
        updateMe(accessToken(account), body(newPhone, "VN", "2000-06-15")).andExpect(status().isOk());

        login(newPhone, PASSWORD).andExpect(status().isOk());
        login(account.phone(), PASSWORD).andExpect(status().isUnauthorized());
    }

    @Test
    void phoneWith13DigitsIsRejected() throws Exception {
        Account account = activated("VN");

        updateMe(accessToken(account), body("+841234567890123", "VN", "2000-06-15"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.error.fieldErrors[0].field").value("phone"));
    }

    @Test
    void emailIsNotAnEditableField() throws Exception {
        Account account = activated("VN");

        updateMe(accessToken(account), """
                {"email": "other@example.com", "phone": "%s", "countryOfResidence": "VN", "birthday": "2000-06-15"}
                """.formatted(account.phone()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
    }

    @Test
    void phoneOwnedByAnotherAccountIsRejectedAndNothingChanges() throws Exception {
        Account other = activated("TH");
        Account account = activated("VN");
        String access = accessToken(account);

        updateMe(access, body(other.phone(), "VN", "2000-06-15"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("PHONE_ALREADY_IN_USE"));
        me(access).andExpect(jsonPath("$.data.phone").value(account.phone()));
    }

    @Test
    void editWithoutATokenIsUnauthorised() throws Exception {
        updateMe(null, body("+84912345678", "VN", "2000-06-15")).andExpect(status().isUnauthorized());
    }

    // ---------- shard move (CP-PROFILE-U02) ----------

    @Test
    void countryChangeMovesTheWholeAccountAndLoginStillFindsIt() throws Exception {
        Account account = activated("VN");
        MvcResult session = login(account.email(), PASSWORD).andExpect(status().isOk()).andReturn();
        String access = field(session, "$.data.accessToken");
        String oldRefresh = field(session, "$.data.refreshToken");
        String newPhone = newPhone("TH");

        updateMe(access, body(newPhone, "TH", "2000-06-15"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.countryOfResidence").value("TH"))
                .andExpect(jsonPath("$.data.phone").value(newPhone));

        assertThat(countAccounts(shardVn, account.email())).isZero();
        assertThat(countAccounts(shardTh, account.email())).isEqualTo(1);
        assertThat(routingRedis.opsForValue().get(RoutingCacheRepository.emailKey(account.email()))).isEqualTo("2");

        me(access).andExpect(status().isOk()).andExpect(jsonPath("$.data.countryOfResidence").value("TH"));
        login(account.email(), PASSWORD).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.refreshToken").value(startsWith("2.")));
        login(newPhone, PASSWORD).andExpect(status().isOk());
        // The session started before the move keeps working
        refresh(oldRefresh).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.refreshToken").value(startsWith("2.")));
    }

    @Test
    void failedMoveLeavesTheAccountOnItsOldShard() throws Exception {
        Account other = activated("TH");
        Account account = activated("VN");
        String access = accessToken(account);

        updateMe(access, body(other.phone(), "TH", "2000-06-15"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("PHONE_ALREADY_IN_USE"));

        assertThat(countAccounts(shardVn, account.email())).isEqualTo(1);
        assertThat(countAccounts(shardTh, account.email())).isZero();
        me(access).andExpect(jsonPath("$.data.countryOfResidence").value("VN"));
        login(account.email(), PASSWORD).andExpect(status().isOk());
        login(account.phone(), PASSWORD).andExpect(status().isOk());
    }

    // ---------- avatar (CP-PROFILE-M01) ----------

    @Test
    void uploadSignatureIsWhatCloudinaryExpects() throws Exception {
        Account account = activated("VN");
        String access = accessToken(account);
        String customerId = field(me(access).andReturn(), "$.data.customerId");

        MvcResult result = mvc.perform(post("/api/v1/customers/me/avatar/upload-signature")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + access))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.uploadUrl").value("https://api.cloudinary.com/v1_1/" + CLOUD + "/image/upload"))
                .andExpect(jsonPath("$.data.publicId").value("roomscanner/avatars/" + customerId))
                .andExpect(jsonPath("$.data.transformation").value("c_fill,h_256,w_256,q_auto"))
                .andReturn();

        Number timestamp = JsonPath.read(result.getResponse().getContentAsString(),
                "$.data.timestamp");
        String expected = sha1("allowed_formats=jpg,png,webp&invalidate=true&overwrite=true&public_id=roomscanner/avatars/"
                + customerId + "&timestamp=" + timestamp.longValue() + "&transformation=c_fill,h_256,w_256,q_auto"
                + SECRET);
        assertThat(field(result, "$.data.signature")).isEqualTo(expected);
    }

    @Test
    void signedUploadResponseIsSavedAsTheAvatar() throws Exception {
        Account account = activated("VN");
        String access = accessToken(account);
        String publicId = "roomscanner/avatars/" + field(me(access).andReturn(), "$.data.customerId");

        saveAvatar(access, publicId, 1700000000L, sha1("public_id=" + publicId + "&version=1700000000" + SECRET))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.avatarUrl").value(
                        "https://res.cloudinary.com/" + CLOUD + "/image/upload/v1700000000/" + publicId + ".jpg"));

        // A second upload replaces the first (CP-PBI-024-AC04)
        saveAvatar(access, publicId, 1700000100L, sha1("public_id=" + publicId + "&version=1700000100" + SECRET))
                .andExpect(status().isOk());
        me(access).andExpect(jsonPath("$.data.avatarUrl").value(
                "https://res.cloudinary.com/" + CLOUD + "/image/upload/v1700000100/" + publicId + ".jpg"));
    }

    @Test
    void forgedSignatureOrAnotherCustomersImageIsRejected() throws Exception {
        Account account = activated("VN");
        String access = accessToken(account);
        String publicId = "roomscanner/avatars/" + field(me(access).andReturn(), "$.data.customerId");
        String otherId = "roomscanner/avatars/00000000-0000-0000-0000-000000000000";

        saveAvatar(access, publicId, 1700000000L, "0".repeat(40))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("AVATAR_INVALID"));
        saveAvatar(access, otherId, 1700000000L, sha1("public_id=" + otherId + "&version=1700000000" + SECRET))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("AVATAR_INVALID"));
        me(access).andExpect(jsonPath("$.data.avatarUrl").value(nullValue()));
    }

    // ---------- helpers ----------

    private String accessToken(Account account) throws Exception {
        return field(login(account.email(), PASSWORD).andExpect(status().isOk()).andReturn(), "$.data.accessToken");
    }

    private ResultActions updateMe(String access, String json) throws Exception {
        var request = patch("/api/v1/customers/me").contentType(MediaType.APPLICATION_JSON).content(json);
        return mvc.perform(access == null ? request : request.header(HttpHeaders.AUTHORIZATION, "Bearer " + access));
    }

    private ResultActions saveAvatar(String access, String publicId, long version, String signature)
            throws Exception {
        return mvc.perform(put("/api/v1/customers/me/avatar")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + access)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"publicId": "%s", "version": %d, "format": "jpg", "signature": "%s"}
                        """.formatted(publicId, version, signature)));
    }

    private static String body(String phone, String country, String birthday) {
        return """
                {"phone": "%s", "countryOfResidence": "%s", "birthday": "%s"}
                """.formatted(phone, country, birthday);
    }

    private static String newPhone(String country) {
        return ("TH".equals(country) ? "+668" : "+849") + ThreadLocalRandom.current().nextInt(10_000_000, 99_999_999);
    }

    private static int countAccounts(JdbcTemplate shard, String email) {
        return shard.queryForObject("SELECT count(*) FROM user_account WHERE lower(email) = ?", Integer.class,
                email.toLowerCase());
    }

    private static String sha1(String value) throws Exception {
        return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-1").digest(value.getBytes(StandardCharsets.UTF_8)));
    }
}
