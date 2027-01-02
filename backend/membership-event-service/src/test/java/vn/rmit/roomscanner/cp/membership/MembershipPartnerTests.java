package vn.rmit.roomscanner.cp.membership;

import static org.assertj.core.api.Assertions.assertThat;
import static vn.rmit.roomscanner.cp.messaging.KafkaOperations.CP_04_MEMBERSHIP;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import com.fasterxml.jackson.databind.JsonNode;

import vn.rmit.roomscanner.cp.membership.domain.MembershipPlan;
import vn.rmit.roomscanner.cp.membership.messaging.CustomerEventListener;
import vn.rmit.roomscanner.cp.membership.messaging.MembershipRequests;
import vn.rmit.roomscanner.cp.membership.repository.CustomerRepository;
import vn.rmit.roomscanner.cp.membership.repository.MembershipRepository;
import vn.rmit.roomscanner.cp.membership.service.MembershipService;
import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;

// CP-04 with the real database: Identity's event makes a customer known, and PP gets the current membership.
@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false"})
class MembershipPartnerTests extends MembershipTestDatabase {

    @Autowired
    private CustomerEventListener identity;

    @Autowired
    private MembershipService service;

    @Autowired
    private CustomerRepository customers;

    @Autowired
    private MembershipRepository memberships;

    @Autowired
    private EnvelopeCodec codec;

    @Autowired
    private JdbcTemplate jdbc;

    private final UUID customer = UUID.randomUUID();
    private JsonNode reply;

    @Test
    void anActivatedCustomerIsStandardHoweverOftenItIsAnnounced() {
        String event = activated(customer);

        identity.onMessage(event);
        identity.onMessage(event);
        identity.onMessage(activated(customer));

        assertThat(jdbc.queryForObject("SELECT count(*) FROM membership_customer WHERE customer_id = ?",
                Integer.class, customer)).isEqualTo(1);
        KafkaEnvelope<?> request = ask(Map.of("customerId", customer));
        assertThat(reply.path("type").asText()).isEqualTo("membership.get.response");
        assertThat(reply.path("correlationId").asText()).isEqualTo(request.correlationId());
        assertThat(reply.at("/payload/data/customerId").asText()).isEqualTo(customer.toString());
        assertThat(reply.at("/payload/data/membership").asText()).isEqualTo("STANDARD");
        assertThat(reply.at("/payload/data/premiumUntil").isTextual()).isFalse();
    }

    @Test
    void aPaidCustomerIsPremiumUntilTheEndOfThePeriod() {
        MembershipPlan plan = memberships.findPlanOnSale(MembershipPlan.PREMIUM_ANNUAL).orElseThrow();
        Instant start = Instant.now().truncatedTo(ChronoUnit.SECONDS).minusSeconds(60);
        UUID purchase = UUID.randomUUID();
        memberships.insertPending(purchase, customer, plan);
        memberships.activate(purchase, UUID.randomUUID(), start, plan.periodEnd(start));

        ask(Map.of("customerId", customer));

        assertThat(reply.at("/payload/data/membership").asText()).isEqualTo("PREMIUM");
        assertThat(reply.at("/payload/data/premiumUntil").asText()).isEqualTo(plan.periodEnd(start).toString());
    }

    @Test
    void anUnknownCustomerIsNotFoundAndAMissingIdIsInvalid() {
        ask(Map.of("customerId", UUID.randomUUID()));
        assertError("CUSTOMER_NOT_FOUND");

        ask(Map.of("customerId", "c-9"));
        assertError("CUSTOMER_NOT_FOUND");

        ask(Map.of());
        assertError("VALIDATION_ERROR");
    }

    @Test
    void unusableMessagesAreSkipped() {
        identity.onMessage("not json");
        identity.onMessage(codec.encode(KafkaEnvelope.event("customer.activated", "c-1",
                Map.of("customerId", customer))));
        identity.onMessage(codec.encode(KafkaEnvelope.event("customer.deleted", "c-1",
                Map.of("customerId", customer, "activatedAt", "2026-12-26T03:00:00Z"))));
        assertThat(customers.exists(customer)).isFalse();

        requests().onRequest(record("not json"));
        requests().onRequest(record(codec.encode(KafkaEnvelope.request("another.request", Map.of()))));
        assertThat(reply).isNull();
    }

    private KafkaEnvelope<?> ask(Map<String, ?> payload) {
        KafkaEnvelope<?> request = KafkaEnvelope.request(CP_04_MEMBERSHIP.requestType(), payload);
        requests().onRequest(record(codec.encode(request)));
        return request;
    }

    private MembershipRequests requests() {
        return new MembershipRequests(codec, (topic, key, envelope) -> {
            assertThat(topic).isEqualTo("rs.cp.customer.response");
            reply = codec.toTree(envelope);
            return CompletableFuture.completedFuture(null);
        }, service, customers);
    }

    private static ConsumerRecord<String, String> record(String json) {
        return new ConsumerRecord<>(CP_04_MEMBERSHIP.requestTopic(), 0, 0, "key", json);
    }

    private String activated(UUID customerId) {
        return codec.encode(KafkaEnvelope.event("customer.activated", customerId.toString(),
                Map.of("customerId", customerId, "activatedAt", "2026-12-26T03:00:00Z")));
    }

    private void assertError(String code) {
        assertThat(reply.at("/payload/error/code").asText()).isEqualTo(code);
        assertThat(reply.at("/payload/error/retryable").asBoolean()).isFalse();
    }
}