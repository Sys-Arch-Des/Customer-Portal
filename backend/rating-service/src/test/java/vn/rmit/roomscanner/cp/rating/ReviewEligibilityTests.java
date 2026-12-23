package vn.rmit.roomscanner.cp.rating;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.rating.messaging.ReviewEligibilityListener;
import vn.rmit.roomscanner.cp.rating.service.BookingEligibility;

/** M2-30: Booking's review evidence lands in {@code review_eligibility}; a newer reservationVersion wins. */
@Testcontainers
@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false",
        "cp.rating.eligibility-listener.enabled=false"})
class ReviewEligibilityTests {

    private static final String OWN_PASSWORD = "rating-test-password";

    @Container
    static final PostgreSQLContainer<?> FIRST = shard("review_shard_1");
    @Container
    static final PostgreSQLContainer<?> SECOND = shard("review_shard_2");
    @Container
    static final PostgreSQLContainer<?> SHARED_CLUSTER = new PostgreSQLContainer<>("postgres:17-alpine")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of(System.getProperty("cp.infra.dir",
                    "../../infra"), "postgres", "init-shared.sh"), 0755), "/docker-entrypoint-initdb.d/01-init-shared.sh")
            .withEnv(Map.of("IDENTITY_DB_PASSWORD", "x1", "RATING_DB_PASSWORD", OWN_PASSWORD,
                    "MEMBERSHIP_DB_PASSWORD", "x3", "BOOKING_DB_PASSWORD", "x4", "PAYMENT_DB_PASSWORD", "x5",
                    "NOTIFICATION_DB_PASSWORD", "x6"));

    private static PostgreSQLContainer<?> shard(String name) {
        return new PostgreSQLContainer<>("postgres:17-alpine").withDatabaseName(name)
                .withUsername("rating_service").withPassword(OWN_PASSWORD);
    }

    @DynamicPropertySource
    static void databases(DynamicPropertyRegistry registry) {
        registry.add("RATING_DB_HOST", SHARED_CLUSTER::getHost);
        registry.add("RATING_DB_PORT", () -> SHARED_CLUSTER.getMappedPort(5432));
        registry.add("RATING_DB_PASSWORD", () -> OWN_PASSWORD);
        registry.add("REVIEW_SHARD_1_DSN", FIRST::getJdbcUrl);
        registry.add("REVIEW_SHARD_2_DSN", SECOND::getJdbcUrl);
    }

    @Autowired
    ReviewEligibilityListener listener;
    @Autowired
    BookingEligibility eligibility;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    org.springframework.core.env.Environment environment;
    @Autowired
    org.springframework.kafka.listener.DefaultErrorHandler kafkaErrors;

    final EnvelopeCodec codec = new EnvelopeCodec();
    final ObjectMapper json = new ObjectMapper();

    @Test
    void theListenerUsesAMachine4GroupAndRetriesDatabaseErrors() {
        // Machine 4 grants CP consumer groups by the rs.cp. prefix only (provision.sh).
        assertThat(environment.getProperty("spring.kafka.consumer.group-id")).isEqualTo("rs.cp.rating");
        // removeClassification returns the stored rule; both are put back so the shared bean stays unchanged.
        try {
            assertThat(kafkaErrors.removeClassification(org.springframework.dao.DataAccessException.class))
                    .as("database errors are retried, not skipped").isTrue();
            assertThat(kafkaErrors.removeClassification(org.springframework.dao.DataIntegrityViolationException.class))
                    .as("a value the database refuses is skipped").isFalse();
        } finally {
            kafkaErrors.addRetryableExceptions(org.springframework.dao.DataAccessException.class);
            kafkaErrors.addNotRetryableExceptions(org.springframework.dao.DataIntegrityViolationException.class);
        }
    }

    @Test
    void aNewerSnapshotWinsAndARedeliveryOrOlderVersionChangesNothing() {
        String booking = "res-" + UUID.randomUUID();
        String customer = UUID.randomUUID().toString();
        listener.onMessage(event(booking, customer, 1, "PENDING", "NOT_ELIGIBLE", null, null));
        String approved = event(booking, customer, 2, "APPROVED", "ELIGIBLE", "2020-01-01T00:00:00Z", "Pine House");
        listener.onMessage(approved);
        listener.onMessage(approved); // broker redelivery, same messageId
        listener.onMessage(event(booking, customer, 1, "PENDING", "NOT_ELIGIBLE", null, null)); // older

        assertThat(jdbc.queryForMap("SELECT reservation_status, eligibility_status, reservation_version, provider_name "
                + "FROM review_eligibility WHERE source_booking_id = ?", booking))
                .containsEntry("reservation_status", "APPROVED").containsEntry("eligibility_status", "ELIGIBLE")
                .containsEntry("reservation_version", 2L).containsEntry("provider_name", "Pine House");
        // Rating's own check now accepts the stay: the evidence came from Booking, not a fixture.
        assertThat(eligibility.require(booking, customer, "platform-14", "p-1").reservationVersion()).isEqualTo(2);
    }

    @Test
    void otherBookingEventsAndIncompleteEvidenceAreSkipped() {
        String booking = "res-" + UUID.randomUUID();
        listener.onMessage(codec.encode(KafkaEnvelope.event("booking.status.changed", booking,
                json.createObjectNode().put("bookingId", booking))));
        ObjectNode partial = json.createObjectNode().put("bookingId", booking).put("reservationVersion", 1);
        listener.onMessage(codec.encode(KafkaEnvelope.event("booking.review.eligibility.changed", booking, partial)));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM review_eligibility WHERE source_booking_id = ?",
                Integer.class, booking)).isZero();
    }

    @Test
    void aMissingProviderNameUsesTheProviderId() {
        String booking = "res-" + UUID.randomUUID();
        listener.onMessage(event(booking, UUID.randomUUID().toString(), 1, "PENDING", "NOT_ELIGIBLE", null, null));
        assertThat(jdbc.queryForObject("SELECT provider_name FROM review_eligibility WHERE source_booking_id = ?",
                String.class, booking)).isEqualTo("p-1");
    }

    private String event(String booking, String customer, long version, String status, String eligibility,
                         String from, String providerName) {
        ObjectNode payload = json.createObjectNode().put("bookingId", booking).put("orderId", UUID.randomUUID().toString())
                .put("customerId", customer).put("platformId", "platform-14").put("providerId", "p-1")
                .put("providerName", providerName).put("reservationStatus", status)
                .put("reviewEligibilityStatus", eligibility).put("reviewEligibleFrom", from)
                .put("reservationVersion", version);
        return codec.encode(KafkaEnvelope.event("booking.review.eligibility.changed", booking, payload));
    }
}
