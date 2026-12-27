package vn.rmit.roomscanner.cp.messaging.requestreply;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.messaging.KafkaOperations;
import vn.rmit.roomscanner.cp.messaging.ReplyError;
import vn.rmit.roomscanner.cp.messaging.ReplyPayload;
import vn.rmit.roomscanner.cp.messaging.RetryPolicy;

/**
 * D1 behaviour without a broker: an in-memory sender and a scripted responder.
 *
 * <p>Two timeouts. {@code FAST} (80 ms) drives tests that need timeouts and resends. {@code STEADY} (5 s) is for tests
 * that expect a reply to a specific attempt: the reply is handed over on another thread, and on a busy CI runner that
 * can take longer than 80 ms, which would let the timer send an extra attempt.
 */
class RequestReplyClientTest {

    private static final RetryPolicy FAST = new RetryPolicy(3, Duration.ofMillis(80));
    private static final RetryPolicy STEADY = new RetryPolicy(3, Duration.ofSeconds(5));

    record CreateBooking(String orderId) {
    }

    record BookingDecision(String orderId, String decision) {
    }

    private final EnvelopeCodec codec = new EnvelopeCodec();
    private final ReplyCorrelator correlator = new ReplyCorrelator(codec);
    private final List<Sent> sent = new CopyOnWriteArrayList<>();
    private Predicate<KafkaEnvelope<?>> replyWhen = envelope -> false;
    private Object replyPayload = ReplyPayload.ok(new BookingDecision("ord-1", "ACCEPTED"));

    private final EnvelopeSender sender = (topic, key, envelope) -> {
        sent.add(new Sent(topic, key, envelope));
        if (replyWhen.test(envelope)) {
            correlator.onReply(codec.encode(envelope.reply("booking.create.response", replyPayload)));
        }
        return CompletableFuture.completedFuture(null);
    };
    private final RequestReplyClient client = new RequestReplyClient(sender, correlator, codec, STEADY);
    private final RequestReplyClient fastClient = new RequestReplyClient(sender, correlator, codec, FAST);

    record Sent(String topic, String key, KafkaEnvelope<?> envelope) {
    }

    @AfterEach
    void close() {
        client.close();
        fastClient.close();
    }

    @Test
    void internalDeadlineEndsAfterOneSendEvenWhenPartnerRetriesAreEnabled() throws Exception {
        var result = fastClient.requestOnce(vn.rmit.roomscanner.cp.messaging.InternalCalls.CHECKOUT,
                "ord-1", new CreateBooking("ord-1"), BookingDecision.class, Duration.ofMillis(80))
                .get(2, TimeUnit.SECONDS);
        assertThat(result).isInstanceOf(RequestOutcome.Unknown.class);
        assertThat(sent).hasSize(1);
    }

    @Test
    void replyOnFirstAttemptSettlesTheRequest() throws Exception {
        replyWhen = envelope -> true;

        RequestOutcome<BookingDecision> outcome = send();

        assertThat(outcome).isInstanceOf(RequestOutcome.Success.class);
        RequestOutcome.Success<BookingDecision> success = (RequestOutcome.Success<BookingDecision>) outcome;
        assertThat(success.data()).isEqualTo(new BookingDecision("ord-1", "ACCEPTED"));
        assertThat(success.attemptsSent()).isEqualTo(1);
        assertThat(sent).singleElement().satisfies(s -> {
            assertThat(s.topic()).isEqualTo("rs.pp.booking.request");
            assertThat(s.key()).isEqualTo("ord-1");
        });
        assertThat(correlator.outstandingRequests()).isZero();
    }

    @Test
    void resendsKeepCorrelationIdKeyAndBusinessIdUntilAReplyArrives() throws Exception {
        replyWhen = envelope -> envelope.attempt() == 3;

        RequestOutcome<BookingDecision> outcome = send(fastClient);

        assertThat(outcome).isInstanceOf(RequestOutcome.Success.class);
        assertThat(((RequestOutcome.Success<BookingDecision>) outcome).repliedAttempt()).isEqualTo(3);
        // A slow hand-over of the attempt-3 reply may let the timer send attempt 4; that is still correct.
        assertThat(sent).extracting(s -> s.envelope().attempt()).startsWith(1, 2, 3);
        assertThat(sent).extracting(s -> s.envelope().correlationId()).containsOnly(outcome.correlationId());
        assertThat(sent).extracting(Sent::key).containsOnly("ord-1");
        assertThat(sent).extracting(s -> s.envelope().messageId()).doesNotHaveDuplicates();
        assertThat(sent).extracting(s -> codec.toTree(s.envelope().payload()).get("orderId").asText())
                .containsOnly("ord-1");
    }

    @Test
    void noReplyAfterFirstSendAndThreeResendsIsUnknownNotARejection() throws Exception {
        RequestOutcome<BookingDecision> outcome = send(fastClient);

        assertThat(outcome).isInstanceOf(RequestOutcome.Unknown.class);
        assertThat(outcome.attemptsSent()).isEqualTo(4);
        assertThat(sent).hasSize(4);
        assertThat(correlator.outstandingRequests()).isZero();
    }

    @Test
    void errorReplyIsDefinitiveAndCarriesTheContractError() throws Exception {
        replyWhen = envelope -> true;
        replyPayload = ReplyPayload.failed(new ReplyError("VALIDATION_ERROR", "checkIn is in the past", false));

        RequestOutcome<BookingDecision> outcome = send();

        assertThat(outcome).isInstanceOf(RequestOutcome.ErrorReply.class);
        assertThat(((RequestOutcome.ErrorReply<BookingDecision>) outcome).error().code()).isEqualTo("VALIDATION_ERROR");
        assertThat(sent).hasSize(1);
    }

    @Test
    void wrongReplyTypeCannotSettleABookingEvenWithTheSameCorrelationId() throws Exception {
        var create = KafkaOperations.PP_04_CREATE_BOOKING;
        var cancel = KafkaOperations.PP_05_CANCEL_BOOKING;
        var payload = new CreateBooking("ord-1");
        var pending = client.request(create, "ord-1", payload, BookingDecision.class, "c-1");
        var request = KafkaEnvelope.request(create.requestType(), "c-1", payload);

        // PP-04 and PP-05 share a reply topic. Neither a cancellation result nor its error answers PP-04.
        assertThat(correlator.onReply(codec.encode(request.reply(cancel.replyType(),
                ReplyPayload.ok(Map.of("orderId", "ord-1", "status", "CANCELLED")))))).isFalse();
        assertThat(correlator.onReply(codec.encode(request.reply(cancel.replyType(),
                ReplyPayload.failed(new ReplyError("NOT_FOUND", "Booking not found", false)))))).isFalse();
        assertThat(correlator.outstandingRequests()).isOne();

        assertThat(correlator.onReply(codec.encode(request.reply(create.replyType(), replyPayload)))).isTrue();
        assertThat(pending.get(5, TimeUnit.SECONDS)).isEqualTo(
                new RequestOutcome.Success<>("c-1", 1, 1, new BookingDecision("ord-1", "ACCEPTED")));
        assertThat(correlator.outstandingRequests()).isZero();
    }

    @Test
    void failedSerializationLeavesTheCorrelationIdAvailableForRetry() throws Exception {
        class InvalidPayload {
            public String getOrderId() {
                throw new IllegalStateException("Cannot read order ID");
            }
        }
        var create = KafkaOperations.PP_04_CREATE_BOOKING;
        assertThatThrownBy(() -> client.request(create, "ord-1", new InvalidPayload(), BookingDecision.class, "c-1"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(sent).isEmpty();
        assertThat(correlator.outstandingRequests()).isZero();

        replyWhen = envelope -> true;
        var retry = client.request(create, "ord-1", new CreateBooking("ord-1"), BookingDecision.class, "c-1");
        assertThat(retry.get(5, TimeUnit.SECONDS)).isInstanceOf(RequestOutcome.Success.class);
        assertThat(correlator.outstandingRequests()).isZero();
    }

    @Test
    void lateDuplicateAndUnrelatedRepliesAreIgnored() throws Exception {
        replyWhen = envelope -> true;
        RequestOutcome<BookingDecision> outcome = send();
        KafkaEnvelope<?> request = sent.getFirst().envelope();

        boolean duplicate = correlator.onReply(codec.encode(request.reply("booking.create.response",
                ReplyPayload.ok(new BookingDecision("ord-1", "REJECTED")))));
        boolean unrelated = correlator.onReply(codec.encode(KafkaEnvelope.request("x.request", Map.of())
                .reply("x.response", ReplyPayload.ok(Map.of()))));

        assertThat(outcome).isInstanceOf(RequestOutcome.Success.class);
        assertThat(duplicate).isFalse();
        assertThat(unrelated).isFalse();
        assertThat(correlator.onReply("{not an envelope")).isFalse();
    }

    @Test
    void sendFailureIsTreatedAsALostAttempt() throws Exception {
        RequestReplyClient failing = new RequestReplyClient((topic, key, envelope) -> {
            sent.add(new Sent(topic, key, envelope));
            return CompletableFuture.failedFuture(new IllegalStateException("broker down"));
        }, correlator, codec, FAST);

        RequestOutcome<BookingDecision> outcome = failing.request(KafkaOperations.PP_04_CREATE_BOOKING, "ord-1",
                new CreateBooking("ord-1"), BookingDecision.class).get(5, TimeUnit.SECONDS);
        failing.close();

        assertThat(outcome).isInstanceOf(RequestOutcome.Unknown.class);
        assertThat(sent).hasSize(4);
    }

    @Test
    void aBlockingBrokerDoesNotDelayTheReplyTimer() throws Exception {
        RequestReplyClient slowBroker = new RequestReplyClient((topic, key, envelope) -> {
            sent.add(new Sent(topic, key, envelope));
            try {
                Thread.sleep(1_000); // KafkaProducer.send blocking on metadata
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return CompletableFuture.completedFuture(null);
        }, correlator, codec, FAST);
        long started = System.nanoTime();

        RequestOutcome<BookingDecision> outcome = slowBroker.request(KafkaOperations.PP_04_CREATE_BOOKING, "ord-1",
                new CreateBooking("ord-1"), BookingDecision.class).get(5, TimeUnit.SECONDS);
        slowBroker.close();

        assertThat(outcome).isInstanceOf(RequestOutcome.Unknown.class);
        assertThat(outcome.attemptsSent()).isEqualTo(4);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofMillis(900));
    }

    @Test
    void closeSettlesWaitingRequestsAsUnknownAndRefusesNewOnes() throws Exception {
        RequestReplyClient slow = new RequestReplyClient(sender, correlator, codec,
                new RetryPolicy(3, Duration.ofSeconds(30)));
        CompletableFuture<RequestOutcome<BookingDecision>> waiting = slow.request(
                KafkaOperations.PP_04_CREATE_BOOKING, "ord-1", new CreateBooking("ord-1"), BookingDecision.class);

        slow.close();

        assertThat(waiting.get(2, TimeUnit.SECONDS)).isInstanceOf(RequestOutcome.Unknown.class);
        assertThat(correlator.outstandingRequests()).isZero();
        assertThatThrownBy(() -> slow.request(KafkaOperations.PP_04_CREATE_BOOKING, "ord-2",
                new CreateBooking("ord-2"), BookingDecision.class)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void onlyOneOfReplyAndFinalTimeoutCanClaimARequest() {
        var reply = correlator.register("c-1", "booking.create.response");
        KafkaEnvelope<?> request = KafkaEnvelope.request("booking.create.request", "c-1", Map.of());

        assertThat(correlator.onReply(codec.encode(request.reply("booking.create.response",
                ReplyPayload.ok(Map.of("decision", "ACCEPTED")))))).isTrue();
        assertThat(correlator.forget("c-1", reply)).as("the reply won; the timeout must not report UNKNOWN").isFalse();
        assertThat(reply).isCompleted();
    }

    @Test
    void replyWithNeitherDataNorErrorIsIgnoredAndTheRequestKeepsWaiting() throws Exception {
        replyWhen = envelope -> envelope.attempt() <= 2;
        replyPayload = Map.of(); // {} on attempts 1-2, then no reply

        RequestOutcome<BookingDecision> outcome = send(fastClient);

        assertThat(outcome).isInstanceOf(RequestOutcome.Unknown.class);
        assertThat(sent).hasSize(4);
    }

    @Test
    void firstSendWaitsUntilTheReplyListenerIsReady() throws Exception {
        CompletableFuture<Void> listenerReady = new CompletableFuture<>();
        replyWhen = envelope -> true;
        RequestReplyClient gated = new RequestReplyClient(sender, correlator, codec, STEADY, listenerReady,
                Duration.ofSeconds(10));

        CompletableFuture<RequestOutcome<BookingDecision>> pending = gated.request(
                KafkaOperations.PP_04_CREATE_BOOKING, "ord-1", new CreateBooking("ord-1"), BookingDecision.class);
        Thread.sleep(200); // longer than two reply timeouts

        assertThat(sent).as("nothing is sent while the listener is not ready").isEmpty();
        listenerReady.complete(null);
        RequestOutcome<BookingDecision> outcome = pending.get(5, TimeUnit.SECONDS);
        gated.close();

        assertThat(outcome).isInstanceOf(RequestOutcome.Success.class);
        assertThat(outcome.attemptsSent()).isEqualTo(1);
    }

    @Test
    void firstSendGoesOutAfterTheReadyTimeoutIfTheListenerNeverGetsReady() throws Exception {
        replyWhen = envelope -> true;
        RequestReplyClient gated = new RequestReplyClient(sender, correlator, codec, STEADY,
                new CompletableFuture<>(), Duration.ofMillis(150));

        RequestOutcome<BookingDecision> outcome = gated.request(KafkaOperations.PP_04_CREATE_BOOKING, "ord-1",
                new CreateBooking("ord-1"), BookingDecision.class).get(5, TimeUnit.SECONDS);
        gated.close();

        assertThat(outcome).isInstanceOf(RequestOutcome.Success.class);
        assertThat(sent).hasSize(1);
    }

    private RequestOutcome<BookingDecision> send() throws Exception {
        return send(client);
    }

    private RequestOutcome<BookingDecision> send(RequestReplyClient through) throws Exception {
        return through.request(KafkaOperations.PP_04_CREATE_BOOKING, "ord-1", new CreateBooking("ord-1"),
                BookingDecision.class).get(5, TimeUnit.SECONDS);
    }
}
