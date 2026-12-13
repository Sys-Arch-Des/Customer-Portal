package vn.rmit.roomscanner.cp.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.hamcrest.Matchers.containsString;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

import vn.rmit.roomscanner.cp.identity.mail.ActivationMailer;
import vn.rmit.roomscanner.cp.identity.repository.AccountShard;
import vn.rmit.roomscanner.cp.identity.repository.UserAccountRepository;

@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false"})
@AutoConfigureMockMvc
class RegistrationRaceTests extends IdentityTestDatabases {
    @DynamicPropertySource
    static void routingRedis(DynamicPropertyRegistry registry) {
        registry.add("ROUTING_REDIS_HOST", RegistrationFlowTests.ROUTING_REDIS::getHost);
        registry.add("ROUTING_REDIS_PORT", () -> RegistrationFlowTests.ROUTING_REDIS.getMappedPort(6379));
    }

    private final JdbcTemplate shardVn = shardJdbc(SHARD_VN, "identity_shard_vn");
    private final JdbcTemplate shardTh = shardJdbc(SHARD_TH, "identity_shard_th");

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate directory;

    @MockitoBean
    private ActivationMailer mailer;

    @MockitoSpyBean
    private UserAccountRepository accounts;

    @BeforeEach
    void mailerAcceptsEveryEmail() {
        when(mailer.sendActivation(anyString(), anyString(), any())).thenReturn(true);
    }

    @Test
    void cleanupWaitsForAnOpenRegistrationSoOneEmailNeverLandsOnTwoShards() throws Exception {
        String email = uniqueEmail();
        CountDownLatch writerPaused = new CountDownLatch(1);
        CountDownLatch resumeWriter = new CountDownLatch(1);
        // Pause the VN writer inside its shard transaction, after its claim and account rows.
        doAnswer(invocation -> {
            AccountShard shard = invocation.getArgument(0);
            if (shard.shardId() == 1) {
                writerPaused.countDown();
                resumeWriter.await(30, TimeUnit.SECONDS);
            }
            return invocation.callRealMethod();
        }).when(accounts).insertActivationToken(any(), any(), any(), any(), any());

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> vn = pool.submit(() -> register(email, "VN"));
            assertThat(writerPaused.await(30, TimeUnit.SECONDS)).isTrue();
            // Make the open VN reservation look older than the 5 minute timeout, as in the review.
            directory.update("UPDATE account_directory SET created_at = now() - interval '6 minutes' "
                    + "WHERE email_normalized = ?", email);

            Future<Integer> th = pool.submit(() -> register(email, "TH"));
            waitUntilASessionWaitsForALock(shardVn);   // the TH cleanup is blocked on the VN claim
            resumeWriter.countDown();

            assertThat(vn.get(30, TimeUnit.SECONDS)).isEqualTo(201);
            assertThat(th.get(30, TimeUnit.SECONDS)).isEqualTo(409);
        } finally {
            resumeWriter.countDown();
            pool.shutdownNow();
        }

        assertThat(countAccounts(shardVn, email)).isEqualTo(1);
        assertThat(countAccounts(shardTh, email)).isZero();
        Map<String, Object> route = directory.queryForMap(
                "SELECT shard_id, routing_state FROM account_directory WHERE email_normalized = ?", email);
        assertThat(((Number) route.get("shard_id")).intValue()).isEqualTo(1);
        assertThat(route.get("routing_state")).isEqualTo("ACTIVE");

        mvc.perform(post("/api/v1/auth/activate").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"activationToken\": \"" + emailedTokens(email).get(0) + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accountStatus").value("ACTIVE"));
    }

    @Test
    void resendNeverReleasesAPendingRoute() throws Exception {
        String email = uniqueEmail();
        UUID userId = UUID.randomUUID();
        directory.update("""
                INSERT INTO account_directory (user_id, email_normalized, phone_e164, shard_id, routing_state, created_at)
                VALUES (?, ?, ?, 1, 'PENDING', now() - interval '1 hour')
                """, userId, email, uniquePhone());

        mvc.perform(post("/api/v1/auth/resend-activation").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\": \"" + email + "\"}"))
                .andExpect(status().isAccepted());

        assertThat(directory.queryForObject("SELECT routing_state FROM account_directory WHERE user_id = ?",
                String.class, userId)).isEqualTo("PENDING");
    }

    @Test
    void anUnknownCommitOutcomeKeepsTheReservationSoAnotherShardCannotTakeTheEmail() throws Exception {
        String email = uniqueEmail();
        AtomicBoolean failNextCommit = new AtomicBoolean(true);
        // Let the VN shard transaction commit, then fail as if the commit acknowledgement was lost.
        doAnswer(invocation -> {
            Object result = invocation.callRealMethod();
            AccountShard shard = invocation.getArgument(0);
            if (shard.shardId() == 1 && failNextCommit.getAndSet(false)) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        throw new IllegalStateException("commit acknowledgement lost");
                    }
                });
            }
            return result;
        }).when(accounts).insertActivationToken(any(), any(), any(), any(), any());

        assertThat(register(email, "VN")).isEqualTo(503);
        assertThat(countAccounts(shardVn, email)).isEqualTo(1);
        assertThat(routeState(email)).isEqualTo("PENDING");

        // A retry in another country must not create a second account. It finds the VN account instead.
        assertThat(register(email, "TH")).isEqualTo(409);
        assertThat(countAccounts(shardTh, email)).isZero();
        assertThat(routeState(email)).isEqualTo("ACTIVE");

        // The user can still finish: once the cooldown has passed, a resend delivers a working link.
        shardVn.update("""
                UPDATE account_token SET created_at = created_at - interval '2 minutes'
                WHERE user_id = (SELECT user_id FROM user_account WHERE email = ?)
                """, email);
        mvc.perform(post("/api/v1/auth/resend-activation").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\": \"" + email + "\"}"))
                .andExpect(status().isAccepted());
        mvc.perform(post("/api/v1/auth/activate").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"activationToken\": \"" + emailedTokens(email).get(0) + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accountStatus").value("ACTIVE"));
    }

    @Test
    void aCleanupThatStoppedAfterItsClaimIsFinishedByTheNextRegistration() throws Exception {
        String email = uniqueEmail();
        UUID abandoned = UUID.randomUUID();
        seedStalePendingRoute(abandoned, email);
        // An earlier cleanup committed its claim on the shard, then stopped before deleting the route.
        shardVn.update("INSERT INTO registration_claim (user_id, claimed_by) VALUES (?, 'CLEANUP')", abandoned);

        assertThat(register(email, "VN")).isEqualTo(201);

        assertThat(routeState(email)).isEqualTo("ACTIVE");
        assertThat(directory.queryForObject("SELECT count(*) FROM account_directory WHERE user_id = ?",
                Integer.class, abandoned)).isZero();
    }

    @Test
    void aRegistrationClaimIsNeverTakenOverByCleanup() throws Exception {
        String email = uniqueEmail();
        UUID writer = UUID.randomUUID();
        seedStalePendingRoute(writer, email);
        shardVn.update("INSERT INTO registration_claim (user_id, claimed_by) VALUES (?, 'REGISTRATION')", writer);

        assertThat(register(email, "TH")).isEqualTo(409);

        assertThat(directory.queryForObject("SELECT routing_state FROM account_directory WHERE user_id = ?",
                String.class, writer)).isEqualTo("PENDING");
        assertThat(countAccounts(shardTh, email)).isZero();
    }

    @Test
    void aCommitThatRolledBackAfterTheWritesExplainsHowToContinueAndFreesTheEmailAfterTheTimeout() throws Exception {
        String email = uniqueEmail();
        AtomicBoolean failNextCommit = new AtomicBoolean(true);
        // The VN writes succeed, then the commit itself fails and rolls back.
        doAnswer(invocation -> {
            Object result = invocation.callRealMethod();
            AccountShard shard = invocation.getArgument(0);
            if (shard.shardId() == 1 && failNextCommit.getAndSet(false)) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                        throw new IllegalStateException("commit failed");
                    }
                });
            }
            return result;
        }).when(accounts).insertActivationToken(any(), any(), any(), any(), any());

        String json = """
                {"email": "%s", "phone": "%s", "countryOfResidence": "VN", "birthday": "2000-06-15",
                 "password": "Passw0rd!", "passportNumber": null}
                """.formatted(email, uniquePhone());
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.retryable").value(true))
                .andExpect(jsonPath("$.error.message").value(containsString("register again")));
        assertThat(countAccounts(shardVn, email)).isZero();
        assertThat(routeState(email)).isEqualTo("PENDING");

        // Once the reservation is older than pending-route-timeout, registering again succeeds.
        directory.update("UPDATE account_directory SET created_at = now() - interval '6 minutes' "
                + "WHERE email_normalized = ?", email);
        assertThat(register(email, "VN")).isEqualTo(201);
        assertThat(countAccounts(shardVn, email)).isEqualTo(1);
        assertThat(routeState(email)).isEqualTo("ACTIVE");
    }

    private int register(String email, String country) throws Exception {
        String json = """
                {"email": "%s", "phone": "%s", "countryOfResidence": "%s", "birthday": "2000-06-15",
                 "password": "Passw0rd!", "passportNumber": null}
                """.formatted(email, uniquePhone(), country);
        return mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON).content(json))
                .andReturn().getResponse().getStatus();
    }

    private static void waitUntilASessionWaitsForALock(JdbcTemplate shard) throws InterruptedException {
        for (int i = 0; i < 300; i++) {
            Integer waiting = shard.queryForObject(
                    "SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock'", Integer.class);
            if (waiting != null && waiting > 0) {
                return;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Cleanup never waited for the open registration");
    }

    private static int countAccounts(JdbcTemplate shard, String email) {
        return shard.queryForObject("SELECT count(*) FROM user_account WHERE email = ?", Integer.class, email);
    }

    private String routeState(String email) {
        return directory.queryForObject("SELECT routing_state FROM account_directory WHERE email_normalized = ?",
                String.class, email);
    }

    private void seedStalePendingRoute(UUID userId, String email) {
        directory.update("""
                INSERT INTO account_directory (user_id, email_normalized, phone_e164, shard_id, routing_state, created_at)
                VALUES (?, ?, ?, 1, 'PENDING', now() - interval '1 hour')
                """, userId, email, uniquePhone());
    }

    //Every token mailed to this address, oldest first
    private List<String> emailedTokens(String email) {
        ArgumentCaptor<String> link = ArgumentCaptor.forClass(String.class);
        verify(mailer, atLeastOnce()).sendActivation(eq(email), link.capture(), any());
        return link.getAllValues().stream()
                .map(value -> value.substring(value.indexOf("token=") + "token=".length()))
                .toList();
    }

    private static String uniqueEmail() {
        return "user_" + UUID.randomUUID().toString().substring(0, 8) + "@example.com";
    }

    private static String uniquePhone() {
        return "+849" + ThreadLocalRandom.current().nextInt(10_000_000, 99_999_999);
    }
}
