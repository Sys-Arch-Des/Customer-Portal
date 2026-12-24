package vn.rmit.roomscanner.cp.rating;

import static org.assertj.core.api.Assertions.assertThat;
import static vn.rmit.roomscanner.cp.messaging.KafkaOperations.CP_02_RATING_STATS;
import static vn.rmit.roomscanner.cp.messaging.KafkaOperations.CP_03_REVIEW_LIST;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.JsonNode;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.common.TopicPartition;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ApplicationContext;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.MessageListenerContainer;

import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.messaging.KafkaOperation;
import vn.rmit.roomscanner.cp.messaging.autoconfigure.CpKafkaClients;
import vn.rmit.roomscanner.cp.rating.repository.RatingCache;
import vn.rmit.roomscanner.cp.rating.repository.ReviewShards;

/** One-partition topics make takeover observable: only one Rating instance can own the request partition. */
final class RatingPartner implements AutoCloseable {
    private final ApplicationContext context;
    private final CpKafkaClients kafka;
    private final EnvelopeCodec codec = new EnvelopeCodec();
    private final Consumer<String, String> replies;
    private final MessageListenerContainer first;
    private final String request = CP_02_RATING_STATS.requestTopic();
    private final String response = CP_02_RATING_STATS.replyTopic();

    RatingPartner(ApplicationContext context) {
        this.context = context;
        kafka = context.getBean(CpKafkaClients.class);
        replies = kafka.consumerFactory().createConsumer("test-pp", "partner-", "1");
        first = context.getBean(KafkaListenerEndpointRegistry.class).getListenerContainer("ratingRequests");
    }

    void start() throws Exception {
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", RatingApplicationTests.KAFKA.getBootstrapServers()))) {
            if (!admin.listTopics().names().get(30, TimeUnit.SECONDS).contains(request)) {
                admin.createTopics(List.of(new NewTopic(request, 1, (short) 1), new NewTopic(response, 1, (short) 1)))
                        .all().get(30, TimeUnit.SECONDS);
            }
        }
        replies.assign(List.of(new TopicPartition(response, 0)));
        replies.seekToBeginning(replies.assignment());
        first.start();
        var invalid = ask(CP_02_RATING_STATS, Map.of("metrics", List.of("INVALID")));
        assertThat(invalid.at("/error/code").asText()).isEqualTo("VALIDATION_ERROR");
        assertThat(invalid.has("data")).isFalse();
        assertThat(ask(CP_03_REVIEW_LIST, Map.of("limit", 51)).at("/error/code").asText())
                .isEqualTo("VALIDATION_ERROR");
    }

    private JsonNode ask(KafkaOperation operation, Map<String, ?> params) throws Exception {
        var payload = new java.util.HashMap<String, Object>(Map.of("platformId", "kafka", "providerId", "p1"));
        payload.putAll(params);
        var sent = KafkaEnvelope.request(operation.requestType(), payload).resend();
        kafka.template().send(request, "p1", codec.encode(sent)).get(10, TimeUnit.SECONDS);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (System.nanoTime() < deadline) {
            for (var message : replies.poll(Duration.ofMillis(250))) {
                var reply = codec.decode(message.value());
                if (!sent.correlationId().equals(reply.correlationId())) continue;
                assertThat(message.key()).isEqualTo("p1");
                assertThat(reply.type()).isEqualTo(operation.replyType());
                assertThat(reply.attempt()).isEqualTo(2);
                assertThat(reply.messageId()).isNotEqualTo(sent.messageId());
                return reply.payload();
            }
        }
        throw new AssertionError("Missing correlated reply for " + operation.id());
    }

    JsonNode stats() throws Exception {
        return ask(CP_02_RATING_STATS, Map.of("metrics", List.of("OVERALL", "SERVICE", "ROOM"))).required("data");
    }

    JsonNode page(String cursor) throws Exception {
        return ask(CP_03_REVIEW_LIST, cursor == null ? Map.of("limit", 1) : Map.of("limit", 1, "cursor", cursor))
                .required("data");
    }

    JsonNode defaultPage(String platform) throws Exception {
        var params = new java.util.HashMap<String, Object>();
        params.put("platformId", platform);
        params.put("limit", null);
        params.put("cursor", null);
        return ask(CP_03_REVIEW_LIST, params).required("data");
    }

    JsonNode largePage(String platform, String cursor) throws Exception {
        return ask(CP_03_REVIEW_LIST, cursor == null ? Map.of("platformId", platform, "limit", 50)
                : Map.of("platformId", platform, "limit", 50, "cursor", cursor));
    }

    void verifyCacheAndIsolation(ReviewShards shards) throws Exception {
        var own = shards.provider("kafka", "p1").db();
        var peer = shards.provider("peer", "p1").db();
        own.sql("ALTER VIEW review RENAME TO offline").update();
        try {
            assertThat(stats().at("/overall/count").asInt()).isEqualTo(2);
            assertThat(page(null).path("items").size()).isOne();
            assertThat(ask(CP_02_RATING_STATS, Map.of("platformId", "peer", "metrics", List.of("OVERALL")))
                    .required("data").required("overall").required("count").intValue()).isZero();
        } finally {
            own.sql("ALTER VIEW offline RENAME TO review").update();
        }
        context.getBean(RatingCache.class).evict("kafka", "p1");
        peer.sql("ALTER VIEW review RENAME TO offline").update();
        try {
            var data = ask(CP_02_RATING_STATS, Map.of("metrics", List.of("SERVICE"))).required("data");
            assertThat(data.has("overall")).isFalse();
            assertThat(data.path("subcategories").size()).isOne();
            assertThat(data.at("/subcategories/SERVICE/count").asInt()).isEqualTo(2);
            assertThat(page(null).path("items").size()).isOne();
        } finally {
            peer.sql("ALTER VIEW offline RENAME TO review").update();
        }
    }

    void verifyFailover(String archivedPageCursor) throws Exception {
        var env = context.getEnvironment();
        String[] keys = {"RATING_DB_HOST", "RATING_DB_PORT", "RATING_DB_PASSWORD", "REVIEW_SHARD_1_DSN",
                "REVIEW_SHARD_2_DSN", "KAFKA_BOOTSTRAP", "RATING_CACHE_REDIS_HOST", "RATING_CACHE_REDIS_PORT"};
        var app = new SpringApplicationBuilder(RatingApplication.class).web(WebApplicationType.NONE)
                .properties("eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false");
        for (String key : keys) app.properties(key + "=" + env.getRequiredProperty(key));
        try (var second = app.run()) {
            first.stop();
            // The previous instance missed DEL. Both fields still exist in the shared hash.
            var after = stats().required("overall");
            assertThat(after.required("average").asDouble()).isEqualTo(5);
            assertThat(after.required("count").asInt()).isOne();
            var remaining = page(null);
            assertThat(remaining.required("items").size()).isOne();
            assertThat(remaining.required("nextCursor").isNull()).isTrue();
            assertThat(page(archivedPageCursor).required("items").isEmpty()).isTrue();
        }
    }

    @Override
    public void close() {
        first.stop();
        replies.close();
    }
}
