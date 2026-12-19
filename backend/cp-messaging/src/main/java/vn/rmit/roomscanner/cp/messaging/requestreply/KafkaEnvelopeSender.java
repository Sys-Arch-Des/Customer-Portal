package vn.rmit.roomscanner.cp.messaging.requestreply;

import java.util.concurrent.CompletableFuture;

import org.springframework.kafka.core.KafkaTemplate;

import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;

/** {@link EnvelopeSender} over a String/String {@link KafkaTemplate}; the record key is the business ID. */
public final class KafkaEnvelopeSender implements EnvelopeSender {

    private final KafkaTemplate<String, String> template;
    private final EnvelopeCodec codec;

    public KafkaEnvelopeSender(KafkaTemplate<String, String> template, EnvelopeCodec codec) {
        this.template = template;
        this.codec = codec;
    }

    @Override
    public CompletableFuture<Void> send(String topic, String key, KafkaEnvelope<?> envelope) {
        return template.send(topic, key, codec.encode(envelope)).thenApply(result -> null);
    }
}
