package vn.rmit.roomscanner.cp.messaging.autoconfigure;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.JdbcTemplateAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.boot.autoconfigure.transaction.TransactionAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.inbox.InboxDeduplicator;
import vn.rmit.roomscanner.cp.messaging.outbox.OutboxRelay;
import vn.rmit.roomscanner.cp.messaging.outbox.OutboxRelayScheduler;
import vn.rmit.roomscanner.cp.messaging.outbox.OutboxWriter;

/**
 * Outbox and inbox beans for services that own a database. Needs the {@code outbox_event} and
 * {@code inbox_message} tables from {@code classpath:db/messaging}.
 */
@AutoConfiguration(after = {CpMessagingAutoConfiguration.class, JdbcTemplateAutoConfiguration.class,
        DataSourceTransactionManagerAutoConfiguration.class, HibernateJpaAutoConfiguration.class,
        TransactionAutoConfiguration.class})
@ConditionalOnClass({JdbcTemplate.class, KafkaTemplate.class})
@ConditionalOnBean({JdbcTemplate.class, PlatformTransactionManager.class, EnvelopeCodec.class})
public class CpMessagingPersistenceAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    OutboxWriter outboxWriter(JdbcTemplate jdbc, EnvelopeCodec codec) {
        return new OutboxWriter(jdbc, codec);
    }

    @Bean
    @ConditionalOnMissingBean
    InboxDeduplicator inboxDeduplicator(JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        return new InboxDeduplicator(jdbc, new TransactionTemplate(transactionManager));
    }

    @Bean
    @ConditionalOnMissingBean
    OutboxRelay outboxRelay(JdbcTemplate jdbc, PlatformTransactionManager transactionManager,
                            KafkaTemplate<String, String> kafkaTemplate, CpMessagingProperties properties) {
        return new OutboxRelay(jdbc, new TransactionTemplate(transactionManager), kafkaTemplate,
                properties.getOutbox().getBatchSize(), properties.getOutbox().getSendTimeout());
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "cp.messaging.outbox", name = "relay-enabled", matchIfMissing = true)
    OutboxRelayScheduler outboxRelayScheduler(OutboxRelay relay, CpMessagingProperties properties) {
        return new OutboxRelayScheduler(relay, properties.getOutbox().getPollInterval());
    }
}
