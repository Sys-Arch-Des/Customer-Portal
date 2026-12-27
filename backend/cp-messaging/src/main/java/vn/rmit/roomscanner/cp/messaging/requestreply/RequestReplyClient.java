package vn.rmit.roomscanner.cp.messaging.requestreply;

import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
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
 * Sends a request on the operation's request topic and waits for a reply matching both the correlationId
 * and the operation's reply type (INT-U01–U03, decision D1).
 *
 * <ul>
 *   <li>The first send is followed by up to {@link RetryPolicy#maxResends()} resends, one per reply timeout.</li>
 *   <li>A resend keeps the correlationId, the record key and the payload (so the business ID is unchanged), and
 *       gets a new messageId and attempt + 1.</li>
 *   <li>The first reply for any attempt settles the request; later duplicates are ignored.</li>
 *   <li>If no attempt is answered, the outcome is {@link RequestOutcome.Unknown}, never a rejection. The same
 *       happens to requests still waiting when the client shuts down.</li>
 * </ul>
 *
 * <p>Startup: the first send of a request waits until the reply listener is assigned and positioned
 * ({@link ReplyListener#ready()}), at most {@code readyTimeout}. Otherwise a fast reply could be published before
 * the listener reads the topic and the request would end as UNKNOWN for no reason.
 *
 * <p>Threads: sends and the completion of the returned future run on virtual threads, so a slow broker, or a
 * caller that does blocking work in a continuation, never delays the reply timer or the reply listener.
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
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private final CompletableFuture<?> replyListenerReady;
    private final Duration readyTimeout;
    private volatile boolean closed;

    /** Client whose replies are already being read (tests, or a listener started elsewhere). */
    public RequestReplyClient(EnvelopeSender sender, ReplyCorrelator correlator, EnvelopeCodec codec,
                              RetryPolicy policy) {
        this(sender, correlator, codec, policy, CompletableFuture.completedFuture(null), Duration.ZERO);
    }

    /**
     * @param replyListenerReady completes when the reply listener reads new replies ({@link ReplyListener#ready()})
     * @param readyTimeout       longest a first send waits for it; after that it is sent anyway, with a warning
     */
    public RequestReplyClient(EnvelopeSender sender, ReplyCorrelator correlator, EnvelopeCodec codec,
                              RetryPolicy policy, CompletableFuture<?> replyListenerReady, Duration readyTimeout) {
        this.sender = sender;
        this.correlator = correlator;
        this.codec = codec;
        this.policy = policy;
        this.replyListenerReady = Objects.requireNonNull(replyListenerReady, "replyListenerReady");
        this.readyTimeout = Objects.requireNonNull(readyTimeout, "readyTimeout");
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
     *
     * @throws IllegalStateException if the client is shutting down
     */
    public <T> CompletableFuture<RequestOutcome<T>> request(KafkaOperation operation, String key, Object payload,
                                                            Class<T> replyDataType, String correlationId) {
        return request(operation, key, payload, replyDataType, correlationId, policy);
    }

    /** Internal callers own recovery after their deadline. Do not resend at that deadline. */
    public <T> CompletableFuture<RequestOutcome<T>> requestOnce(KafkaOperation operation, String key, Object payload,
                                                                Class<T> replyDataType, Duration timeout) {
        return request(operation, key, payload, replyDataType, UUID.randomUUID().toString(), new RetryPolicy(0, timeout));
    }

    private <T> CompletableFuture<RequestOutcome<T>> request(KafkaOperation operation, String key, Object payload,
                                                             Class<T> replyDataType, String correlationId,
                                                             RetryPolicy retry) {
        Objects.requireNonNull(operation, "operation");
        Objects.requireNonNull(key, "key (business ID)");
        Objects.requireNonNull(payload, "payload");
        Objects.requireNonNull(replyDataType, "replyDataType");
        Objects.requireNonNull(correlationId, "correlationId");
        if (closed) {
            throw new IllegalStateException("RequestReplyClient is shut down; " + operation.id() + " not sent");
        }

        KafkaEnvelope<JsonNode> first = KafkaEnvelope.request(operation.requestType(), correlationId,
                codec.toTree(payload));
        Attempt<T> request = new Attempt<>(operation, key, retry, correlator.register(correlationId, operation.replyType()));
        request.outcome.whenComplete((value, failure) -> {
            if (request.outcome.isCancelled() && correlator.forget(correlationId, request.reply)) {
                request.reply.cancel(false);
            }
        });
        request.reply.whenComplete((envelope, failure) -> {
            if (failure != null) {
                request.settle(new RequestOutcome.Unknown<>(correlationId, request.attemptsSent.get()));
                return;
            }
            try {
                request.settle(toOutcome(envelope, request.attemptsSent.get(), replyDataType));
            } catch (RuntimeException e) {
                request.fail(e);
            }
        });
        afterReplyListenerReady(operation, () -> publish(request, first));
        return request.outcome;
    }

    /** Runs {@code send} once the reply listener is ready, or after {@code readyTimeout} at the latest. */
    private void afterReplyListenerReady(KafkaOperation operation, Runnable send) {
        if (replyListenerReady.isDone()) {
            send.run();
            return;
        }
        CompletableFuture<Void> gate = new CompletableFuture<>();
        replyListenerReady.whenComplete((ok, error) -> gate.complete(null));
        try {
            timer.schedule(() -> {
                if (gate.complete(null)) {
                    log.warn("{} sent before the reply listener was ready (waited {} ms); a fast reply may be missed",
                            operation.id(), readyTimeout.toMillis());
                }
            }, readyTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) {
            gate.complete(null); // shutting down: publish() settles the request as UNKNOWN
        }
        gate.thenRun(send);
    }

    private <T> void publish(Attempt<T> request, KafkaEnvelope<JsonNode> envelope) {
        if (request.reply.isDone()) {
            return;
        }
        request.attemptsSent.set(envelope.attempt());
        try {
            workers.execute(() -> send(request.operation, request.key, envelope));
            timer.schedule(() -> onTimeout(request, envelope), request.retry.replyTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) {
            // Shutting down: close() settles every outstanding request as UNKNOWN.
            if (correlator.forget(envelope.correlationId(), request.reply)) {
                request.settle(new RequestOutcome.Unknown<>(envelope.correlationId(), envelope.attempt()));
            }
        }
    }

    private void send(KafkaOperation operation, String key, KafkaEnvelope<JsonNode> envelope) {
        try {
            sender.send(operation.requestTopic(), key, envelope).whenComplete((ignored, failure) -> {
                if (failure != null) {
                    log.warn("{} attempt {} (correlationId {}) was not acknowledged: {}", operation.id(),
                            envelope.attempt(), envelope.correlationId(), failure.toString());
                }
            });
        } catch (RuntimeException e) {
            // Treated like a lost message: the timer still drives the next resend or UNKNOWN.
            log.warn("{} attempt {} (correlationId {}) could not be sent: {}", operation.id(), envelope.attempt(),
                    envelope.correlationId(), e.toString());
        }
    }

    private <T> void onTimeout(Attempt<T> request, KafkaEnvelope<JsonNode> envelope) {
        if (request.reply.isDone()) {
            return;
        }
        if (request.retry.canResend(envelope.attempt())) {
            log.info("{} attempt {} timed out after {} ms; resending (correlationId {})", request.operation.id(),
                    envelope.attempt(), request.retry.replyTimeout().toMillis(), envelope.correlationId());
            publish(request, envelope.resend());
            return;
        }
        if (!correlator.forget(envelope.correlationId(), request.reply)) {
            return; // a reply claimed the request just now and settles it
        }
        log.warn("{} got no reply after {} attempts; outcome UNKNOWN, reconcile (correlationId {})",
                request.operation.id(), envelope.attempt(), envelope.correlationId());
        request.settle(new RequestOutcome.Unknown<>(envelope.correlationId(), envelope.attempt()));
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

    /** Stops sending and settles every request still waiting as UNKNOWN, so no caller blocks forever. */
    @Override
    public void close() {
        closed = true;
        timer.shutdownNow();
        for (CompletableFuture<KafkaEnvelope<JsonNode>> reply : correlator.drain()) {
            reply.completeExceptionally(new IllegalStateException("RequestReplyClient shut down"));
        }
        workers.shutdown();
    }

    /** State of one logical request across its attempts. */
    private final class Attempt<T> {
        final KafkaOperation operation;
        final String key;
        final RetryPolicy retry;
        final CompletableFuture<KafkaEnvelope<JsonNode>> reply;
        final CompletableFuture<RequestOutcome<T>> outcome = new CompletableFuture<>();
        final AtomicInteger attemptsSent = new AtomicInteger();

        Attempt(KafkaOperation operation, String key, RetryPolicy retry, CompletableFuture<KafkaEnvelope<JsonNode>> reply) {
            this.operation = operation;
            this.key = key;
            this.retry = retry;
            this.reply = reply;
        }

        /** Completes the caller's future off the timer and listener threads. */
        void settle(RequestOutcome<T> result) {
            try {
                workers.execute(() -> outcome.complete(result));
            } catch (RejectedExecutionException e) {
                outcome.complete(result);
            }
        }

        void fail(Throwable error) {
            try {
                workers.execute(() -> outcome.completeExceptionally(error));
            } catch (RejectedExecutionException e) {
                outcome.completeExceptionally(error);
            }
        }
    }
}
