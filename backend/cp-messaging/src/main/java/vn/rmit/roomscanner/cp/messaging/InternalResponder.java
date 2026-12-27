package vn.rmit.roomscanner.cp.messaging;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.databind.JsonNode;
import vn.rmit.roomscanner.cp.messaging.requestreply.EnvelopeSender;

/** Read-only or idempotent handlers only. A failed reply send may be skipped by the listener error handler.
 * Callers recover with the same business key. */
public record InternalResponder(EnvelopeCodec codec, EnvelopeSender sender) {
    private static final Logger log = LoggerFactory.getLogger(InternalResponder.class);

    public InternalCalls.Result ok(Object value) {
        return new InternalCalls.Result(200, codec.toTree(value));
    }

    public InternalCalls.Result error(int status, String code, String message) {
        return new InternalCalls.Result(status, codec.toTree(Map.of("error", Map.of("code", code, "message", message))));
    }

    public void handle(String raw, KafkaOperation op, Function<JsonNode, InternalCalls.Result> action) {
        KafkaEnvelope<JsonNode> request;
        try {
            request = codec.decode(raw);
        } catch (EnvelopeCodec.InvalidEnvelopeException malformed) {
            return;
        }
        handle(request, op, action);
    }

    public void handle(KafkaEnvelope<JsonNode> request, KafkaOperation op, Function<JsonNode, InternalCalls.Result> action) {
        if (!op.requestType().equals(request.type())) return;
        if (op == InternalCalls.CHECKOUT) {
            Duration age = Duration.between(request.timestamp(), Instant.now());
            if (age.getSeconds() >= InternalCalls.PAYMENT_WAIT_SECONDS) {
                log.warn("Skipping expired checkout (correlationId {}, ageMs {})",
                        request.correlationId(), age.toMillis());
                return;
            }
        }
        InternalCalls.Result result;
        try {
            result = action.apply(request.payload());
        } catch (RuntimeException unavailable) {
            // Parser and gateway exception messages can include contact data or checkout URLs.
            var diagnostic = new RuntimeException(unavailable.getClass().getName());
            diagnostic.setStackTrace(unavailable.getStackTrace());
            log.error("Internal {} failed (correlationId {})", op.id(), request.correlationId(), diagnostic);
            result = error(503, "TEMPORARILY_UNAVAILABLE", "Please retry this request.");
        }
        sender.send(op.replyTopic(), request.correlationId(),
                request.reply(op.replyType(), ReplyPayload.ok(result))).join();
    }
}
