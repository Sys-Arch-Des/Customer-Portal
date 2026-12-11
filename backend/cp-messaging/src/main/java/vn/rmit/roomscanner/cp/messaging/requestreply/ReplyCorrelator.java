package vn.rmit.roomscanner.cp.messaging.requestreply;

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
 * Matches replies to outstanding requests by correlationId. The first reply for any attempt settles the request;
 * later duplicates and replies for unknown correlationIds are ignored (decision D1).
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

    void forget(String correlationId) {
        outstanding.remove(correlationId);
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
