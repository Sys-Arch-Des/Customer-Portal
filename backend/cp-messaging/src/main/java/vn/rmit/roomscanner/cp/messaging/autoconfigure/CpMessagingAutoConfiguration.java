package vn.rmit.roomscanner.cp.messaging.autoconfigure;

import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.core.ConsumerFactory;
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
@ConditionalOnBean(KafkaTemplate.class)
@EnableConfigurationProperties(CpMessagingProperties.class)
public class CpMessagingAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    EnvelopeCodec envelopeCodec() {
        return new EnvelopeCodec();
    }

    @Bean
    @ConditionalOnMissingBean
    EnvelopeSender envelopeSender(KafkaTemplate<String, String> kafkaTemplate, EnvelopeCodec codec) {
        return new KafkaEnvelopeSender(kafkaTemplate, codec);
    }

    @Bean
    @ConditionalOnMissingBean
    ReplyCorrelator replyCorrelator(EnvelopeCodec codec) {
        return new ReplyCorrelator(codec);
    }

    @Bean
    @ConditionalOnMissingBean
    RequestReplyClient requestReplyClient(EnvelopeSender sender, ReplyCorrelator correlator, EnvelopeCodec codec,
                                          CpMessagingProperties properties) {
        RetryPolicy policy = new RetryPolicy(properties.getRetry().getMaxResends(),
                properties.getRetry().getReplyTimeout());
        return new RequestReplyClient(sender, correlator, codec, policy);
    }

    @Bean
    @ConditionalOnMissingBean
    ReplyListener cpReplyListener(ConsumerFactory<String, String> consumerFactory, ReplyCorrelator correlator,
                                  CpMessagingProperties properties,
                                  @Value("${spring.application.name:cp-service}") String applicationName) {
        String groupId = properties.getReplyConsumerGroup() != null
                ? properties.getReplyConsumerGroup()
                : applicationName + ".replies." + UUID.randomUUID();
        return new ReplyListener(consumerFactory, properties.getReplyTopics(), groupId, correlator);
    }
}
