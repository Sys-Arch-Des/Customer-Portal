package vn.rmit.roomscanner.cp.messaging;

import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import com.fasterxml.jackson.databind.JsonNode;
import vn.rmit.roomscanner.cp.messaging.requestreply.RequestOutcome;
import vn.rmit.roomscanner.cp.messaging.requestreply.RequestReplyClient;

/** CP-only operations. HTTP status is retained for callers translating definitive domain refusals. */
public interface InternalCalls {
    int PAYMENT_WAIT_SECONDS = 5;
    KafkaOperation CONTACT = operation("identity.contact");
    KafkaOperation QUOTE = operation("booking.quote");
    KafkaOperation ORDER = operation("booking.order");
    KafkaOperation BINDING = operation("booking.binding");
    KafkaOperation CHECKOUT = operation("payment.checkout");
    KafkaOperation REFUND = operation("payment.refund");

    private static KafkaOperation operation(String name) {
        return new KafkaOperation(name, "rs.cp." + name + ".request", name + ".request",
                "rs.cp." + name + ".response", name + ".response");
    }

    record Result(int status, JsonNode body) {
        public <T> T read(EnvelopeCodec codec, Class<T> type) {
            if (status >= 400) throw new Refusal(status, body);
            return codec.convert(body, type);
        }
    }

    final class Refusal extends RuntimeException {
        public final int status;
        public final JsonNode body;
        public Refusal(int status, JsonNode body) {
            super("Internal request refused (" + status + ")");
            this.status = status;
            this.body = body;
        }
    }

    Result call(KafkaOperation operation, String key, Object payload);

    static InternalCalls kafka(RequestReplyClient client) {
        return (op, key, payload) -> {
            int seconds = op == CHECKOUT || op == REFUND ? PAYMENT_WAIT_SECONDS : 2;
            var future = client.requestOnce(op, key, payload, Result.class, Duration.ofSeconds(seconds));
            try {
                if (future.get(seconds, TimeUnit.SECONDS) instanceof RequestOutcome.Success<Result> ok
                        && ok.data() != null && ok.data().status() >= 200) return ok.data();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (ExecutionException | TimeoutException unavailable) {
                // The peer may have committed. Only its definitive result can close a payment.
            } finally {
                future.cancel(false);
            }
            throw new IllegalStateException("No definitive reply for " + op.id());
        };
    }
}
