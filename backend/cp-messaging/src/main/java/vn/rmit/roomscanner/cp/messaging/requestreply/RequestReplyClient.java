package vn.rmit.roomscanner.cp.messaging.requestreply;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.databind.JsonNode;

import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.messaging.KafkaOperation;
import vn.rmit.roomscanner.cp.messaging.ReplyError;
import vn.rmit.roomscanner.cp.messaging.RetryPolicy;

/**
 * Sends a request on the operation's request topic and waits for the reply that carries the same correlationId
 * (INT-U01–U03, decision D1).
 *
 * <ul>
 *   <li>The first send is followed by up to {@link RetryPolicy#maxResends()} resends, one per reply timeout.</li>
 *   <li>A resend keeps the correlationId, the record key and the payload (so the business ID is unchanged), and
 *       gets a new messageId and attempt + 1.</li>
 *   <li>The first reply for any attempt settles the request; later duplicates are ignored.</li>
 *   <li>If no attempt is answered, the outcome is {@link RequestOutcome.Unknown}, never a rejection.</li>
 * </ul>
 *
 * <p>Replies reach this client only if the service lists the operation's reply topic in
 * {@code cp.messaging.reply-topics}.
 */
public final class RequestReplyClient implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(RequestReplyClient.class);

    private final EnvelopeSender sender;
    private final ReplyCorrelator correlator;
    private final EnvelopeCodec codec;
    private final RetryPolicy policy;
    private final ScheduledExecutorService timer;

    public RequestReplyClient(EnvelopeSender sender, ReplyCorrelator correlator, EnvelopeCodec codec,
                              RetryPolicy policy) {
        this.sender = sender;
        this.correlator = correlator;
        this.codec = codec;
        this.policy = policy;
        this.timer = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "cp-messaging-reply-timer");
            thread.setDaemon(true);
            return thread;
        });
    }

    public RetryPolicy policy() {
        return policy;
    }

    /**
     * Starts a new logical request with a fresh correlationId.
     *
     * @param key           Kafka record key: the business ID (orderId, quoteId, providerId ...) so that every
     *                      attempt lands on the same partition
     * @param payload       request payload, serialised as JSON
     * @param replyDataType type of the reply's {@code data} object
     */
    public <T> CompletableFuture<RequestOutcome<T>> request(KafkaOperation operation, String key, Object payload,
                                                            Class<T> replyDataType) {
        return request(operation, key, payload, replyDataType, UUID.randomUUID().toString());
    }

    /**
     * Starts or resumes a logical request under a known correlationId, for example when a reconciliation job
     * resends a PP-04 whose earlier attempts were lost in a restart.
     */
    public <T> CompletableFuture<RequestOutcome<T>> request(KafkaOperation operation, String key, Object payload,
                                                            Class<T> replyDataType, String correlationId) {
        Objects.requireNonNull(operation, "operation");
        Objects.requireNonNull(key, "key (business ID)");
        Objects.requireNonNull(payload, "payload");
        Objects.requireNonNull(replyDataType, "replyDataType");
        Objects.requireNonNull(correlationId, "correlationId");

        KafkaEnvelope<JsonNode> first = KafkaEnvelope.request(operation.requestType(), correlationId,
                codec.toTree(payload));
        CompletableFuture<KafkaEnvelope<JsonNode>> reply = correlator.register(correlationId);
        CompletableFuture<RequestOutcome<T>> outcome = new CompletableFuture<>();
        AtomicInteger attemptsSent = new AtomicInteger();

        reply.thenAccept(envelope -> {
            try {
                outcome.complete(toOutcome(envelope, attemptsSent.get(), replyDataType));
            } catch (RuntimeException e) {
                outcome.completeExceptionally(e);
            }
        });
        publish(operation, key, first, reply, outcome, attemptsSent);
        return outcome;
    }

    private <T> void publish(KafkaOperation operation, String key, KafkaEnvelope<JsonNode> envelope,
                             CompletableFuture<KafkaEnvelope<JsonNode>> reply,
                             CompletableFuture<RequestOutcome<T>> outcome, AtomicInteger attemptsSent) {
        if (reply.isDone()) {
            return;
        }
        attemptsSent.set(envelope.attempt());
        try {
            sender.send(operation.requestTopic(), key, envelope).whenComplete((ignored, failure) -> {
                if (failure != null) {
                    log.warn("{} attempt {} (correlationId {}) was not acknowledged: {}", operation.id(),
                            envelope.attempt(), envelope.correlationId(), failure.toString());
                }
            });
        } catch (RuntimeException e) {
            // Treated like a lost message: the timer below still drives the next resend or UNKNOWN.
            log.warn("{} attempt {} (correlationId {}) could not be sent: {}", operation.id(), envelope.attempt(),
                    envelope.correlationId(), e.toString());
        }
        timer.schedule(() -> onTimeout(operation, key, envelope, reply, outcome, attemptsSent),
                policy.replyTimeout().toMillis(), TimeUnit.MILLISECONDS);
    }

    private <T> void onTimeout(KafkaOperation operation, String key, KafkaEnvelope<JsonNode> envelope,
                               CompletableFuture<KafkaEnvelope<JsonNode>> reply,
                               CompletableFuture<RequestOutcome<T>> outcome, AtomicInteger attemptsSent) {
        if (reply.isDone()) {
            return;
        }
        if (policy.canResend(envelope.attempt())) {
            log.info("{} attempt {} timed out after {} ms; resending (correlationId {})", operation.id(),
                    envelope.attempt(), policy.replyTimeout().toMillis(), envelope.correlationId());
            publish(operation, key, envelope.resend(), reply, outcome, attemptsSent);
            return;
        }
        correlator.forget(envelope.correlationId());
        log.warn("{} got no reply after {} attempts; outcome UNKNOWN, reconcile (correlationId {})", operation.id(),
                envelope.attempt(), envelope.correlationId());
        outcome.complete(new RequestOutcome.Unknown<>(envelope.correlationId(), envelope.attempt()));
    }

    private <T> RequestOutcome<T> toOutcome(KafkaEnvelope<JsonNode> reply, int attemptsSent, Class<T> dataType) {
        int repliedAttempt = reply.attempt() == null ? attemptsSent : reply.attempt();
        JsonNode payload = reply.payload();
        if (payload.hasNonNull("error")) {
            ReplyError error = codec.convert(payload.get("error"), ReplyError.class);
            return new RequestOutcome.ErrorReply<>(reply.correlationId(), attemptsSent, repliedAttempt, error);
        }
        JsonNode data = payload.get("data");
        T value = data == null || data.isNull() ? null : codec.convert(data, dataType);
        return new RequestOutcome.Success<>(reply.correlationId(), attemptsSent, repliedAttempt, value);
    }

    @Override
    public void close() {
        timer.shutdownNow();
    }
}
