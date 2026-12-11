package vn.rmit.roomscanner.cp.messaging;

import java.time.Instant;
import java.util.UUID;

/**
 * Kafka message envelope shared by every CP service and agreed with PP (API contract §1.3).
 *
 * <p>{@code correlationId} stays the same across intentional resends; {@code messageId} changes on each resend.
 * A reply copies the request's {@code correlationId} and {@code attempt}.
 */
public record KafkaEnvelope<T>(
        String messageId,
        String correlationId,
        String type,
        Instant timestamp,
        Integer attempt,
        T payload) {

    public static <T> KafkaEnvelope<T> request(String type, T payload) {
        return new KafkaEnvelope<>(UUID.randomUUID().toString(), UUID.randomUUID().toString(), type, Instant.now(), 1, payload);
    }

    /** Intentional resend: new messageId, same correlationId, attempt + 1. */
    public KafkaEnvelope<T> resend() {
        return new KafkaEnvelope<>(UUID.randomUUID().toString(), correlationId, type, Instant.now(), attempt + 1, payload);
    }

    public <R> KafkaEnvelope<R> reply(String replyType, R replyPayload) {
        return new KafkaEnvelope<>(UUID.randomUUID().toString(), correlationId, replyType, Instant.now(), attempt, replyPayload);
    }
}
