package vn.rmit.roomscanner.cp.booking.service;

import static vn.rmit.roomscanner.cp.booking.service.PmsDispatch.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.actuate.info.InfoContributor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Independent client and group. Never use the Team 13 bootstrap address as a fallback. */
@Component
@ConditionalOnProperty(name = "cp.pms.client-file")
public class PmsTransport implements InfoContributor {
    private static final Logger log = LoggerFactory.getLogger(PmsTransport.class);
    private final TransactionTemplate tx;
    private final PmsDispatch dispatch;
    private final PmsBooking booking;
    private final PmsMessages messages;
    private final ObjectMapper json;
    private final Properties props = new Properties();
    private volatile boolean stopped;
    private volatile Instant lastAssignedPoll;

    /** Private actuator info for the deployment check. Independent of Team 13 readiness. */
    @Override
    public void contribute(org.springframework.boot.actuate.info.Info.Builder builder) {
        Instant last = lastAssignedPoll;
        builder.withDetail("pmsBooking", java.util.Map.of("group", props.getProperty("group.id"),
                "assigned", last != null && last.isAfter(Instant.now().minusSeconds(30))));
    }

    public PmsTransport(@Value("${cp.pms.client-file}") Path file, TransactionTemplate tx, PmsDispatch dispatch,
                        PmsBooking booking, PmsMessages messages, ObjectMapper json) throws IOException {
        this.tx = tx;
        this.dispatch = dispatch;
        this.booking = booking;
        this.messages = messages;
        this.json = json;
        try (var input = Files.newInputStream(file)) {
            props.load(input);
        }
        String ca = props.getProperty("ssl.truststore.location");
        if (ca == null || !"SASL_SSL".equals(props.getProperty("security.protocol"))
                || !"SCRAM-SHA-512".equals(props.getProperty("sasl.mechanism"))) {
            throw new IllegalArgumentException("Machine 5 requires TLS, CA and SCRAM-SHA-512");
        }
        props.setProperty("ssl.truststore.location", file.toAbsolutePath().resolveSibling(ca).normalize().toString());
        props.setProperty("ssl.endpoint.identification.algorithm", "HTTPS");
        props.setProperty("group.id", ORIGIN + ".booking");
        props.setProperty("enable.auto.commit", "false");
        props.setProperty("auto.offset.reset", "earliest");
        props.setProperty("allow.auto.create.topics", "false");
        props.setProperty("max.poll.records", "50");
        props.setProperty("acks", "all");
        props.setProperty("max.block.ms", "2500");
        props.setProperty("delivery.timeout.ms", "5000");
        props.setProperty("request.timeout.ms", "4000");
    }

    @PostConstruct
    public void start() {
        Thread.ofPlatform().daemon().name("pms-booking").start(this::listen);
    }

    @PreDestroy
    public void stop() {
        stopped = true;
    }

    private void listen() {
        while (!stopped) {
            try (var consumer = new KafkaConsumer<>(props, new StringDeserializer(), new StringDeserializer());
                 var producer = new KafkaProducer<>(props, new StringSerializer(), new StringSerializer())) {
                consumer.subscribe(List.of(IN + "response", OUT + "request", OUT + "events"));
                while (!stopped) {
                    pump(consumer, producer);
                }
            } catch (Exception ex) {
                lastAssignedPoll = null;
                log.warn("Restarting PMS booking client after {}", ex.getClass().getSimpleName());
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    void pump(KafkaConsumer<String, String> consumer, KafkaProducer<String, String> producer) throws Exception {
        var batch = consumer.poll(Duration.ofMillis(100));
        lastAssignedPoll = consumer.assignment().isEmpty() ? null : Instant.now();
        for (var record : batch) {
            if (record.value() == null) continue;
            try {
                var msg = json.readTree(record.value());
                tx.executeWithoutResult(status -> messages.receive(record.topic(), record.key(), msg));
            } catch (JsonProcessingException | DateTimeParseException malformed) {
                log.warn("Invalid PMS record at {}:{}:{}", record.topic(), record.partition(), record.offset());
            }
        }
        if (!batch.isEmpty()) consumer.commitSync();
        publish(producer);
    }

    private void publish(KafkaProducer<String, String> producer) throws Exception {
        Call call = tx.execute(status -> {
            Call next = dispatch.due();
            if (next == null) return null;
            if (next.request() && next.attempts() >= 3) {
                booking.timeout(next);
                return null;
            }
            dispatch.claim(next);
            return next;
        });
        if (call == null) return;
        // The lease survives process failure. A lost acknowledgement can only replay the same business key.
        producer.send(new ProducerRecord<>(call.topic(), call.key(), messages.outgoing(call).toString()))
                .get(6, TimeUnit.SECONDS);
        if (!call.request()) dispatch.finish(call);
    }
}
