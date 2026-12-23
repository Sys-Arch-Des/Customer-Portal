package vn.rmit.roomscanner.cp.rating.messaging;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.databind.JsonNode;

import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.messaging.inbox.InboxDeduplicator;

/**
 * Booking's verified review evidence (M2-30, CP contract §8.11: "supplies the verified projection to CP Rating over
 * Kafka"). Booking publishes {@code booking.review.eligibility.changed} on {@code rs.cp.booking.events} for every
 * CP-01 snapshot it applied; this stores it in {@code review_eligibility}, newer {@code reservationVersion} wins.
 * Other events on the topic (for example {@code booking.status.changed}) are skipped.
 */
@Component
public class ReviewEligibilityListener {

    static final String TOPIC = "rs.cp.booking.events";
    static final String TYPE = "booking.review.eligibility.changed";
    static final String CONSUMER = "rating-service.review-eligibility";
    private static final Logger log = LoggerFactory.getLogger(ReviewEligibilityListener.class);

    /** Payload of {@code booking.review.eligibility.changed}. */
    public record Evidence(String bookingId, String customerId, String platformId, String providerId,
                           String providerName, String reservationStatus, String reviewEligibilityStatus,
                           Instant reviewEligibleFrom, Long reservationVersion) {

        boolean complete() {
            return present(bookingId) && present(customerId) && present(platformId) && present(providerId)
                    && present(reservationStatus) && present(reviewEligibilityStatus) && reservationVersion != null
                    && reservationVersion > 0;
        }

        private static boolean present(String value) {
            return value != null && !value.isBlank() && value.length() <= 200;
        }
    }

    private final EnvelopeCodec codec;
    private final InboxDeduplicator inbox;
    private final JdbcClient directory;
    private final TransactionTemplate transaction;

    public ReviewEligibilityListener(EnvelopeCodec codec, InboxDeduplicator inbox, JdbcClient directory,
                                     TransactionTemplate transaction) {
        this.codec = codec;
        this.inbox = inbox;
        this.directory = directory;
        this.transaction = transaction;
    }

    @KafkaListener(id = "rating-review-eligibility", topics = TOPIC, groupId = "${spring.kafka.consumer.group-id}",
            autoStartup = "${cp.rating.eligibility-listener.enabled:true}")
    public void onMessage(String json) {
        KafkaEnvelope<JsonNode> envelope;
        Evidence evidence;
        try {
            envelope = codec.decode(json);
            if (!TYPE.equals(envelope.type())) {
                return;
            }
            evidence = codec.convert(envelope.payload(), Evidence.class);
        } catch (RuntimeException unreadable) {
            log.warn("Skipped an unreadable message on {}: {}", TOPIC, unreadable.getMessage());
            return;
        }
        if (!evidence.complete()) {
            log.warn("Skipped {} {}: a required field is missing or too long", TYPE, envelope.messageId());
            return;
        }
        transaction.executeWithoutResult(status -> inbox.processOnce(CONSUMER, envelope, () -> store(evidence)));
    }

    /** Upserts the stay; an older or equal version changes nothing. */
    void store(Evidence evidence) {
        // provider_name is NOT NULL: PP sends no name yet (D26), so the provider ID stands in until it does.
        String providerName = evidence.providerName() == null || evidence.providerName().isBlank()
                ? evidence.providerId() : evidence.providerName();
        directory.sql("""
                INSERT INTO review_eligibility (source_booking_id, customer_id, platform_id, provider_id, provider_name,
                    reservation_status, eligibility_status, review_eligible_from, reservation_version)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (source_booking_id) DO UPDATE SET customer_id = EXCLUDED.customer_id,
                    platform_id = EXCLUDED.platform_id, provider_id = EXCLUDED.provider_id,
                    provider_name = EXCLUDED.provider_name, reservation_status = EXCLUDED.reservation_status,
                    eligibility_status = EXCLUDED.eligibility_status,
                    review_eligible_from = EXCLUDED.review_eligible_from,
                    reservation_version = EXCLUDED.reservation_version
                WHERE review_eligibility.reservation_version < EXCLUDED.reservation_version
                """).params(evidence.bookingId(), evidence.customerId(), evidence.platformId(), evidence.providerId(),
                        providerName, evidence.reservationStatus(), evidence.reviewEligibilityStatus(),
                        evidence.reviewEligibleFrom() == null ? null
                                : OffsetDateTime.ofInstant(evidence.reviewEligibleFrom(), ZoneOffset.UTC),
                        evidence.reservationVersion())
                .update();
    }
}
