package vn.rmit.roomscanner.cp.messaging.requestreply;

import java.util.concurrent.CompletableFuture;

import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;

/** Publishes one envelope. The returned future completes when the broker acknowledges the write. */
@FunctionalInterface
public interface EnvelopeSender {

    CompletableFuture<Void> send(String topic, String key, KafkaEnvelope<?> envelope);
}
