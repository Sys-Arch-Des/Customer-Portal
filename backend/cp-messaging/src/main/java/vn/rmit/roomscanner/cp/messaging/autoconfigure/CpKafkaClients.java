package vn.rmit.roomscanner.cp.messaging.autoconfigure;

import java.time.Duration;
import java.util.Map;

import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;

/**
 * The library's own String/String Kafka clients, built from the service's {@code spring.kafka.*} settings (broker,
 * SASL, SSL) but independent of its serializers. Envelopes are always JSON text, whatever a service configures
 * for its own messages.
 *
 * <p>The producer's {@code max.block.ms} is capped (default 5 s instead of Kafka's 60 s), so a missing topic or an
 * unreachable broker cannot stall the reply timeouts or the outbox relay for a minute per message.
 */
public final class CpKafkaClients implements DisposableBean {

    private final DefaultKafkaProducerFactory<String, String> producerFactory;
    private final KafkaTemplate<String, String> template;
    private final DefaultKafkaConsumerFactory<String, String> consumerFactory;

    public CpKafkaClients(KafkaProperties kafka, SslBundles sslBundles, Duration producerMaxBlock) {
        Map<String, Object> producer = kafka.buildProducerProperties(sslBundles);
        producer.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, producerMaxBlock.toMillis());
        this.producerFactory = new DefaultKafkaProducerFactory<>(producer, new StringSerializer(),
                new StringSerializer());
        this.template = new KafkaTemplate<>(producerFactory);
        this.consumerFactory = new DefaultKafkaConsumerFactory<>(kafka.buildConsumerProperties(sslBundles),
                new StringDeserializer(), new StringDeserializer());
    }

    public KafkaTemplate<String, String> template() {
        return template;
    }

    public ConsumerFactory<String, String> consumerFactory() {
        return consumerFactory;
    }

    @Override
    public void destroy() {
        producerFactory.destroy();
    }
}
