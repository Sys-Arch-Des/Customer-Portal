package vn.rmit.roomscanner.cp.messaging;

import java.util.Map;
import java.util.function.Function;
import com.fasterxml.jackson.databind.JsonNode;
import vn.rmit.roomscanner.cp.messaging.requestreply.EnvelopeSender;

/** Read-only or idempotent handlers only. A failed reply publication must not acknowledge the request. */
public record InternalResponder(EnvelopeCodec codec, EnvelopeSender sender) {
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
        if (!op.requestType().equals(request.type())) return;
        InternalCalls.Result result;
        try {
            result = action.apply(request.payload());
        } catch (RuntimeException unavailable) {
            result = error(503, "TEMPORARILY_UNAVAILABLE", "Please retry this request.");
        }
        sender.send(op.replyTopic(), request.correlationId(),
                request.reply(op.replyType(), ReplyPayload.ok(result))).join();
    }
}
