package vn.rmit.roomscanner.cp.messaging;

import java.time.Instant;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Kafka message envelope shared by every CP service and agreed with PP (API contract §1.3).
 *
 * <p>{@code correlationId} identifies one logical request and stays the same across intentional resends;
 * {@code messageId} changes on each resend, while broker redelivery keeps the original. A reply copies the
 * request's {@code correlationId} and {@code attempt}. {@code attempt} is omitted on events that do not use it.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record KafkaEnvelope<T>(
        String messageId,
        String correlationId,
        String type,
        Instant timestamp,
        Integer attempt,
        T payload) {

    /** First attempt of a new logical request, with a fresh correlationId. */
    public static <T> KafkaEnvelope<T> request(String type, T payload) {
        return request(type, newId(), payload);
    }

    /** First attempt of a request under a known correlationId, e.g. when resuming a request after a restart. */
    public static <T> KafkaEnvelope<T> request(String type, String correlationId, T payload) {
        return new KafkaEnvelope<>(newId(), correlationId, type, Instant.now(), 1, payload);
    }

    /** One-way event (CP-01, CP-05): no attempt, correlationId links it to the command it reports on. */
    public static <T> KafkaEnvelope<T> event(String type, String correlationId, T payload) {
        return new KafkaEnvelope<>(newId(), correlationId, type, Instant.now(), null, payload);
    }

    /** Intentional resend: new messageId, same correlationId and payload, attempt + 1. */
    public KafkaEnvelope<T> resend() {
        return new KafkaEnvelope<>(newId(), correlationId, type, Instant.now(), attemptOrFirst() + 1, payload);
    }

    /** Reply to this request: copies correlationId and attempt. */
    public <R> KafkaEnvelope<R> reply(String replyType, R replyPayload) {
        return new KafkaEnvelope<>(newId(), correlationId, replyType, Instant.now(), attempt, replyPayload);
    }

    int attemptOrFirst() {
        return attempt == null ? 1 : attempt;
    }

    private static String newId() {
        return UUID.randomUUID().toString();
    }
}
