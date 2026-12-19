package vn.rmit.roomscanner.cp.messaging.autoconfigure;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.JdbcTemplateAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.boot.autoconfigure.transaction.TransactionAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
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
 * Outbox and inbox beans for services that own a database. The {@code outbox_event} and {@code inbox_message}
 * tables are created by {@link CpMessagingSchemaMigrator} when Flyway is on the classpath.
 */
@AutoConfiguration(after = {CpMessagingAutoConfiguration.class, JdbcTemplateAutoConfiguration.class,
        DataSourceTransactionManagerAutoConfiguration.class, HibernateJpaAutoConfiguration.class,
        TransactionAutoConfiguration.class, FlywayAutoConfiguration.class})
@ConditionalOnClass({JdbcTemplate.class, KafkaTemplate.class})
@ConditionalOnBean({JdbcTemplate.class, PlatformTransactionManager.class, CpKafkaClients.class})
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
    OutboxRelay outboxRelay(JdbcTemplate jdbc, PlatformTransactionManager transactionManager, CpKafkaClients kafka,
                            CpMessagingProperties properties) {
        return new OutboxRelay(jdbc, new TransactionTemplate(transactionManager), kafka.template(),
                properties.getOutbox().getBatchSize(), properties.getOutbox().getSendTimeout());
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "cp.messaging.outbox", name = "relay-enabled", matchIfMissing = true)
    OutboxRelayScheduler outboxRelayScheduler(OutboxRelay relay, CpMessagingProperties properties) {
        return new OutboxRelayScheduler(relay, properties.getOutbox().getPollInterval());
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.flywaydb.core.Flyway")
    @ConditionalOnProperty(prefix = "cp.messaging", name = "migrate-schema", matchIfMissing = true)
    static class SchemaConfiguration {

        @Bean
        @ConditionalOnMissingBean
        CpMessagingSchemaMigrator cpMessagingSchemaMigrator(JdbcTemplate jdbc) {
            return new CpMessagingSchemaMigrator(jdbc.getDataSource());
        }
    }
}
