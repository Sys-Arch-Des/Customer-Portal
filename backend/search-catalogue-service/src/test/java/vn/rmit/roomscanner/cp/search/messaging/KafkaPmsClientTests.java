package vn.rmit.roomscanner.cp.search.messaging;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.kafka.clients.producer.MockProducer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class KafkaPmsClientTests {
    private final ObjectMapper mapper = new ObjectMapper();
    private final MockProducer<String, String> producer =
            new MockProducer<>(false, new StringSerializer(), new StringSerializer());
    // Advance only the per-attempt timer. No network, broker credentials or sleeps.
    private final ArrayDeque<Runnable> timers = new ArrayDeque<>();
    private final KafkaPmsClient client =
            new KafkaPmsClient(Path.of("unused"), mapper, Duration.ofSeconds(15), timers::add);

    @AfterEach
    void close() {
        client.close();
        producer.close();
    }

    @ParameterizedTest
    @ValueSource(strings = {"pms.rooms.search", "pms.rooms.get"})
    void lostFirstReplyResendsAndLateDuplicateCannotChangeResult(String operation) throws IOException {
        var result = client.request(operation, Map.of("quantity", 1));
        JsonNode first = send(1);
        timers.remove().run();
        JsonNode second = send(2);
        assertThat(second.get("messageId")).isNotEqualTo(first.get("messageId"));
        assertThat(second.get("correlationId")).isEqualTo(first.get("correlationId"));
        assertThat(second.get("payload")).isEqualTo(first.get("payload"));
        reply(second, success(2));
        reply(first, success(1));
        timers.remove().run();
        client.sendQueued(producer);
        assertThat(result.getNow(null)).isEqualTo(success(2));
        assertThat(producer.history()).hasSize(2);
    }

    @Test
    void onlyIssuedAttemptsCanWinIncludingDelayedFirstReply() throws IOException {
        var result = client.request("pms.rooms.get", Map.of());
        JsonNode first = send(1);
        ObjectNode futureAttempt = first.deepCopy();
        reply(futureAttempt.put("attempt", 2), success(2));
        reply(first, mapper.createObjectNode());
        assertThat(result).isNotDone();
        timers.remove().run();
        JsonNode second = send(2);
        reply(first, success(1));
        reply(second, success(2));
        assertThat(result.getNow(null)).isEqualTo(success(1));
    }

    @Test
    void retryableSendFailureAndUpstreamLossUseAtMostTwoResends() throws IOException {
        var result = client.request("pms.rooms.search", Map.of());
        JsonNode first = send(1);
        producer.errorNext(new org.apache.kafka.common.errors.TimeoutException("lost ack"));
        assertThat(result).isNotDone();
        timers.remove().run();
        JsonNode second = send(2);
        reply(second, error("UPSTREAM_UNAVAILABLE", true));
        assertThat(result).isNotDone();
        timers.remove().run();
        JsonNode third = send(3);
        assertThat(third.get("correlationId")).isEqualTo(first.get("correlationId"));
        assertThat(third.get("messageId")).isNotIn(first.get("messageId"), second.get("messageId"));
        assertThat(timers).isEmpty();
        reply(third, success(3));
        assertThat(result.getNow(null)).isEqualTo(success(3));
    }

    @Test
    void definitiveErrorPreventsAlreadyQueuedResend() throws IOException {
        var result = client.request("pms.rooms.get", Map.of());
        JsonNode first = send(1);
        timers.remove().run();
        JsonNode missing = error("ROOM_NOT_FOUND", false);
        reply(first, missing);
        client.sendQueued(producer);
        assertThat(producer.history()).hasSize(1);
        assertThat(result.getNow(null)).isEqualTo(missing);
    }

    @Test
    void deadlineAppliesEvenWithoutBrokerAssignment() {
        var offline = new KafkaPmsClient(Path.of("unused"), mapper, Duration.ofMillis(50), timers::add);
        var result = offline.request("pms.rooms.search", Map.of());
        assertThatThrownBy(() -> result.get(2, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class).hasCauseInstanceOf(TimeoutException.class);
        offline.sendQueued(producer);
        assertThat(producer.history()).isEmpty();
        offline.close();
    }

    private JsonNode send(int attempt) throws IOException {
        client.sendQueued(producer);
        assertThat(producer.history()).hasSize(attempt);
        var record = producer.history().getLast();
        JsonNode request = mapper.readTree(record.value());
        assertThat(record.key()).isEqualTo(request.path("correlationId").asText());
        assertThat(request.path("attempt").asInt()).isEqualTo(attempt);
        return request;
    }

    private void reply(JsonNode request, JsonNode payload) {
        ObjectNode response = request.deepCopy();
        response.put("sourcePlatformId", "pms");
        response.put("type", request.path("type").asText().replace(".request", ".response"));
        response.set("payload", payload);
        client.accept(request.path("correlationId").asText(), response.toString());
    }

    private JsonNode success(int value) {
        return mapper.valueToTree(Map.of("data", Map.of("value", value)));
    }

    private JsonNode error(String code, boolean retryable) {
        return mapper.valueToTree(Map.of("error", Map.of("code", code, "retryable", retryable)));
    }
}
