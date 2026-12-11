package vn.rmit.roomscanner.cp.messaging.requestreply;

import java.util.Collection;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.listener.ConsumerAwareRebalanceListener;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.KafkaMessageListenerContainer;
import org.springframework.kafka.listener.MessageListener;

/**
 * Consumes the service's reply topics and hands every record to the {@link ReplyCorrelator}.
 *
 * <p>Each service instance uses its own consumer group and starts at the latest offset, so every instance sees
 * every reply and keeps only the ones it is waiting for. A reply that arrives while no instance waits for it is
 * dropped; the request then ends as UNKNOWN and is reconciled.
 *
 * <p>{@link #ready()} completes once partitions are assigned <em>and</em> the consumer has fixed its position on
 * each of them. Only replies published after that point are guaranteed to be read, so {@link RequestReplyClient}
 * holds back its first send until then.
 */
public final class ReplyListener implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(ReplyListener.class);

    private final KafkaMessageListenerContainer<String, String> container;
    private final CompletableFuture<Void> ready = new CompletableFuture<>();

    public ReplyListener(ConsumerFactory<String, String> consumerFactory, List<String> replyTopics, String groupId,
                         ReplyCorrelator correlator) {
        if (replyTopics.isEmpty()) {
            this.container = null;
            this.ready.complete(null); // no replies expected, nothing to wait for
            return;
        }
        ContainerProperties properties = new ContainerProperties(replyTopics.toArray(String[]::new));
        properties.setGroupId(groupId);
        Properties overrides = new Properties();
        overrides.setProperty(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "latest");
        properties.setKafkaConsumerProperties(overrides);
        properties.setMessageListener((MessageListener<String, String>) record -> correlator.onReply(record.value()));
        properties.setConsumerRebalanceListener(new ConsumerAwareRebalanceListener() {
            @Override
            public void onPartitionsAssigned(Consumer<?, ?> consumer, Collection<TopicPartition> partitions) {
                if (partitions.isEmpty()) {
                    return; // e.g. the reply topic does not exist yet
                }
                // position() resolves "latest" now; without it the offset is fixed lazily on the first poll, and a
                // reply published in between would be skipped.
                partitions.forEach(consumer::position);
                if (ready.complete(null)) {
                    log.info("Reply listener ready on {} ({} partitions, group {})", replyTopics, partitions.size(),
                            groupId);
                }
            }
        });
        this.container = new KafkaMessageListenerContainer<>(consumerFactory, properties);
        this.container.setBeanName("cpReplyListener");
    }

    /** Completes when replies published from now on will be read. Never completes exceptionally. */
    public CompletableFuture<Void> ready() {
        return ready;
    }

    /** Whether the consumer is assigned and positioned; see {@link #ready()}. */
    public boolean isAssigned() {
        return ready.isDone();
    }

    @Override
    public void start() {
        if (container != null) {
            container.start();
        }
    }

    @Override
    public void stop() {
        if (container != null) {
            container.stop();
        }
    }

    @Override
    public boolean isRunning() {
        return container != null && container.isRunning();
    }
}
