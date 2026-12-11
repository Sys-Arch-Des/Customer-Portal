package vn.rmit.roomscanner.cp.messaging.requestreply;

import java.util.List;
import java.util.Properties;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.springframework.context.SmartLifecycle;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.KafkaMessageListenerContainer;
import org.springframework.kafka.listener.MessageListener;

/**
 * Consumes the service's reply topics and hands every record to the {@link ReplyCorrelator}.
 *
 * <p>Each service instance uses its own consumer group and starts at the latest offset, so every instance sees
 * every reply and keeps only the ones it is waiting for. A reply that arrives while no instance waits for it is
 * dropped; the request then ends as UNKNOWN and is reconciled.
 */
public final class ReplyListener implements SmartLifecycle {

    private final KafkaMessageListenerContainer<String, String> container;

    public ReplyListener(ConsumerFactory<String, String> consumerFactory, List<String> replyTopics, String groupId,
                         ReplyCorrelator correlator) {
        if (replyTopics.isEmpty()) {
            this.container = null;
            return;
        }
        ContainerProperties properties = new ContainerProperties(replyTopics.toArray(String[]::new));
        properties.setGroupId(groupId);
        Properties overrides = new Properties();
        overrides.setProperty(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "latest");
        properties.setKafkaConsumerProperties(overrides);
        properties.setMessageListener((MessageListener<String, String>) record -> correlator.onReply(record.value()));
        this.container = new KafkaMessageListenerContainer<>(consumerFactory, properties);
        this.container.setBeanName("cpReplyListener");
    }

    /** Whether the consumer has been assigned its partitions; replies published before that are not seen. */
    public boolean isAssigned() {
        return container != null && container.getAssignedPartitions() != null
                && !container.getAssignedPartitions().isEmpty();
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
