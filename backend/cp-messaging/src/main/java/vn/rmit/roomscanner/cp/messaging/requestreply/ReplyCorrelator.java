package vn.rmit.roomscanner.cp.messaging.requestreply;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.databind.JsonNode;

import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec.InvalidEnvelopeException;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;

/**
 * Matches replies to outstanding requests by correlationId. The first valid reply for any attempt settles the
 * request; later duplicates and replies for unknown correlationIds are ignored (decision D1).
 *
 * <p>Whoever removes the entry from the map decides the outcome: the reply listener (a reply) or the client's
 * final timeout (UNKNOWN). That removal is atomic, so a reply racing the last timeout is never lost.
 */
public final class ReplyCorrelator {

    private static final Logger log = LoggerFactory.getLogger(ReplyCorrelator.class);

    private final ConcurrentMap<String, CompletableFuture<KafkaEnvelope<JsonNode>>> outstanding =
            new ConcurrentHashMap<>();
    private final EnvelopeCodec codec;

    public ReplyCorrelator(EnvelopeCodec codec) {
        this.codec = codec;
    }

    CompletableFuture<KafkaEnvelope<JsonNode>> register(String correlationId) {
        CompletableFuture<KafkaEnvelope<JsonNode>> reply = new CompletableFuture<>();
        if (outstanding.putIfAbsent(correlationId, reply) != null) {
            throw new IllegalStateException("A request with correlationId " + correlationId + " is already outstanding");
        }
        return reply;
    }

    /**
     * Stops waiting for this request.
     *
     * @return {@code true} if the caller removed the entry and may settle the request itself; {@code false} if a
     *         reply already claimed it
     */
    boolean forget(String correlationId, CompletableFuture<KafkaEnvelope<JsonNode>> reply) {
        return outstanding.remove(correlationId, reply);
    }

    /** Removes and returns every outstanding request, e.g. on shutdown. */
    List<CompletableFuture<KafkaEnvelope<JsonNode>>> drain() {
        List<CompletableFuture<KafkaEnvelope<JsonNode>>> drained = new ArrayList<>();
        outstanding.keySet().forEach(id -> {
            CompletableFuture<KafkaEnvelope<JsonNode>> reply = outstanding.remove(id);
            if (reply != null) {
                drained.add(reply);
            }
        });
        return drained;
    }

    /**
     * Handles one record from a reply topic.
     *
     * @return {@code true} if the reply settled an outstanding request
     */
    public boolean onReply(String json) {
        KafkaEnvelope<JsonNode> reply;
        try {
            reply = codec.decode(json);
        } catch (InvalidEnvelopeException e) {
            log.warn("Ignoring malformed reply: {}", e.getMessage());
            return false;
        }
        boolean hasData = reply.payload().has("data");
        boolean hasError = reply.payload().hasNonNull("error");
        if (hasData == hasError) {
            // Not a definitive answer: keep waiting, so a resend can still get a valid reply.
            log.warn("Ignoring reply {} for correlationId {}: payload must carry exactly one of data or error",
                    reply.messageId(), reply.correlationId());
            return false;
        }
        CompletableFuture<KafkaEnvelope<JsonNode>> waiting = outstanding.remove(reply.correlationId());
        if (waiting == null) {
            log.debug("Ignoring reply {} ({}) for correlationId {}: no outstanding request here",
                    reply.messageId(), reply.type(), reply.correlationId());
            return false;
        }
        return waiting.complete(reply);
    }

    public int outstandingRequests() {
        return outstanding.size();
    }
}
