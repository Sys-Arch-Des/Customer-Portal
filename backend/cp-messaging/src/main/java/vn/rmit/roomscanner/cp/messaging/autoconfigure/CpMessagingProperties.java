package vn.rmit.roomscanner.cp.messaging.autoconfigure;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code cp.messaging.*} settings. Defaults follow decision D1; services normally set only {@code reply-topics}.
 *
 * <pre>
 * cp:
 *   messaging:
 *     reply-topics: [rs.pp.booking.response]   # reply topics of the operations this service sends
 * </pre>
 */
@ConfigurationProperties("cp.messaging")
public class CpMessagingProperties {

    /** Reply topics this service consumes for its own outgoing requests. Empty means no reply listener. */
    private List<String> replyTopics = new ArrayList<>();

    /** Consumer group for replies. Default: {@code <spring.application.name>.replies.<random>}, one per instance. */
    private String replyConsumerGroup;

    private final Retry retry = new Retry();

    private final Outbox outbox = new Outbox();

    public List<String> getReplyTopics() {
        return replyTopics;
    }

    public void setReplyTopics(List<String> replyTopics) {
        this.replyTopics = replyTopics;
    }

    public String getReplyConsumerGroup() {
        return replyConsumerGroup;
    }

    public void setReplyConsumerGroup(String replyConsumerGroup) {
        this.replyConsumerGroup = replyConsumerGroup;
    }

    public Retry getRetry() {
        return retry;
    }

    public Outbox getOutbox() {
        return outbox;
    }

    public static class Retry {

        /** Resends after the first send (D1: 3). */
        private int maxResends = 3;

        /** Reply timeout per attempt (D1: 5 s). */
        private Duration replyTimeout = Duration.ofSeconds(5);

        public int getMaxResends() {
            return maxResends;
        }

        public void setMaxResends(int maxResends) {
            this.maxResends = maxResends;
        }

        public Duration getReplyTimeout() {
            return replyTimeout;
        }

        public void setReplyTimeout(Duration replyTimeout) {
            this.replyTimeout = replyTimeout;
        }
    }

    public static class Outbox {

        /** Run the relay in this instance. */
        private boolean relayEnabled = true;

        /** Delay between relay runs when the outbox is empty. */
        private Duration pollInterval = Duration.ofMillis(500);

        /** Rows claimed per relay transaction. */
        private int batchSize = 100;

        /** Broker acknowledgement timeout per row. */
        private Duration sendTimeout = Duration.ofSeconds(10);

        public boolean isRelayEnabled() {
            return relayEnabled;
        }

        public void setRelayEnabled(boolean relayEnabled) {
            this.relayEnabled = relayEnabled;
        }

        public Duration getPollInterval() {
            return pollInterval;
        }

        public void setPollInterval(Duration pollInterval) {
            this.pollInterval = pollInterval;
        }

        public int getBatchSize() {
            return batchSize;
        }

        public void setBatchSize(int batchSize) {
            this.batchSize = batchSize;
        }

        public Duration getSendTimeout() {
            return sendTimeout;
        }

        public void setSendTimeout(Duration sendTimeout) {
            this.sendTimeout = sendTimeout;
        }
    }
}
