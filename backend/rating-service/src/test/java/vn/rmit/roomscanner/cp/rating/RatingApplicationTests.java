package vn.rmit.roomscanner.cp.rating;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;

import com.fasterxml.jackson.databind.ObjectMapper;

import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.messaging.RetryPolicy;
import vn.rmit.roomscanner.cp.messaging.autoconfigure.CpKafkaClients;
import vn.rmit.roomscanner.cp.messaging.inbox.InboxDeduplicator;
import vn.rmit.roomscanner.cp.messaging.outbox.OutboxWriter;
import vn.rmit.roomscanner.cp.messaging.requestreply.RequestReplyClient;
import vn.rmit.roomscanner.cp.rating.repository.ReviewShards;
import vn.rmit.roomscanner.cp.rating.repository.V3__BackfillReviewLocator;
import vn.rmit.roomscanner.cp.rating.repository.V4__BackfillLocatorProviders;

/**
 * M2-05: the service starts against the shared cluster built by {@code infra/postgres/init-shared.sh},
 * connects with its own role and connection string, and Flyway applies its migrations on start (M2-05).
 * The shared cp-messaging library is auto-configured with its outbox and inbox tables (M2-06).
 */
@Testcontainers
@DirtiesContext
@AutoConfigureMockMvc
@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=true",
        "spring.kafka.listener.auto-startup=false"})
class RatingApplicationTests {

    private static final String OWN_PASSWORD = "rating-test-password";

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);
    @Container
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.1.1")
            .withStartupAttempts(3)
            .withEnv("KAFKA_HEAP_OPTS", "-Xms128m -Xmx256m");

    @Container
    static final PostgreSQLContainer<?> FIRST = shard("review_shard_1");
    @Container
    static final PostgreSQLContainer<?> SECOND = shard("review_shard_2");

    private static PostgreSQLContainer<?> shard(String name) {
        return new PostgreSQLContainer<>("postgres:17-alpine").withDatabaseName(name)
                .withUsername("rating_service").withPassword(OWN_PASSWORD);
    }

    @Container
    static final PostgreSQLContainer<?> SHARED_CLUSTER = new PostgreSQLContainer<>("postgres:17-alpine")
            .withCopyFileToContainer(
                    MountableFile.forHostPath(Path.of(System.getProperty("cp.infra.dir", "../../infra"),
                            "postgres", "init-shared.sh"), 0755),
                    "/docker-entrypoint-initdb.d/01-init-shared.sh")
            .withEnv(Map.of(
                    "IDENTITY_DB_PASSWORD", "identity-test-password",
                    "RATING_DB_PASSWORD", "rating-test-password",
                    "MEMBERSHIP_DB_PASSWORD", "membership-test-password",
                    "BOOKING_DB_PASSWORD", "booking-test-password",
                    "PAYMENT_DB_PASSWORD", "payment-test-password",
                    "NOTIFICATION_DB_PASSWORD", "notification-test-password"));

    @DynamicPropertySource
    static void sharedCluster(DynamicPropertyRegistry registry) {
        registry.add("KAFKA_BOOTSTRAP", KAFKA::getBootstrapServers);
        registry.add("RATING_CACHE_REDIS_HOST", REDIS::getHost);
        registry.add("RATING_CACHE_REDIS_PORT", () -> REDIS.getMappedPort(6379));
        registry.add("RATING_DB_HOST", SHARED_CLUSTER::getHost);
        registry.add("RATING_DB_PORT", () -> SHARED_CLUSTER.getMappedPort(5432));
        registry.add("RATING_DB_PASSWORD", () -> OWN_PASSWORD);
        registry.add("REVIEW_SHARD_1_DSN", FIRST::getJdbcUrl);
        registry.add("REVIEW_SHARD_2_DSN", SECOND::getJdbcUrl);
    }

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ApplicationContext context;

    @Autowired
    private TransactionTemplate transaction;

    @Autowired
    private OutboxWriter outbox;

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private ReviewShards shards;
    @Autowired private EnvelopeCodec codec;

    @Test
    void bothShardRelaysPublishReviewChangesToBooking() throws Exception {
        var kafka = context.getBean(CpKafkaClients.class);
        try (var events = kafka.consumerFactory().createConsumer("test-booking", "reviews-", "1")) {
            events.subscribe(List.of("rs.cp.rating.events"));
            String first = createOn("relay-first", "relay-owner", 1);
            String second = createOn("relay-second", "relay-owner", 2);
            mvc.perform(as("relay-owner", delete("/api/v1/reviews/" + first))).andExpect(status().isNoContent());

            // Other tests share the broker. Match only our reviews and tolerate at-least-once delivery.
            var bookings = Map.of(first, "relay-first", second, "relay-second");
            var received = new java.util.HashSet<String>();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (received.size() < 3 && System.nanoTime() < deadline) {
                for (var record : events.poll(Duration.ofMillis(250))) {
                    var event = codec.decode(record.value());
                    String booking = bookings.get(event.correlationId());
                    if (booking == null) continue;
                    assertThat(record.key()).isEqualTo(booking);
                    assertThat(event.payload().path("bookingId").asText()).isEqualTo(booking);
                    assertThat(event.payload().path("reviewId").asText()).isEqualTo(event.correlationId());
                    assertThat(event.payload().path("version").asLong()).isPositive();
                    received.add(booking + ":" + event.type());
                }
            }
            assertThat(received).containsExactlyInAnyOrder("relay-first:review.created",
                    "relay-first:review.archived", "relay-second:review.created");
        }
    }

    @Test
    void ratingRepliesUseOneShardEvictCachedPagesAndSurviveFailover() throws Exception {
        jdbc.update("INSERT INTO provider_review_shard VALUES ('kafka','p1',1), ('peer','p1',2)");
        stay("first", "kafka-one", "kafka", "2020-01-01");
        stay("second", "kafka-two", "kafka", "2020-01-01");
        try (var pp = new RatingPartner(context)) {
            pp.start();
            var empty = pp.stats();
            assertThat(empty.at("/overall/count").asInt()).isZero();
            assertThat(empty.at("/overall/average").isNull()).isTrue();
            assertThat(empty.at("/subcategories/SERVICE/average").isNull()).isTrue();
            assertThat(pp.page(null).path("items").isEmpty()).isTrue();
            String json = mvc.perform(as("kafka-one", post(PROVIDER).param("platformId", "kafka"))
                    .content(CREATE.replace("b1", "first"))).andExpect(status().isCreated())
                    .andReturn().getResponse().getContentAsString();
            String id = mapper.readTree(json).at("/data/reviewId").asText();
            assertThat(id).startsWith("rev-1-");
            assertThat(pp.stats().at("/overall/count").asInt()).isOne();
            assertThat(pp.page(null).at("/items/0/reviewId").asText()).isEqualTo(id);

            mvc.perform(as("kafka-two", post(PROVIDER).param("platformId", "kafka")).content("""
                    {"sourceBookingId":"second","overall":5,"categoryRatings":[
                        {"category":"SERVICE","score":4,"selectedOptionIds":[]}]}
                    """)).andExpect(status().isCreated());
            var stats = pp.stats();
            assertThat(stats.at("/overall/average").asDouble()).isEqualTo(3.5);
            assertThat(stats.at("/subcategories/SERVICE/count").asInt()).isEqualTo(2);
            assertThat(stats.at("/subcategories/SERVICE/average").asDouble()).isEqualTo(4.5);
            assertThat(stats.at("/subcategories/ROOM/count").asInt()).isOne();
            var options = stats.at("/subcategories/SERVICE/presetOptions");
            assertThat(options.get(0).path("optionId").asText()).isEqualTo("svc-high-1");
            assertThat(options.get(0).path("percentage").asDouble()).isEqualTo(50);
            assertThat(options.get(1).path("percentage").asDouble()).isEqualTo(50);
            assertThat(options.get(2).path("percentage").intValue()).isZero();
            var page = pp.page(null);
            assertThat(page.at("/items/0/customerName").asText()).isEqualTo("Guest");
            assertThat(page.at("/items/0").has("customerId")).isFalse();
            assertThat(pp.page(page.path("nextCursor").textValue()).at("/items/0/reviewId").asText()).isEqualTo(id);

            pp.verifyCacheAndIsolation(shards);
            String path = "/api/v1/reviews/" + id;
            mvc.perform(as("kafka-one", patch(path)).content("""
                    {"overall":3,"comment":"Edited","categoryRatings":[]}
                    """)).andExpect(status().isOk());
            assertThat(pp.stats().at("/overall/average").asDouble()).isEqualTo(4);
            assertThat(pp.stats().at("/subcategories/SERVICE/count").asInt()).isOne();
            assertThat(pp.page(page.path("nextCursor").textValue()).at("/items/0/comment").asText())
                    .isEqualTo("Edited");
            assertThat(pp.page(null).required("nextCursor").isTextual()).isTrue();
            // Simulate a failed eviction only. Redis reads still work after the archive commits.
            assertThat(REDIS.execInContainer("redis-cli", "ACL", "SETUSER", "default", "-del")
                    .getStdout().trim()).isEqualTo("OK");
            try {
                mvc.perform(as("kafka-one", delete(path))).andExpect(status().isNoContent());
            } finally {
                assertThat(REDIS.execInContainer("redis-cli", "ACL", "SETUSER", "default", "+del")
                        .getStdout().trim()).isEqualTo("OK");
            }
            pp.verifyFailover(page.required("nextCursor").textValue());
        }
    }

    @Test
    void multibytePageResumesAfterLastSentReviewAndRejectsOneOversizedItem() throws Exception {
        jdbc.update("INSERT INTO provider_review_shard VALUES ('large','p1',1)");
        var db = shards.provider("large", "p1").db();
        db.sql("""
                INSERT INTO review_record (review_id, platform_id, provider_id, provider_name, customer_id,
                    source_booking_id, reservation_version, overall, category_ratings, comment, created_at)
                SELECT 'rev-1-' || gen_random_uuid(), 'large', 'p1', 'Hotel', 'guest-' || n,
                    'stay-' || n, 1, 5, '[]', repeat(chr(26085), 7000), now() - n * interval '1 minute'
                FROM generate_series(1, 50) AS n
                """).update();
        var expected = db.sql("""
                SELECT review_id FROM review_record WHERE platform_id = 'large' ORDER BY created_at DESC
                """).query(String.class).list();
        try (var pp = new RatingPartner(context)) {
            pp.start();
            assertThat(pp.defaultPage("large").required("items").size()).isEqualTo(10);
            var first = pp.largePage("large", null).required("data");
            assertThat(first.required("items").size()).isEqualTo(49);
            var second = pp.largePage("large", first.required("nextCursor").textValue()).required("data");
            assertThat(second.required("nextCursor").isNull()).isTrue();
            var ids = new java.util.ArrayList<String>();
            first.required("items").forEach(item -> ids.add(item.required("reviewId").textValue()));
            second.required("items").forEach(item -> ids.add(item.required("reviewId").textValue()));
            assertThat(ids).containsExactlyElementsOf(expected);

            db.sql("UPDATE review_record SET comment = repeat(chr(26085), 350000) WHERE review_id = ?")
                    .param(expected.getFirst()).update();
            var error = pp.largePage("large", null).required("error");
            assertThat(error.required("code").textValue()).isEqualTo("REVIEW_TOO_LARGE");
            assertThat(error.required("retryable").booleanValue()).isFalse();
        }
    }

    @Test
    void staleCacheFillCannotUndoAnEviction() {
        var cache = context.getBean(vn.rmit.roomscanner.cp.rating.repository.RatingCache.class);
        cache.read("race", "p1", "stats", String.class, () -> {
            cache.evict("race", "p1");
            cache.read("race", "p1", "stats", String.class, () -> "fresh");
            return "stale";
        });
        assertThat(cache.read("race", "p1", "stats", String.class, () -> "miss")).isEqualTo("fresh");
    }

    private static final String PROVIDER = "/api/v1/providers/p1/reviews";
    private static final String MINE = "/api/v1/reviews/me";
    private static final String CREATE = """
            {"sourceBookingId":"b1","overall":2,"comment":"Clean",
             "categoryRatings":[{"category":"SERVICE","score":5,"selectedOptionIds":["svc-high-1","svc-high-2"]},
                                {"category":"ROOM","score":3,"selectedOptionIds":[]},
                                {"category":"FRIENDLINESS","score":1,"selectedOptionIds":[]}]}
            """;

    private MockHttpServletRequestBuilder as(String user, MockHttpServletRequestBuilder request) {
        return request.header("X-User-Id", user).header("X-User-Role", "CUSTOMER").contentType("application/json");
    }

    private void stay(String booking, String customer, String platform, String start) {
        jdbc.update("""
                INSERT INTO review_eligibility VALUES (?, ?, ?, 'p1', 'Hotel', 'APPROVED', 'ELIGIBLE', ?::timestamptz, 7)
                """, booking, customer, platform, start);
    }

    private String createOn(String platform, String customer, int shard) throws Exception {
        jdbc.update("INSERT INTO provider_review_shard VALUES (?, 'p1', ?)", platform, shard);
        stay(platform, customer, platform, "2020-01-01");
        String body = mvc.perform(as(customer, post(PROVIDER).param("platformId", platform))
                .content(CREATE.replace("b1", platform)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return mapper.readTree(body).at("/data/reviewId").asText();
    }

    @Test
    void upgradesExistingReviewsAndBackfillsOnlyActiveLocators() {
        var source = new DriverManagerDataSource(FIRST.getJdbcUrl(), FIRST.getUsername(), FIRST.getPassword());
        var legacy = new JdbcTemplate(source);
        Flyway.configure().dataSource(source).schemas("legacy").locations("classpath:db/shard")
                .target("1").load().migrate();
        legacy.update("""
                INSERT INTO legacy.review_record (review_id, platform_id, provider_id, provider_name, customer_id,
                    source_booking_id, reservation_version, overall, category_ratings, archived_at)
                VALUES ('rev-1-old', 'partner', 'hotel', 'Hotel', 'former', 'stay', 2, 3, '[]', '2026-01-01T00:00Z'),
                       ('rev-1-live', 'partner', 'hotel', 'Hotel', 'current', 'stay', 3, 5, '[]', null)
                """);
        Flyway.configure().dataSource(source).schemas("legacy")
                .table("flyway_schema_history_cp_messaging").locations("classpath:db/messaging")
                .baselineOnMigrate(true).baselineVersion("0").load().migrate();
        Flyway.configure().dataSource(source).schemas("legacy").locations("classpath:db/shard")
                .javaMigrations(new V3__BackfillReviewLocator(JdbcClient.create(jdbc), 1),
                        new V4__BackfillLocatorProviders(JdbcClient.create(jdbc), 1)).load().migrate();
        assertThat(legacy.queryForList("""
                SELECT envelope->'payload'->>'customerId' FROM legacy.outbox_event
                WHERE topic = 'rs.cp.rating.events' AND message_type = 'review.created'
                """, String.class)).containsExactly("current");
        assertThat(legacy.queryForList("SELECT review_id FROM legacy.review_record", String.class))
                .containsExactly("rev-1-live");
        assertThat(legacy.queryForList("""
                SELECT review_id FROM legacy.archived_review WHERE archived_at = '2026-01-01T00:00Z'
                """, String.class)).containsExactly("rev-1-old");
        assertThat(jdbc.queryForList("""
                SELECT review_id FROM review_locator WHERE customer_id IN ('former', 'current') AND shard_id = 1
                  AND platform_id = 'partner' AND provider_id = 'hotel'
                """, String.class)).containsExactly("rev-1-live");
    }

    @Test
    void locatorRequiresTheExactPlatformProviderPair() throws Exception {
        String id = createOn("fk-partner", "fk-owner", 2);
        assertThat(jdbc.queryForList("""
                SELECT review_id FROM review_locator WHERE platform_id = 'fk-partner'
                  AND provider_id = 'p1' AND shard_id = 2
                """, String.class)).containsExactly(id);
        jdbc.update("INSERT INTO provider_review_shard VALUES ('fk-other', 'another', 2)");
        assertThatThrownBy(() -> jdbc.update("UPDATE review_locator SET provider_id = 'another' WHERE review_id = ?", id))
                .hasMessageContaining("fk_locator_provider_route");
        assertThatThrownBy(() -> jdbc.update("UPDATE review_locator SET platform_id = NULL WHERE review_id = ?", id))
                .hasMessageContaining("fk_locator_provider_route");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM provider_review_shard WHERE platform_id = 'fk-partner'"))
                .hasMessageContaining("fk_locator_provider_route");
    }

    @Test
    void archiveMovesTheOriginalRowAndRollsBackOnInsertFailure() throws Exception {
        String id = createOn("archive", "archiver", 1);
        String path = "/api/v1/reviews/" + id;
        var db = shards.review(id).db();
        var original = db.sql("SELECT * FROM review_record WHERE review_id = ?").param(id).query().singleRow();
        assertThat(db.sql("""
                SELECT table_type FROM information_schema.tables
                WHERE table_schema = 'public' AND table_name = 'archived_review'
                """).query(String.class).single()).isEqualTo("BASE TABLE");
        db.sql("ALTER TABLE archived_review ADD CONSTRAINT reject_archive CHECK (customer_id <> 'archiver')").update();
        try {
            mvc.perform(as("archiver", delete(path))).andExpect(status().isServiceUnavailable())
                    .andExpect(header().string("Retry-After", "10"));
            assertThat(db.sql("SELECT * FROM review_record WHERE review_id = ?").param(id).query().singleRow())
                    .isEqualTo(original);
            mvc.perform(as("archiver", get(MINE))).andExpect(jsonPath("$.data.items[0].reviewId").value(id));
        } finally {
            db.sql("ALTER TABLE archived_review DROP CONSTRAINT reject_archive").update();
        }

        mvc.perform(as("archiver", delete(path))).andExpect(status().isNoContent());
        assertThat(db.sql("SELECT count(*) FROM review_record WHERE review_id = ?")
                .param(id).query(Integer.class).single()).isZero();
        var archived = db.sql("SELECT * FROM archived_review WHERE review_id = ?").param(id).query().singleRow();
        assertThat(archived).containsAllEntriesOf(original).containsKey("archived_at");
        assertThat(archived.get("archived_at")).isNotNull();
        assertThat(shards.forCustomer("archiver")).isEmpty();
        // Failed archive rolled back, successful archive queued exactly once on the original shard.
        var events = db.sql("""
                SELECT envelope::text FROM outbox_event WHERE topic = 'rs.cp.rating.events'
                    AND envelope->>'correlationId' = ? ORDER BY id
                """).param(id).query(String.class).list();
        assertThat(events).hasSize(2);
        var created = codec.decode(events.getFirst());
        var archivedEvent = codec.decode(events.getLast());
        assertThat(created.type()).isEqualTo("review.created");
        assertThat(created.payload().path("reviewId").asText()).isEqualTo(id);
        assertThat(java.time.Instant.parse(created.payload().path("occurredAt").asText())).isEqualTo(created.timestamp());
        assertThat(created.payload().path("customerId").asText()).isEqualTo("archiver");
        assertThat(created.payload().path("bookingId").asText()).isEqualTo(original.get("source_booking_id"));
        assertThat(archivedEvent.type()).isEqualTo("review.archived");
        assertThat(archivedEvent.payload().path("version").asLong())
                .isGreaterThan(created.payload().path("version").asLong());
        mvc.perform(as("archiver", get(MINE))).andExpect(jsonPath("$.data.items").isEmpty());
        mvc.perform(get(PROVIDER).param("platformId", "archive")).andExpect(jsonPath("$.data.items").isEmpty());
    }

    @Test
    void myReviewsSkipsUnrelatedShardsButSurfacesRequiredFailures() throws Exception {
        String id = createOn("only-first", "one", 1);
        createOn("both-first", "two", 1);
        String other = createOn("both-second", "two", 2);
        var db = shards.review(other).db();
        db.sql("ALTER VIEW review RENAME TO offline_review").update();
        try {
            mvc.perform(as("one", get(MINE))).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.items[0].reviewId").value(id));
            mvc.perform(as("two", get(MINE))).andExpect(status().isServiceUnavailable())
                    .andExpect(header().string("Retry-After", "10")).andExpect(jsonPath("$.error.retryable").value(true));
            mvc.perform(as("two", delete("/api/v1/reviews/" + other))).andExpect(status().isNoContent());
            mvc.perform(as("two", get(MINE))).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.items.length()").value(1));
        } finally {
            db.sql("ALTER VIEW offline_review RENAME TO review").update();
        }
    }

    @Test
    void archiveRetryRepairsLocatorAfterDirectoryCommitFailure() throws Exception {
        String id = createOn("archive-retry", "archive-owner", 2);
        String path = "/api/v1/reviews/" + id;
        var db = shards.review(id).db();
        jdbc.execute("""
                CREATE FUNCTION fail_locator_commit() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN RAISE EXCEPTION 'test directory commit failure'; END $$;
                CREATE CONSTRAINT TRIGGER fail_locator_commit AFTER DELETE ON review_locator
                DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION fail_locator_commit()
                """);
        try {
            mvc.perform(as("archive-owner", delete(path))).andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.error.retryable").value(true));
        } finally {
            jdbc.execute("DROP TRIGGER fail_locator_commit ON review_locator; DROP FUNCTION fail_locator_commit()");
        }
        assertThat(db.sql("SELECT count(*) FROM review_record WHERE review_id = ?")
                .param(id).query(Integer.class).single()).isZero();
        assertThat(db.sql("SELECT count(*) FROM archived_review WHERE review_id = ?")
                .param(id).query(Integer.class).single()).isOne();
        mvc.perform(as("someone-else", delete(path))).andExpect(status().isNotFound());
        assertThat(shards.forCustomer("archive-owner")).hasSize(1);
        mvc.perform(as("archive-owner", delete(path))).andExpect(status().isNoContent());
        mvc.perform(as("archive-owner", delete(path))).andExpect(status().isNotFound());
        assertNoShardDependency("archive-owner", db);
    }

    @Test
    void failedShardCommitCleansNewLocatorBeforeCreateRetry() throws Exception {
        String customer = "create-owner";
        jdbc.update("INSERT INTO provider_review_shard VALUES ('create-retry', 'p1', 2)");
        stay("create-retry", customer, "create-retry", "2020-01-01");
        String input = CREATE.replace("b1", "create-retry");
        var db = shards.provider("create-retry", "p1").db();
        db.sql("""
                CREATE FUNCTION fail_review_commit() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN RAISE EXCEPTION 'test shard commit failure'; END $$;
                CREATE CONSTRAINT TRIGGER fail_review_commit AFTER INSERT ON review_record
                DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION fail_review_commit()
                """).update();
        try {
            mvc.perform(as(customer, post(PROVIDER).param("platformId", "create-retry")).content(input))
                    .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.error.retryable").value(true));
        } finally {
            db.sql("DROP TRIGGER fail_review_commit ON review_record; DROP FUNCTION fail_review_commit()").update();
        }
        assertNoShardDependency(customer, db);
        String response = mvc.perform(as(customer, post(PROVIDER).param("platformId", "create-retry")).content(input))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String id = mapper.readTree(response).at("/data/reviewId").asText();
        assertThat(jdbc.queryForList("SELECT review_id FROM review_locator WHERE customer_id = ?", String.class, customer))
                .containsExactly(id);
        mvc.perform(as(customer, delete("/api/v1/reviews/" + id))).andExpect(status().isNoContent());
        assertNoShardDependency(customer, db);
    }

    private void assertNoShardDependency(String customer, JdbcClient db) throws Exception {
        assertThat(shards.forCustomer(customer)).isEmpty();
        db.sql("ALTER VIEW review RENAME TO offline_review").update();
        try {
            mvc.perform(as(customer, get(MINE))).andExpect(status().isOk()).andExpect(jsonPath("$.data.items").isEmpty());
        } finally {
            db.sql("ALTER VIEW offline_review RENAME TO review").update();
        }
    }

    @Test
    void locatorInsertFailureRollsBackTheActiveReview() throws Exception {
        stay("unindexed", "unindexed", "unindexed", "2020-01-01");
        jdbc.execute("ALTER TABLE review_locator ADD CONSTRAINT reject_locator CHECK (customer_id <> 'unindexed')");
        try {
            mvc.perform(as("unindexed", post(PROVIDER).param("platformId", "unindexed"))
                    .content(CREATE.replace("b1", "unindexed"))).andExpect(status().isServiceUnavailable());
            mvc.perform(get(PROVIDER).param("platformId", "unindexed"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.items").isEmpty());
        } finally {
            jdbc.execute("ALTER TABLE review_locator DROP CONSTRAINT reject_locator");
        }
    }

    @Test
    void rejectsOversizedCommentsOnCreateAndEditWithoutChangingTheReview() throws Exception {
        stay("long-comment", "author", "length", "2020-01-01");
        String input = CREATE.replace("b1", "long-comment");
        String boundary = "😀".repeat(20_000);
        String oversized = boundary + "x";
        mvc.perform(as("author", post(PROVIDER).param("platformId", "length"))
                .content(input.replace("Clean", oversized)))
                .andExpect(status().is(422)).andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
        String body = mvc.perform(as("author", post(PROVIDER).param("platformId", "length"))
                .content(input.replace("Clean", boundary)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String path = "/api/v1/reviews/" + mapper.readTree(body).at("/data/reviewId").asText();
        mvc.perform(as("author", patch(path)).content("{\"comment\":\"" + oversized + "\"}"))
                .andExpect(status().is(422)).andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
        mvc.perform(as("author", get(MINE))).andExpect(jsonPath("$.data.items[0].comment").value(boundary));
        String edited = "a".repeat(20_000);
        mvc.perform(as("author", patch(path)).content("{\"comment\":\"" + edited + "\"}"))
                .andExpect(status().isOk());
        mvc.perform(as("author", get(MINE))).andExpect(jsonPath("$.data.items[0].comment").value(edited));
    }

    @Test
    void rejectsNonTextCommentsOnBothWritesWithoutChangingText() throws Exception {
        stay("comment", "writer", "comment", "2020-01-01");
        String input = CREATE.replace("b1", "comment");
        for (String value : List.of("true", "123")) {
            mvc.perform(as("writer", post(PROVIDER).param("platformId", "comment"))
                    .content(input.replace("\"Clean\"", value))).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
        }
        String body = mvc.perform(as("writer", post(PROVIDER).param("platformId", "comment")).content(input))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String path = "/api/v1/reviews/" + mapper.readTree(body).at("/data/reviewId").asText();
        for (String value : List.of("false", "123")) {
            mvc.perform(as("writer", patch(path)).content("{\"comment\":" + value + "}"))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
        }
        mvc.perform(as("writer", get(MINE))).andExpect(jsonPath("$.data.items[0].comment").value("Clean"));
    }

    @Test
    void bothListsEnforceTheSharedPageLimit() throws Exception {
        for (int limit : List.of(50, 51, 100)) {
            var expected = limit == 50 ? status().isOk() : status().isBadRequest();
            mvc.perform(get("/api/v1/providers/page-test/reviews").param("limit", String.valueOf(limit)))
                    .andExpect(expected);
            mvc.perform(as("pages", get(MINE)).param("limit", String.valueOf(limit))).andExpect(expected);
        }
    }

    @Test
    void providerWithoutReviewsHasAStableRoute() throws Exception {
        String path = "/api/v1/providers/empty/reviews";
        for (int i = 0; i < 2; i++) {
            mvc.perform(get(path)).andExpect(status().isOk()).andExpect(jsonPath("$.data.items").isEmpty());
        }
        assertThat(jdbc.queryForObject("SELECT shard_id FROM provider_review_shard WHERE provider_id='empty'",
                Integer.class)).isIn(1, 2);
    }

    @Test
    void lifecycleAcrossTwoShardsPreservesOwnershipPrivacyAndArchive() throws Exception {
        jdbc.update("INSERT INTO provider_review_shard VALUES ('platform-14','p1',2), ('other','p1',1)");
        stay("b1", "alice", "platform-14", "2020-01-01");
        stay("b2", "alice", "other", "2020-01-01");
        String body = mvc.perform(as("alice", post(PROVIDER)).content(CREATE))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.overall").value(2))
                .andReturn().getResponse().getContentAsString();
        String id = mapper.readTree(body).at("/data/reviewId").asText();
        String path = "/api/v1/reviews/" + id;
        mvc.perform(as("alice", post(PROVIDER)).content(CREATE)).andExpect(status().isConflict());
        mvc.perform(as("alice", post(PROVIDER).param("platformId", "other"))
                .content(CREATE.replace("b1", "b2").replace("Clean", "Other")))
                .andExpect(status().isCreated());
        mvc.perform(get(PROVIDER).param("platformId", "other")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].comment").value("Other"));
        mvc.perform(get(PROVIDER)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].reviewId").value(id))
                .andExpect(jsonPath("$.data.items[0].customerName").value("Guest"))
                .andExpect(jsonPath("$.data.items[0].customerId").doesNotExist())
                .andExpect(jsonPath("$.data.items[0].sourceBookingId").doesNotExist());
        String first = mvc.perform(as("alice", get(MINE)).param("limit", "1"))
                .andExpect(jsonPath("$.data.items[0].comment").value("Other"))
                .andReturn().getResponse().getContentAsString();
        String cursor = mapper.readTree(first).at("/data/nextCursor").asText();
        mvc.perform(as("alice", get(MINE)).param("cursor", cursor))
                .andExpect(jsonPath("$.data.items[0].reviewId").value(id))
                .andExpect(jsonPath("$.data.items[0].categoryRatings[0].score").value(5))
                .andExpect(jsonPath("$.data.nextCursor").isEmpty());
        mvc.perform(as("bob", get(MINE))).andExpect(jsonPath("$.data.items").isEmpty());
        mvc.perform(as("bob", patch(path)).content("{\"overall\":4}")).andExpect(status().isNotFound());
        mvc.perform(as("bob", delete(path))).andExpect(status().isNotFound());
        mvc.perform(as("alice", patch(path)).content("{\"sourceBookingId\":\"b2\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(as("alice", patch(path)).content("{\"overall\":null}")).andExpect(status().isBadRequest());
        mvc.perform(as("alice", patch(path)).content("""
                {"categoryRatings":[{"category":"ROOM","score":1,"selectedOptionIds":["room-high-1"]}]}
                """)).andExpect(status().isBadRequest());
        mvc.perform(as("alice", patch(path)).content("{\"overall\":4}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.overall").value(4));
        mvc.perform(get(PROVIDER)).andExpect(jsonPath("$.data.items[0].comment").value("Clean"));
        mvc.perform(as("alice", patch(path)).content("{\"comment\":null}")).andExpect(status().isOk());
        mvc.perform(as("alice", delete(path))).andExpect(status().isNoContent());
        mvc.perform(as("alice", patch(path)).content("{\"overall\":3}")).andExpect(status().isNotFound());
        mvc.perform(get(PROVIDER)).andExpect(jsonPath("$.data.items").isEmpty());
        mvc.perform(as("alice", get(MINE))).andExpect(jsonPath("$.data.items.length()").value(1));
        assertThat(shards.review(id).db().sql("""
                SELECT count(*) FROM archived_review WHERE review_id = ? AND customer_id = 'alice'
                AND provider_id = 'p1' AND source_booking_id = 'b1' AND reservation_version = 7
                AND overall = 4 AND comment IS NULL AND jsonb_array_length(category_ratings) = 3
                """).param(id).query(Integer.class).single()).isOne();
    }

    @Test
    void eligibilityFailsClosedAndRejectsEarlyCreation() throws Exception {
        stay("future", "owner", "platform-14", "2100-01-01");
        String input = CREATE.replace("b1", "future");
        mvc.perform(as("owner", post(PROVIDER)).content(input)).andExpect(status().isConflict())
                .andExpect(header().doesNotExist("Retry-After"))
                .andExpect(jsonPath("$.error.code").value("REVIEW_NOT_ELIGIBLE"));
        mvc.perform(as("other", post(PROVIDER)).content(input)).andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "10"))
                .andExpect(jsonPath("$.error.code").value("REVIEW_EVIDENCE_UNAVAILABLE"));
        mvc.perform(as("owner", post(PROVIDER)).content(CREATE.replace("b1", "missing")))
                .andExpect(header().string("Retry-After", "10"))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.error.retryable").value(true))
                .andExpect(jsonPath("$.error.code").value("BOOKING_PROJECTION_NOT_READY"));
    }

    @Test
    void optionalScoresAndExplicitReplacement() throws Exception {
        stay("simple", "guest", "partner", "2020-01-01");
        String body = mvc.perform(as("guest", post(PROVIDER).param("platformId", "partner"))
                .content("{\"sourceBookingId\":\"simple\",\"overall\":1}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String path = "/api/v1/reviews/" + mapper.readTree(body).at("/data/reviewId").asText();
        mvc.perform(as("guest", patch(path)).content("""
                {"categoryRatings":[{"category":"ROOM","score":5,"selectedOptionIds":["room-high-1"]}]}
                """)).andExpect(status().isOk()).andExpect(jsonPath("$.data.overall").value(1));
        mvc.perform(as("guest", get(MINE))).andExpect(jsonPath("$.data.items[0].categoryRatings[0].score").value(5));
        mvc.perform(as("guest", patch(path)).content("{\"categoryRatings\":[]}")).andExpect(status().isOk());
        mvc.perform(as("guest", get(MINE))).andExpect(jsonPath("$.data.items[0].categoryRatings").isEmpty());
    }

    @Test
    void optionsAndWriteValidation() throws Exception {
        mvc.perform(get("/api/v1/review-options?category=SERVICE&stars=4"))
                .andExpect(jsonPath("$.data.starGroup").value("4-5"))
                .andExpect(jsonPath("$.data.options[0].optionId").value("svc-high-1"));
        mvc.perform(get(MINE)).andExpect(status().isUnauthorized());
        mvc.perform(get(MINE).header("X-User-Id", "admin").header("X-User-Role", "ADMIN"))
                .andExpect(status().isForbidden());
        mvc.perform(get(PROVIDER).param("cursor", "invalid")).andExpect(status().isBadRequest());
        for (String invalid : List.of(CREATE.replace(":2,", ":0,"), CREATE.replace(":2,", ":3.5,"),
                CREATE.replace(":5,", ":6,"), CREATE.replace("svc-high-2", "svc-high-1"),
                CREATE.replace("svc-high-2", "room-high-1"), CREATE.replace("svc-high-2", "svc-low-1"),
                CREATE.replace("svc-high-2", "svc-high-2\",\"third"), CREATE.replace("Clean", "x ".repeat(1001)))) {
            mvc.perform(as("tester", post(PROVIDER)).content(invalid))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
        }
    }

    @Test
    void connectsToItsOwnDatabaseWithItsOwnRole() {
        assertThat(jdbc.queryForObject("SELECT current_user", String.class)).isEqualTo("rating_service");
        assertThat(jdbc.queryForObject("SELECT current_database()", String.class)).isEqualTo("review_directory");
    }

    @Test
    void flywayAppliesTheBaselineOnStart() {
        Integer applied = jdbc.queryForObject(
                "SELECT count(*) FROM flyway_schema_history WHERE version = '1' AND success", Integer.class);
        assertThat(applied).isEqualTo(1);
    }

    @Test
    void sharedMessagingLibraryIsWiredWithItsOutboxAndInboxTables() {
        assertThat(context.getBean(RequestReplyClient.class).policy()).isEqualTo(RetryPolicy.DEFAULT);
        assertThat(context.getBean(OutboxWriter.class)).isNotNull();
        assertThat(context.getBean(InboxDeduplicator.class)).isNotNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM flyway_schema_history_cp_messaging "
                + "WHERE version = '1' AND success", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM flyway_schema_history", Integer.class))
                .as("the service's own history holds only its own migrations").isEqualTo(4);
        assertThat(jdbc.queryForList("SELECT to_regclass('outbox_event')::text, to_regclass('inbox_message')::text"))
                .singleElement().satisfies(row -> assertThat(row.values()).doesNotContainNull());
    }

    @Test
    void outboxWriteJoinsTheServicesJpaTransaction() {
        KafkaEnvelope<Map<String, String>> event = KafkaEnvelope.event("test.event", "corr-jpa",
                Map.of("orderId", "ord-jpa"));
        String count = "SELECT count(*) FROM outbox_event WHERE message_id = ?";

        transaction.executeWithoutResult(status -> {
            outbox.enqueue("test.events", "ord-jpa", event);
            assertThat(jdbc.queryForObject(count, Integer.class, event.messageId())).isEqualTo(1);
            status.setRollbackOnly();
        });

        assertThat(transaction.getTransactionManager()).isInstanceOf(JpaTransactionManager.class);
        assertThat(jdbc.queryForObject(count, Integer.class, event.messageId()))
                .as("rolled back together with the business transaction").isZero();
    }

    @Test
    void cannotConnectToAnotherServicesDatabase() {
        String otherDatabase = "jdbc:postgresql://%s:%d/identity_directory"
                .formatted(SHARED_CLUSTER.getHost(), SHARED_CLUSTER.getMappedPort(5432));

        assertThatThrownBy(() -> DriverManager.getConnection(otherDatabase, "rating_service", OWN_PASSWORD).close())
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("permission denied for database");
    }
}
