package vn.rmit.roomscanner.cp.booking.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static vn.rmit.roomscanner.cp.booking.service.PmsDispatch.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Properties;
import java.time.LocalDate;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.kafka.KafkaContainer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import vn.rmit.roomscanner.cp.booking.config.BookingProperties;
import vn.rmit.roomscanner.cp.booking.controller.InternalOrderController;
import vn.rmit.roomscanner.cp.booking.domain.BookingException;
import vn.rmit.roomscanner.cp.booking.domain.OrderStatus;
import vn.rmit.roomscanner.cp.booking.domain.QuoteStatus;
import vn.rmit.roomscanner.cp.booking.dto.Bookings.QuoteRequest;
import vn.rmit.roomscanner.cp.booking.dto.PartnerPayloads.Money;
import vn.rmit.roomscanner.cp.booking.messaging.BookingEvents;
import vn.rmit.roomscanner.cp.booking.repository.*;

/** Real migrations, order transitions, transaction locks and PMS envelopes. No Joint/PSP traffic. */
@Testcontainers
class PmsBookingTests {
    @Container
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:17-alpine");
    static JdbcClient db;
    static TransactionTemplate tx;
    final ObjectMapper json = new ObjectMapper();
    final UUID customer = UUID.randomUUID();
    final QuoteService.Stay stay = new QuoteService.Stay("room-1", LocalDate.now().plusDays(7),
            LocalDate.now().plusDays(9), 1, 2, 0);
    final PaymentRefunds payments = mock(PaymentRefunds.class);
    QuoteRepository quotes;
    PaidOrderRepository orders;
    PmsDispatch dispatch;
    PmsBooking booking;
    PmsMessages messages;
    PmsRefunds refunds;
    PaidBookingService paid;

    @BeforeAll
    static void migrate() {
        var ds = new DriverManagerDataSource(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword());
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
        db = JdbcClient.create(ds);
        tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
    }

    @BeforeEach
    void start() {
        db.sql("TRUNCATE booking_quote, pms_dispatch, pms_inbox CASCADE").update();
        orders = new PaidOrderRepository(db);
        quotes = new QuoteRepository(db);
        dispatch = new PmsDispatch(db, json);
        var cancellations = new CancellationRepository(db);
        var requests = new PartnerRequestRepository(db);
        var properties = new BookingProperties(ORIGIN, null, null, null, null, null, null, null);
        var snapshots = new ReservationSnapshots(orders, requests, quotes, cancellations, mock(BookingEvents.class), properties);
        booking = new PmsBooking(dispatch, quotes, orders, snapshots, cancellations, tx, json, db, "test");
        refunds = new PmsRefunds(db, json, orders, dispatch, payments, tx);
        messages = new PmsMessages(dispatch, booking, refunds, json);
        paid = new PaidBookingService(orders, requests, snapshots, null, null, null, tx, properties, booking);
    }

    private ObjectNode envelope(String type, ObjectNode payload) {
        return json.createObjectNode().put("contractVersion", "1.0").put("type", type).put("sourcePlatformId", "pms")
                .put("timestamp", Instant.now().toString()).put("messageId", UUID.randomUUID().toString())
                .set("payload", payload);
    }

    private Call take(String kind) {
        return tx.execute(status -> {
            Call c = dispatch.due();
            assertThat(c).isNotNull();
            assertThat(c.kind()).isEqualTo(kind);
            dispatch.claim(c);
            return c;
        });
    }

    private void respond(Call call, ObjectNode payload) {
        var response = envelope("pms.booking." + call.kind() + ".response", payload)
                .put("correlationId", call.id().toString()).put("attempt", 1);
        tx.executeWithoutResult(status -> messages.receive(IN + "response", call.key(), response));
    }

    private ObjectNode data(ObjectNode contents) {
        return json.createObjectNode().set("data", contents);
    }

    private UUID hold(String platform) throws Exception {
        UUID id = UUID.randomUUID();
        var future = booking.quote(customer, id, platform, stay);
        Call call = take("quote");
        assertThat(call.key()).isEqualTo(id.toString());
        ObjectNode body = call.payload().deepCopy();
        body.set("quote", PmsBooking.ref(platform, "quote-1"));
        body.set("provider", PmsBooking.ref(platform, "hotel"));
        body.set("branch", PmsBooking.ref(platform, "branch"));
        body.putObject("totalAmount").put("amount", 12000).put("currency", "USD");
        body.put("propertyTimeZone", "Asia/Bangkok").put("inventoryHoldStatus", "HELD")
                .put("expiresAt", Instant.now().plusSeconds(500).toString());
        respond(call, data(body));
        assertThat(future.get(5, TimeUnit.SECONDS).quoteId()).isEqualTo("pms-" + id);
        return id;
    }

    private Call create(String platform) throws Exception {
        UUID quote = hold(platform);
        UUID id = UUID.randomUUID();
        tx.executeWithoutResult(status -> {
            new OrderRepository(db).create(id, quotes.lock(quote).orElseThrow(), ORIGIN, "PAYPAL");
            var money = new Money(12000L, "USD");
            paid.onPaymentSucceeded(new PaidBookingService.PaymentSucceeded(UUID.randomUUID(), "BOOKING", id, customer,
                    "PAYPAL", "SUCCEEDED", money, money, "capture-" + id, "merchant", Instant.now(), null, null),
                    UUID.randomUUID().toString());
        });
        assertThat(orders.find(id).orElseThrow().shared()).isTrue();
        Call c = take("create");
        assertThat(c.payload().at("/quote/platformId").asText()).isEqualTo(platform);
        assertThat(c.payload().at("/quote/entityId").asText()).isEqualTo("quote-1");
        assertThat(c.payload().path("gatewayAmount")).isEqualTo(c.payload().path("totalAmount"));
        return c;
    }

    private ObjectNode outcome(Call create, int version, String status) {
        ObjectNode row = json.createObjectNode();
        for (String field : "originPlatformId customerId orderId room provider branch checkIn checkOut totalAmount cpPaymentId".split(" ")) {
            row.set(field, create.payload().get(field));
        }
        row.set("booking", PmsBooking.ref(create.payload().at("/room/platformId").asText(), "remote"));
        return row.put("reservationVersion", version).put("status", status).put("returnStatus", "NOT_REQUIRED")
                .putNull("refundedAmount").put("reviewEligibilityStatus", "NOT_ELIGIBLE").putNull("reviewEligibleFrom")
                .put("propertyTimeZone", "Asia/Bangkok").put("updatedAt", Instant.now().toString());
    }

    private void event(ObjectNode row) {
        tx.executeWithoutResult(status -> messages.receive(OUT + "events", "remote", envelope(OUTCOME, row)));
    }

    @Test
    void releaseReusesQuoteKeyButHasItsOwnOperation() throws Exception {
        UUID quote = hold("platform-sq1-pp");
        tx.executeWithoutResult(status -> booking.release(quotes.lock(quote).orElseThrow(), "CUSTOMER_ABANDONED"));
        var release = take("release");
        assertThat(release.key()).isEqualTo(quote.toString());
        assertThat(messages.outgoing(release).path("type").asText()).isEqualTo("pms.booking.release.request");
        respond(release, data(json.createObjectNode().put("inventoryHoldStatus", "RELEASED")
                .set("quote", release.payload().get("quote"))));
        assertThat(quotes.find(quote).orElseThrow().status()).isEqualTo(QuoteStatus.RELEASED);
    }

    @Test
    void kafkaQuoteResendsKeepIdentityAndAcceptTheFirstDefinitiveReply(@TempDir Path folder) throws Exception {
        Path file = folder.resolve("client.properties");
        Files.writeString(file, """
                security.protocol=SASL_SSL
                sasl.mechanism=SCRAM-SHA-512
                ssl.truststore.location=ca.crt
                """);
        var transport = new PmsTransport(file, tx, dispatch, booking, messages, json);
        String request = IN + "request";
        String response = IN + "response";
        try (var kafka = new KafkaContainer("apache/kafka:4.1.1")) {
            kafka.start();
            var props = new Properties();
            props.put("bootstrap.servers", kafka.getBootstrapServers());
            props.put("group.id", ORIGIN + ".booking");
            props.put("enable.auto.commit", "false");
            props.put("auto.offset.reset", "earliest");
            try (var admin = AdminClient.create(props);
                 var client = new KafkaConsumer<>(props, new StringDeserializer(), new StringDeserializer());
                 var partner = new KafkaConsumer<>(props, new StringDeserializer(), new StringDeserializer());
                 var producer = new KafkaProducer<>(props, new StringSerializer(), new StringSerializer())) {
                admin.createTopics(List.of(new NewTopic(request, 1, (short) 1), new NewTopic(response, 1, (short) 1)))
                        .all().get(30, TimeUnit.SECONDS);
                partner.assign(List.of(new TopicPartition(request, 0)));
                client.assign(List.of(new TopicPartition(response, 0)));
                UUID id = UUID.randomUUID();
                var future = booking.quote(customer, id, "platform-sq1-pp", stay);
                transport.pump(client, producer);
                var info = new org.springframework.boot.actuate.info.Info.Builder();
                transport.contribute(info);
                assertThat(info.build().getDetails().get("pmsBooking")).isEqualTo(
                        java.util.Map.of("group", "platform-14.booking", "assigned", true));
                var first = partner.poll(Duration.ofSeconds(8)).iterator().next();
                var original = json.readTree(first.value());
                assertThat(first.key()).isEqualTo(id.toString());
                db.sql("UPDATE pms_dispatch SET due_at=now()").update();
                transport.pump(client, producer);
                var retry = json.readTree(partner.poll(Duration.ofSeconds(8)).iterator().next().value());
                assertThat(retry.get("correlationId")).isEqualTo(original.get("correlationId"));
                assertThat(retry.get("messageId")).isNotEqualTo(original.get("messageId"));
                assertThat(retry.get("payload")).isEqualTo(original.get("payload"));
                assertThat(retry.path("attempt").asInt()).isEqualTo(2);
                ObjectNode error = json.createObjectNode();
                error.putObject("error").put("code", "ROOM_NOT_AVAILABLE").put("retryable", false);
                var reply = envelope("pms.booking.quote.response", error)
                        .put("correlationId", original.path("correlationId").asText()).put("attempt", 1);
                producer.send(new ProducerRecord<>(response, "wrong-key", reply.toString())).get(8, TimeUnit.SECONDS);
                producer.send(new ProducerRecord<>(response, first.key(), reply.toString())).get(8, TimeUnit.SECONDS);
                for (int i = 0; i < 20 && !future.isDone(); i++) transport.pump(client, producer);
                assertThatThrownBy(() -> future.get(3, TimeUnit.SECONDS)).hasCauseInstanceOf(BookingException.class)
                        .hasMessageContaining("no longer available");
                assertThat(dispatch.due()).isNull();
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"platform-sq1-pp", "platform-sq5-pp"})
    void partnerRuleBoundariesAreCheckedBeforeRequestingAHold(String platform) {
        LocalDate start = stay.checkIn();
        Clock clock = Clock.systemUTC();
        var allowed = new QuoteRequest(UUID.randomUUID(), "room", start, start.plusDays(30), 2, 2, 0, platform);
        assertThat(QuoteService.validate(allowed, clock).quantity()).isEqualTo(2);
        for (String rule : List.of("MAX_NIGHTS", "QUANTITY_EXCEEDS_GUESTS")) {
            var input = new QuoteRequest(UUID.randomUUID(), "room", start,
                    start.plusDays("MAX_NIGHTS".equals(rule) ? 31 : 30), 3, 2, 0, platform);
            assertThatThrownBy(() -> QuoteService.validate(input, clock)).isInstanceOfSatisfying(BookingException.class, ex -> {
                assertThat(ex.code()).isEqualTo("BOOKING_RULE_VIOLATED");
                assertThat(ex.fieldErrors()).containsExactly(new BookingException.FieldError("ruleCode", rule));
            });
        }
        assertThat(dispatch.due()).isNull();
    }

    @Test
    void ruleRefusalIsReplayableWithoutOrder() {
        UUID id = UUID.randomUUID();
        var future = booking.quote(customer, id, "platform-sq5-pp", stay);
        ObjectNode answer = json.createObjectNode();
        answer.putObject("error").put("code", "BOOKING_RULE_VIOLATED").put("ruleCode", "MIN_NIGHTS").put("retryable", false);
        respond(take("quote"), answer);
        assertThatThrownBy(future::join).hasCauseInstanceOf(BookingException.class).hasMessageContaining("MIN_NIGHTS");
        assertThatThrownBy(() -> booking.quote(customer, id, "platform-sq1-pp", stay)).isInstanceOf(BookingException.class);
        assertThat(db.sql("SELECT count(*) FROM booking_order").query(Integer.class).single()).isZero();
    }

    @Test
    void lostCreateGoesToLookupAndOnlyNewerOutcomesApply() throws Exception {
        Call create = create("platform-sq1-pp");
        var original = messages.outgoing(create);
        assertThat(create.topic()).isEqualTo("rs.pms.in.platform-14.request");
        tx.executeWithoutResult(status -> booking.timeout(create));
        Call lookup = take("lookup");
        assertThat(lookup.key()).isEqualTo(create.key());
        assertThat(lookup.payload().path("sourcePlatformId").asText()).isEqualTo("platform-sq1-pp");
        respond(lookup, data(json.createObjectNode().put("orderId", create.key()).put("orderDecision", "UNKNOWN")
                .putNull("booking").putNull("error")));
        assertThat(orders.find(create.businessId()).orElseThrow().status()).isEqualTo(OrderStatus.RECONCILIATION_REQUIRED);
        event(outcome(create, 2, "APPROVED"));
        event(outcome(create, 1, "PENDING"));
        event(outcome(create, 2, "CANCELLED_BY_PROVIDER"));
        var order = orders.find(create.businessId()).orElseThrow();
        assertThat(order.reservationStatus()).isEqualTo("APPROVED");
        assertThat(original.path("attempt").asInt()).isOne();
        var localBinding = new InternalOrderController(new OrderRepository(db), quotes, orders);
        assertThatThrownBy(() -> localBinding.binding(create.key(), order.reservationId()))
                .isInstanceOf(BookingException.class);
        var cancelId = UUID.randomUUID();
        tx.executeWithoutResult(status -> booking.cancel(order, cancelId));
        var cancel = take("cancel");
        assertThat(cancel.key()).isEqualTo("remote");
        respond(cancel, data(json.createObjectNode().put("cancellationId", cancelId.toString())
                .set("booking", outcome(create, 3, "CANCELLED_BY_CUSTOMER"))));
        assertThat(orders.find(create.businessId()).orElseThrow().reservationVersion()).isEqualTo(3);
        verifyNoInteractions(payments);
    }

    @ParameterizedTest
    @ValueSource(strings = {"create", "lookup"})
    void disputedCaptureNeverStartsCompensation(String kind) throws Exception {
        var create = create("platform-sq5-pp");
        if (kind.equals("lookup")) tx.executeWithoutResult(status -> booking.timeout(create));
        var call = kind.equals("lookup") ? take("lookup") : create;
        reject(call, "CAPTURE_ALREADY_USED");
        var order = orders.find(call.businessId()).orElseThrow();
        assertThat(order.status()).isEqualTo(OrderStatus.BOOKING_REJECTED);
        assertThat(order.rejectionCode()).isEqualTo("CAPTURE_ALREADY_USED");
        assertThat(order.compensationOperationId()).isNull();
        assertThat(dispatch.lock(call.id())).isNull();
    }

    private void reject(Call call, String error) {
        var answer = json.createObjectNode().put("orderId", call.key()).put("orderDecision", "REJECTED").putNull("booking");
        answer.putObject("error").put("code", error).put("retryable", false);
        respond(call, data(answer));
    }

    @Test
    void acceptsLookupAndIgnoresAReusedEventId() throws Exception {
        var create = create("platform-sq1-pp");
        var error = json.createObjectNode();
        error.putObject("error").put("code", "FORBIDDEN").put("retryable", false);
        respond(create, error);
        var lookup = take("lookup");
        respond(lookup, data(json.createObjectNode().put("orderId", create.key())
                .put("orderDecision", "ACCEPTED").putNull("error").set("booking", outcome(create, 1, "PENDING"))));
        var event = envelope(OUTCOME, outcome(create, 2, "APPROVED"));
        tx.executeWithoutResult(status -> messages.receive(OUT + "events", "remote", event));
        event.set("payload", outcome(create, 3, "CANCELLED_BY_PROVIDER"));
        tx.executeWithoutResult(status -> messages.receive(OUT + "events", "remote", event));
        assertThat(orders.find(create.businessId()).orElseThrow().reservationStatus()).isEqualTo("APPROVED");
        verifyNoInteractions(payments);
    }

    @Test
    void definitiveRejectionStartsOneCompensation() throws Exception {
        Call create = create("platform-sq1-pp");
        reject(create, "QUOTE_EXPIRED");
        reject(create, "QUOTE_EXPIRED");
        assertThat(orders.find(create.businessId()).orElseThrow().status()).isEqualTo(OrderStatus.COMPENSATION_PENDING);
        assertThat(db.sql("SELECT count(*) FROM booking_status_history WHERE to_status='COMPENSATION_PENDING'")
                .query(Integer.class).single()).isOne();
    }

    private void refund(Call create, String key) {
        refund(create, key, "PROVIDER_CANCELLED");
    }

    private void refund(Call create, String key, String reason) {
        ObjectNode body = outcome(create, 2, "CANCELLED_BY_PROVIDER");
        body.retain("originPlatformId", "customerId", "orderId", "booking", "cpPaymentId", "totalAmount");
        body.set("amount", body.remove("totalAmount"));
        body.put("operation", "REFUND").put("operationId", key).put("reasonCode", reason);
        var request = envelope(REFUND + ".request", body).put("attempt", 1).put("correlationId", UUID.randomUUID().toString());
        tx.executeWithoutResult(status -> messages.receive(OUT + "request", key, request));
    }

    @Test
    void v8BackfillsOneReasonForExistingV7Aliases() throws Exception {
        Call create = create("platform-sq5-pp");
        event(outcome(create, 1, "APPROVED"));
        refund(create, "A");
        refund(create, "B");
        var ds = new DriverManagerDataSource(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword());
        Flyway.configure().dataSource(ds).schemas("upgrade_v7").target("7").load().migrate();
        db.sql("INSERT INTO upgrade_v7.booking_quote SELECT * FROM booking_quote").update();
        db.sql("INSERT INTO upgrade_v7.booking_order SELECT * FROM booking_order").update();
        db.sql("""
                INSERT INTO upgrade_v7.pms_refund(payment_id, order_id, status)
                SELECT payment_id, order_id, status FROM pms_refund
                """).update();
        db.sql("INSERT INTO upgrade_v7.pms_refund_id SELECT * FROM pms_refund_id").update();
        Flyway.configure().dataSource(ds).schemas("upgrade_v7").load().migrate();
        assertThat(db.sql("""
                SELECT reason_code FROM upgrade_v7.pms_refund JOIN upgrade_v7.pms_refund_id USING (payment_id)
                WHERE status='PENDING'
                """).query(String.class).list()).containsExactly("PROVIDER_CANCELLED", "PROVIDER_CANCELLED");
    }

    @Test
    void invalidPmsRequestGetsOneCorrelatedErrorAndNoRefund() throws Exception {
        Call create = create("platform-sq1-pp");
        event(outcome(create, 1, "CANCELLED_BY_PROVIDER"));
        var body = outcome(create, 1, "CANCELLED_BY_PROVIDER");
        body.set("amount", body.remove("totalAmount"));
        body.put("operationId", "key").put("operation", "REFUND").put("reasonCode", "PROVIDER_CANCELLED");
        var msg = envelope(REFUND + ".request", body).put("contractVersion", "2.0")
                .put("correlationId", "corr").put("attempt", 2);
        tx.executeWithoutResult(status -> {
            messages.receive(OUT + "request", "key", msg);
            messages.receive(OUT + "request", "key", msg);
            messages.receive(OUT + "events", "key", msg.deepCopy().put("messageId", "event").put("type", OUTCOME));
            messages.receive(IN + "response", "key", msg.deepCopy().put("messageId", "response")
                    .put("type", "pms.booking.create.response"));
            messages.receive(OUT + "request", "key", msg.deepCopy().put("messageId", "other")
                    .put("sourcePlatformId", "platform-sq1-pp"));
        });
        Call ack = take(ACK);
        assertThat(ack.key()).isEqualTo("key");
        assertThat(ack.topic()).isEqualTo(OUT + "response");
        var response = messages.outgoing(ack);
        assertThat(response.path("attempt").asInt()).isEqualTo(2);
        assertThat(response.path("correlationId").asText()).isEqualTo("corr");
        assertThat(response.at("/payload/error/code").asText()).isEqualTo("VALIDATION_ERROR");
        assertThat(response.at("/payload/error/retryable").asBoolean(true)).isFalse();
        assertThat(dispatch.due()).isNull();
        assertThat(db.sql("SELECT count(*) FROM pms_refund").query(Integer.class).single()).isZero();
        refunds.runDue();
        verifyNoInteractions(payments);
    }

    private boolean resume(UUID payment, long version, String operation) {
        return db.sql("SELECT resume_pms_refund(?,?,?,?)")
                .params(payment, version, operation, "verified ticket").query(Boolean.class).single();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void conflictingSnapshotHoldsAllAliasesUntilOperatorVerification(boolean workerFirst) throws Exception {
        Call create = create("platform-sq1-pp");
        UUID payment = orders.find(create.businessId()).orElseThrow().paymentId();
        event(outcome(create, 1, "APPROVED"));
        refund(create, "A");
        assertThat(messages.outgoing(take(ACK)).at("/payload/data/status").asText()).isEqualTo("PENDING");
        event(outcome(create, 2, "CANCELLED_BY_CUSTOMER"));
        if (workerFirst) refunds.runDue();
        refund(create, "B", "CUSTOMER_CANCELLED");
        refund(create, "A");
        for (int i = 0; i < 2; i++) {
            var ack = messages.outgoing(take(ACK));
            assertThat(ack.at("/payload/data/status").asText()).isEqualTo("UNKNOWN_REQUIRES_RECONCILIATION");
            assertThat(ack.at("/payload/data/failureCode").asText()).isEqualTo("PAYMENT_MISMATCH");
        }
        db.sql("UPDATE pms_refund SET due_at=now()").update();
        refunds.runDue();
        assertThat(db.sql("SELECT due_at <= now() FROM pms_refund").query(Boolean.class).single()).isTrue();
        assertThat(db.sql("SELECT count(*) FROM pms_dispatch WHERE kind=?").param(RESULT)
                .query(Integer.class).single()).isZero();
        assertThat(db.sql("SELECT resume_pms_refund(?, 2, 'B', '  ')").param(payment)
                .query(Boolean.class).single()).isFalse();
        assertThat(resume(payment, 1, "B")).isFalse();
        assertThat(resume(payment, 2, "A")).isFalse();
        verifyNoInteractions(payments);
        assertThat(resume(payment, 2, "B")).isTrue();
        assertThat(resume(payment, 2, "B")).isFalse();
        when(payments.refund(any(), any(), any(), any(), eq("PMS_CANCELLATION")))
                .thenReturn(new PaymentRefunds.RefundOutcome(PaymentRefunds.Outcome.SUCCEEDED, "one", null));
        refunds.runDue();
        refunds.runDue();
        verify(payments).refund(eq(payment), eq("pms-" + payment), eq(create.businessId()), any(), eq("PMS_CANCELLATION"));
        assertThat(db.sql("SELECT kafka_key FROM pms_dispatch WHERE kind=? AND payload->>'providerOperationReference'='one'")
                .param(RESULT).query(String.class).list()).containsExactlyInAnyOrder("A", "B");
    }

    @Test
    void knownCancellationRejectsWrongReasonBeforeReservation() throws Exception {
        Call create = create("platform-sq5-pp");
        event(outcome(create, 1, "CANCELLED_BY_CUSTOMER"));
        refund(create, "wrong");
        assertThat(messages.outgoing(take(ACK)).at("/payload/error/code").asText()).isEqualTo("PAYMENT_MISMATCH");
        assertThat(db.sql("SELECT count(*) FROM pms_refund").query(Integer.class).single()).isZero();
        refund(create, "right", "CUSTOMER_CANCELLED");
        assertThat(messages.outgoing(take(ACK)).at("/payload/data/status").asText()).isEqualTo("PENDING");
        verifyNoInteractions(payments);
    }

    @Test
    void requestBeforeCancellationWaitsAndUnknownReusesTheOriginalRefund() throws Exception {
        Call create = create("platform-sq5-pp");
        event(outcome(create, 1, "PENDING"));
        refund(create, "requested");
        refunds.runDue();
        verifyNoInteractions(payments);
        event(outcome(create, 2, "CANCELLED_BY_PROVIDER"));
        when(payments.refund(any(), any(), any(), any(), eq("PMS_CANCELLATION")))
                .thenReturn(new PaymentRefunds.RefundOutcome(PaymentRefunds.Outcome.PENDING, null, null))
                .thenReturn(new PaymentRefunds.RefundOutcome(PaymentRefunds.Outcome.SUCCEEDED, "one", null));
        db.sql("UPDATE pms_refund SET due_at=now()").update();
        refunds.runDue();
        refund(create, "linked");
        db.sql("UPDATE pms_refund SET due_at=now()").update();
        refunds.runDue();
        UUID payment = orders.find(create.businessId()).orElseThrow().paymentId();
        verify(payments, times(2)).refund(eq(payment), eq("pms-" + payment), eq(create.businessId()), any(), eq("PMS_CANCELLATION"));
        assertThat(db.sql("SELECT count(*) FROM pms_dispatch WHERE kind=? AND payload->>'providerOperationReference'='one'")
                .param(RESULT).query(Integer.class).single()).isEqualTo(2);
    }

    @Test
    void concurrentAliasesAndReplaysShareOneRefundPerCaptureAcrossProviders() throws Exception {
        Call first = create("platform-sq1-pp");
        event(outcome(first, 2, "CANCELLED_BY_PROVIDER"));
        Call second = create("platform-sq5-pp");
        event(outcome(second, 2, "CANCELLED_BY_PROVIDER"));
        when(payments.refund(any(), any(), any(), any(), eq("PMS_CANCELLATION")))
                .thenReturn(new PaymentRefunds.RefundOutcome(PaymentRefunds.Outcome.SUCCEEDED, "psp-result", null));
        CompletableFuture.allOf(CompletableFuture.runAsync(() -> refund(first, "same")),
                CompletableFuture.runAsync(() -> refund(first, "other"))).get(10, TimeUnit.SECONDS);
        refund(second, "same");
        refunds.runDue();
        refunds.runDue();
        refund(first, "same");
        refund(first, "after");
        ObjectNode modified = first.payload().deepCopy();
        ((ObjectNode) modified.path("totalAmount")).put("amount", 1);
        refund(new Call(first.id(), first.kind(), first.businessId(), first.key(), modified, 1), "same");
        assertThat(db.sql("SELECT count(*) FROM pms_dispatch WHERE payload#>>'{payload,error,code}'='IDEMPOTENCY_CONFLICT'")
                .query(Integer.class).single()).isOne();
        refunds.runDue();
        verify(payments, times(2)).refund(any(), any(), any(), any(), eq("PMS_CANCELLATION"));
        assertThat(db.sql("SELECT count(*) FROM pms_refund_id").query(Integer.class).single()).isEqualTo(4);
        assertThat(db.sql("SELECT count(*) FROM pms_dispatch WHERE kind=? AND payload->>'providerOperationReference'='psp-result'")
                .param(RESULT).query(Integer.class).single()).isEqualTo(5);
        var ack = take(ACK);
        assertThat(ack.topic()).isEqualTo(OUT + "response");
        assertThat(messages.outgoing(ack).at("/payload/data/operationId").asText()).isEqualTo(ack.key());
    }
}
