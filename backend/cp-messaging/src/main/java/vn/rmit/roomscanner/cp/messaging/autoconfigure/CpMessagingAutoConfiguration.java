package vn.rmit.roomscanner.cp.messaging.autoconfigure;

import java.util.UUID;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.core.KafkaTemplate;

import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.RetryPolicy;
import vn.rmit.roomscanner.cp.messaging.requestreply.EnvelopeSender;
import vn.rmit.roomscanner.cp.messaging.requestreply.KafkaEnvelopeSender;
import vn.rmit.roomscanner.cp.messaging.requestreply.ReplyCorrelator;
import vn.rmit.roomscanner.cp.messaging.requestreply.ReplyListener;
import vn.rmit.roomscanner.cp.messaging.requestreply.RequestReplyClient;

/** Request/reply beans for every service that has spring-kafka (all CP services). */
@AutoConfiguration(after = KafkaAutoConfiguration.class)
@ConditionalOnClass(KafkaTemplate.class)
@ConditionalOnBean(KafkaProperties.class)
@EnableConfigurationProperties(CpMessagingProperties.class)
public class CpMessagingAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    CpKafkaClients cpKafkaClients(KafkaProperties kafka, ObjectProvider<SslBundles> sslBundles,
                                  CpMessagingProperties properties) {
        return new CpKafkaClients(kafka, sslBundles.getIfAvailable(), properties.getProducerMaxBlock());
    }

    @Bean
    @ConditionalOnMissingBean
    EnvelopeCodec envelopeCodec() {
        return new EnvelopeCodec();
    }

    @Bean
    @ConditionalOnMissingBean
    EnvelopeSender envelopeSender(CpKafkaClients kafka, EnvelopeCodec codec) {
        return new KafkaEnvelopeSender(kafka.template(), codec);
    }

    @Bean
    @ConditionalOnMissingBean
    ReplyCorrelator replyCorrelator(EnvelopeCodec codec) {
        return new ReplyCorrelator(codec);
    }

    @Bean
    @ConditionalOnMissingBean
    RequestReplyClient requestReplyClient(EnvelopeSender sender, ReplyCorrelator correlator, EnvelopeCodec codec,
                                          CpMessagingProperties properties, ReplyListener replyListener) {
        RetryPolicy policy = new RetryPolicy(properties.getRetry().getMaxResends(),
                properties.getRetry().getReplyTimeout());
        return new RequestReplyClient(sender, correlator, codec, policy, replyListener.ready(),
                properties.getRetry().getReadyTimeout());
    }

    @Bean
    @ConditionalOnMissingBean
    vn.rmit.roomscanner.cp.messaging.InternalCalls internalCalls(RequestReplyClient client) {
        return vn.rmit.roomscanner.cp.messaging.InternalCalls.kafka(client);
    }

    @Bean
    vn.rmit.roomscanner.cp.messaging.InternalResponder internalResponder(EnvelopeCodec codec, EnvelopeSender sender) {
        return new vn.rmit.roomscanner.cp.messaging.InternalResponder(codec, sender);
    }

    @Bean
    @ConditionalOnMissingBean
    ReplyListener cpReplyListener(CpKafkaClients kafka, ReplyCorrelator correlator, CpMessagingProperties properties,
                                  @Value("${spring.application.name:cp-service}") String applicationName,
                                  @Value("${INSTANCE:}") String instance) {
        String groupId = properties.getReplyConsumerGroup();
        if (groupId == null) {
            // One group per instance: stable when INSTANCE is set (Compose/Eureka instance number), random otherwise.
            groupId = applicationName + ".replies." + (instance.isBlank() ? UUID.randomUUID() : instance);
        }
        return new ReplyListener(kafka.consumerFactory(), properties.getReplyTopics(), groupId, correlator);
    }
}
