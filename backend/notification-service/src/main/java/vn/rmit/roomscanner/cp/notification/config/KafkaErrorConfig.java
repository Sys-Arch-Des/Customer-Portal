package vn.rmit.roomscanner.cp.notification.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessException;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.transaction.TransactionException;
import org.springframework.util.backoff.ExponentialBackOff;

/* Spring's default drops a message after ten quick attempts, which would lose confirmations during a database
 * outage. Database errors are retried until they stop; any other error is logged and the message skipped.
 */
@Configuration
public class KafkaErrorConfig {
    @Bean
    DefaultErrorHandler kafkaErrorHandler() {
        ExponentialBackOff backOff = new ExponentialBackOff(1_000, 2);
        backOff.setMaxInterval(30_000);
        DefaultErrorHandler handler = new DefaultErrorHandler(backOff);
        handler.defaultFalse();
        handler.addRetryableExceptions(DataAccessException.class, TransactionException.class);
        return handler;
    }
}
