package vn.rmit.roomscanner.cp.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.concurrent.ThreadLocalRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;


import com.jayway.jsonpath.JsonPath;

import vn.rmit.roomscanner.cp.identity.repository.RoutingCacheRepository;
import vn.rmit.roomscanner.cp.identity.domain.DirectoryRoute;
import vn.rmit.roomscanner.cp.identity.repository.AccountDirectoryRepository;
import vn.rmit.roomscanner.cp.identity.repository.AccountMigrationRepository;
import vn.rmit.roomscanner.cp.identity.repository.AccountShardRegistry;
import vn.rmit.roomscanner.cp.identity.service.MigrationSweep;
import vn.rmit.roomscanner.cp.identity.domain.MigrationState;
import vn.rmit.roomscanner.cp.identity.service.AccountMigrationService;

@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false"})
@AutoConfigureMockMvc
class ProfileEditFlowTests extends LoginTestSupport {
    static final String CLOUD = CLOUDINARY_CLOUD;
    static final String SECRET = CLOUDINARY_SECRET;

    @Autowired
    private StringRedisTemplate routingRedis;

     @Autowired
    private AccountDirectoryRepository directory;

    @Autowired
    private AccountMigrationRepository migrations;

    @Autowired
    private AccountShardRegistry shards;

    @Autowired
    private MigrationSweep sweep;

    @Autowired
    private AccountMigrationService migration;

    @Autowired
    private JdbcClient directoryJdbc;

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
        Account other = activated("US");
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

    // ---------- display name (M2-68) ----------

    @Test
    void displayNameIsEmptyAfterRegistrationThenSavedKeptAndRemoved() throws Exception {
        Account account = activated("VN");
        String access = accessToken(account);
        me(access).andExpect(jsonPath("$.data.displayName").value(nullValue()));

        updateMe(access, bodyWithName(account.phone(), "VN", "  Nguyễn Văn An  "))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.displayName").value("Nguyễn Văn An"));

        // A request without the field keeps the name
        updateMe(access, body(account.phone(), "VN", "2000-06-15"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.displayName").value("Nguyễn Văn An"));

        updateMe(access, bodyWithName(account.phone(), "VN", " ")).andExpect(status().isOk());
        me(access).andExpect(jsonPath("$.data.displayName").value(nullValue()));
    }

    @Test
    void displayNameMovesWithTheAccountToTheOtherShard() throws Exception {
        Account account = activated("VN");
        String access = accessToken(account);
        updateMe(access, bodyWithName(account.phone(), "VN", "An Nguyen")).andExpect(status().isOk());

        updateMe(access, body(account.phone(), "US", "2000-06-15"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.displayName").value("An Nguyen"));
        updateMe(access, bodyWithName(account.phone(), "VN", "Binh Tran"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.displayName").value("Binh Tran"));
        assertThat(shardVn.queryForObject("SELECT display_name FROM user_account WHERE email = ?", String.class,
                account.email())).isEqualTo("Binh Tran");
    }

    @Test
    void displayNameHasAtMost100CharactersAndNoControlCharacters() throws Exception {
        Account account = activated("VN");
        String access = accessToken(account);

        updateMe(access, bodyWithName(account.phone(), "VN", "a".repeat(100))).andExpect(status().isOk());
        for (String name : new String[] {"a".repeat(101), "An\\nNguyen"}) {
            updateMe(access, bodyWithName(account.phone(), "VN", name))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.fieldErrors[0].field").value("displayName"));
        }
    }

    // ---------- shard move (CP-PROFILE-U02) ----------

    @Test
    void overlappingThaiToUsEditsCannotUndoTheWinningPhone() throws Exception {
        Account account = activated("US");
        shardTh.update("UPDATE user_account SET country_of_residence = 'TH' WHERE email = ?", account.email());
        String access = accessToken(account);
        String phone = newPhone("US");
        String patch = body(phone, "US", "2000-06-15");
        try (Connection lock = shardTh.getDataSource().getConnection()) {
            lock.setAutoCommit(false);
            try (PreparedStatement row = lock.prepareStatement("SELECT user_id FROM user_account WHERE email = ? FOR UPDATE")) {
                row.setString(1, account.email());
                assertThat(row.executeQuery().next()).isTrue();
            }
            // Pause the first writer between the directory reservation and the shard write.
            var first = CompletableFuture.supplyAsync(() -> {
                try {
                    return updateMe(access, patch).andReturn().getResponse().getStatus();
                } catch (Exception e) {
                    throw new java.util.concurrent.CompletionException(e);
                }
            });
            org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(5)).until(() ->
                    directoryJdbc.sql("SELECT phone_e164 FROM account_directory WHERE email_normalized = lower(:email)")
                            .param("email", account.email()).query(String.class).single().equals(phone));
            updateMe(access, patch).andExpect(status().isServiceUnavailable());
            lock.rollback();
            assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo(200);
        }
        me(access).andExpect(jsonPath("$.data.phone").value(phone))
                .andExpect(jsonPath("$.data.countryOfResidence").value("US"));
        login(phone, PASSWORD).andExpect(status().isOk());
        login(account.phone(), PASSWORD).andExpect(status().isUnauthorized());
    }

    @Test
    void legacyThaiResidenceIsPreservedUntilExplicitlyChanged() throws Exception {
        Account account = activated("US");
        shardTh.update("UPDATE user_account SET country_of_residence = 'TH' WHERE email = ?", account.email());
        String access = accessToken(account);
        me(access).andExpect(jsonPath("$.data.countryOfResidence").value("TH"));
        updateMe(access, bodyWithName(account.phone(), "TH", "An Nguyen"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.countryOfResidence").value("TH"))
                .andExpect(jsonPath("$.data.displayName").value("An Nguyen"));

        updateMe(access, body(account.phone(), "US", "2000-06-15"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.countryOfResidence").value("US"));
        updateMe(access, body(account.phone(), "TH", "2000-06-15"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.fieldErrors[0].field").value("countryOfResidence"));
        me(access).andExpect(jsonPath("$.data.countryOfResidence").value("US"));
        assertThat(countAccounts(shardTh, account.email())).isEqualTo(1);
        login(account.email(), PASSWORD).andExpect(status().isOk());
    }

    @Test
    void countryChangeMovesTheWholeAccountAndLoginStillFindsIt() throws Exception {
        Account account = activated("VN");
        MvcResult session = login(account.email(), PASSWORD).andExpect(status().isOk()).andReturn();
        String access = field(session, "$.data.accessToken");
        String oldRefresh = field(session, "$.data.refreshToken");
        String newPhone = newPhone("US");

        updateMe(access, body(newPhone, "US", "2000-06-15"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.countryOfResidence").value("US"))
                .andExpect(jsonPath("$.data.phone").value(newPhone));

        assertThat(countAccounts(shardVn, account.email())).isZero();
        assertThat(countAccounts(shardTh, account.email())).isEqualTo(1);
        assertThat(routingRedis.opsForValue().get(RoutingCacheRepository.emailKey(account.email()))).isEqualTo("2");

        me(access).andExpect(status().isOk()).andExpect(jsonPath("$.data.countryOfResidence").value("US"));
        login(account.email(), PASSWORD).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.refreshToken").value(startsWith("2.")));
        login(newPhone, PASSWORD).andExpect(status().isOk());
        // The session started before the move keeps working
        refresh(oldRefresh).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.refreshToken").value(startsWith("2.")));
    }

    @Test
    void failedMoveLeavesTheAccountOnItsOldShard() throws Exception {
        Account other = activated("US");
        Account account = activated("VN");
        String access = accessToken(account);

        updateMe(access, body(other.phone(), "US", "2000-06-15"))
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

    // ---------- interrupted shard move (review P2) and stale email route (review P3) ----------

    @Test
    void moveStoppedAfterBeginMigrationIsUndoneOnTheNextLogin() throws Exception {
        Account account = activated("VN");
        UUID userId = interruptMove(account, newPhone("US"), false, true);

        login(account.email(), PASSWORD).andExpect(status().isOk());
        login(account.phone(), PASSWORD).andExpect(status().isOk());

        assertThat(route(userId).isActive()).isTrue();
        assertThat(route(userId).shardId()).isEqualTo((short) 1);
        assertThat(countAccounts(shardVn, account.email())).isEqualTo(1);
        assertThat(countAccounts(shardTh, account.email())).isZero();
    }

    @Test
    void moveStoppedAfterTheTargetCommitEndsWithOneCopy() throws Exception {
        Account account = activated("VN");
        UUID userId = interruptMove(account, newPhone("US"), true, true);

        login(account.email(), PASSWORD).andExpect(status().isOk());
        login(account.phone(), PASSWORD).andExpect(status().isOk());

        assertThat(route(userId).isActive()).isTrue();
        assertThat(countAccounts(shardVn, account.email())).isEqualTo(1);
        assertThat(countAccounts(shardTh, account.email())).isZero();
    }

    @Test
    void sweepRecoversAMoveForACustomerWhoNeverSignsInAgain() throws Exception {
        Account account = activated("VN");
        UUID userId = interruptMove(account, newPhone("US"), true, true);

        sweep.recoverStaleMoves();

        assertThat(route(userId).isActive()).isTrue();
        assertThat(countAccounts(shardVn, account.email())).isEqualTo(1);
        assertThat(countAccounts(shardTh, account.email())).isZero();
    }

    @Test
    void moveThatIsStillRunningIsLeftAlone() throws Exception {
        Account account = activated("VN");
        String access = accessToken(account);
        UUID userId = interruptMove(account, newPhone("US"), false, false);

        updateMe(access, body(account.phone(), "VN", "2000-06-15")).andExpect(status().isServiceUnavailable());
        assertThat(route(userId).isMigrating()).isTrue();
    }

    @Test
    void staleEmailRouteFallsBackToTheDirectory() throws Exception {
        Account account = activated("VN");
        updateMe(accessToken(account), body(newPhone("US"), "US", "2000-06-15")).andExpect(status().isOk());
        String key = RoutingCacheRepository.emailKey(account.email());
        routingRedis.opsForValue().set(key, "1");   // the old shard, as a racing login could leave it

        login(account.email(), PASSWORD).andExpect(status().isOk());
        assertThat(routingRedis.opsForValue().get(key)).isEqualTo("2");
    }

    @Test
    void recoveryWaitingOnTheSourceLockLeavesAMoveThatFinishedMeanwhile() throws Exception {
        Account account = activated("VN");
        UUID userId = interruptMove(account, newPhone("US"), true, true);
        MigrationState state = directory.findStaleMigration(userId, Duration.ZERO).orElseThrow();

        try (Connection slowMove = shardVn.getDataSource().getConnection()) {
            slowMove.setAutoCommit(false);
            try (PreparedStatement lock = slowMove.prepareStatement(
                    "SELECT user_id FROM user_account WHERE user_id = ? FOR UPDATE")) {
                lock.setObject(1, userId);
                lock.executeQuery();
            }
            CompletableFuture<Void> recovering = CompletableFuture.runAsync(() -> migration.recover(state));
            Thread.sleep(500);
            assertThat(recovering).isNotDone();   // recover waits on the source lock
            directory.finishMigration(userId, (short) 2);   // the slow move switches the route...
            slowMove.rollback();                            // ...then fails to delete the source copy
            recovering.get(10, TimeUnit.SECONDS);
        }

        assertThat(route(userId).isActive()).isTrue();
        assertThat(route(userId).shardId()).isEqualTo((short) 2);
        assertThat(countAccounts(shardTh, account.email())).isEqualTo(1);
    }

    @Test
    void signInsDuringAMoveAreNotCountedTowardsTheLockout() throws Exception {
        Account account = activated("VN");
        UUID userId = interruptMove(account, newPhone("US"), false, false);

        for (int attempt = 0; attempt < 6; attempt++) {
            login(account.email(), PASSWORD)
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.error.code").value("INVALID_CREDENTIALS"));
        }
        directoryJdbc.sql("""
                UPDATE account_directory SET migration_started_at = now() - interval '10 minutes'
                WHERE user_id = :userId
                """).param("userId", userId).update();

        login(account.email(), PASSWORD).andExpect(status().isOk());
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

    //Leaves the directory as a move that stopped after beginMigration, optionally after the target commit.
    //aged = started longer ago than the recovery timeout, so recovery may act on it.
    private UUID interruptMove(Account account, String newPhone, boolean targetCommitted, boolean aged)
            throws Exception {
        UUID userId = UUID.fromString(field(me(accessToken(account)).andReturn(), "$.data.customerId"));
        routingRedis.delete(RoutingCacheRepository.emailKey(account.email()));
        assertThat(directory.beginMigration(userId, (short) 1, (short) 2, newPhone, account.phone())).isTrue();
        if (targetCommitted) {
            migrations.insertSnapshot(shards.get((short) 2),
                    migrations.lockSnapshot(shards.get((short) 1), userId).orElseThrow());
        }
        if (aged) {
            directoryJdbc.sql("""
                    UPDATE account_directory SET migration_started_at = now() - interval '10 minutes'
                    WHERE user_id = :userId
                    """).param("userId", userId).update();
        }
        return userId;
    }

    private DirectoryRoute route(UUID userId) {
        return directory.findRoute(userId).orElseThrow();
    }

    private static String body(String phone, String country, String birthday) {
        return """
                {"phone": "%s", "countryOfResidence": "%s", "birthday": "%s"}
                """.formatted(phone, country, birthday);
    }

    private static String bodyWithName(String phone, String country, String name) {
        return """
                {"phone": "%s", "countryOfResidence": "%s", "birthday": "2000-06-15", "displayName": "%s"}
                """.formatted(phone, country, name);
    }

    private static String newPhone(String country) {
        return ("US".equals(country) ? "+120" : "+849") + ThreadLocalRandom.current().nextInt(10_000_000, 99_999_999);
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
