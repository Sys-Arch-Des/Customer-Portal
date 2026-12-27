package vn.rmit.roomscanner.cp.membership.messaging;

import static vn.rmit.roomscanner.cp.messaging.KafkaOperations.CP_04_MEMBERSHIP;

import java.time.Instant;
import java.util.UUID;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;

import vn.rmit.roomscanner.cp.membership.dto.Memberships.MembershipView;
import vn.rmit.roomscanner.cp.membership.repository.CustomerRepository;
import vn.rmit.roomscanner.cp.membership.service.MembershipService;
import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.messaging.ReplyError;
import vn.rmit.roomscanner.cp.messaging.ReplyPayload;
import vn.rmit.roomscanner.cp.messaging.requestreply.EnvelopeSender;

/* CP-04: tells PP the membership a customer has at the time of the request. It reads only {@code membership_db}, so
 * the answer stays inside PP's 2 s budget (D24).
 */
@Component
public class MembershipRequests {
    //CP-04 {@code data}. {@code premiumUntil} is null for a Standard customer.
    public record CustomerMembership(String customerId, String membership, Instant premiumUntil) {
    }

    private static final Logger log = LoggerFactory.getLogger(MembershipRequests.class);

    private final EnvelopeCodec codec;
    private final EnvelopeSender sender;
    private final MembershipService memberships;
    private final CustomerRepository customers;

    public MembershipRequests(EnvelopeCodec codec, EnvelopeSender sender, MembershipService memberships,
                              CustomerRepository customers) {
        this.codec = codec;
        this.sender = sender;
        this.memberships = memberships;
        this.customers = customers;
    }

    @KafkaListener(id = "membership-requests", groupId = "${spring.kafka.consumer.group-id}",
            topics = "#{T(vn.rmit.roomscanner.cp.messaging.KafkaOperations).CP_04_MEMBERSHIP.requestTopic()}")
    public void onRequest(ConsumerRecord<String, String> record) {
        KafkaEnvelope<JsonNode> request;
        try {
            request = codec.decode(record.value());
        } catch (EnvelopeCodec.InvalidEnvelopeException invalid) {
            log.warn("Skipped an unreadable CP-04 request at partition {} offset {}: {}", record.partition(),
                    record.offset(), invalid.getMessage());
            return;
        }
        if (!CP_04_MEMBERSHIP.requestType().equals(request.type())) {
            log.warn("Skipped unknown type {} on {}", request.type(), record.topic());
            return;
        }
        // The offset is committed only after the reply reached Kafka.
        sender.send(CP_04_MEMBERSHIP.replyTopic(), record.key(),
                request.reply(CP_04_MEMBERSHIP.replyType(), answer(request.payload()))).join();
    }

    private ReplyPayload<CustomerMembership> answer(JsonNode payload) {
        String id = payload.path("customerId").asText("");
        if (id.isBlank()) {
            return ReplyPayload.failed(new ReplyError("VALIDATION_ERROR", "customerId is required.", false));
        }
        UUID customerId;
        try {
            customerId = UUID.fromString(id);
        } catch (IllegalArgumentException notOurs) {
            return unknown();
        }
        try {
            MembershipView view = memberships.current(customerId);
            // A paid year proves the customer exists, even if Identity's event is still on its way.
            if (view.premiumUntil() == null && !customers.exists(customerId)) {
                return unknown();
            }
            return ReplyPayload.ok(new CustomerMembership(id, view.membership(), view.premiumUntil()));
        } catch (RuntimeException failure) {
            log.warn("CP-04 read failed: {}", failure.toString());
            return ReplyPayload.failed(new ReplyError("TEMPORARILY_UNAVAILABLE",
                    "Membership is temporarily unavailable.", true));
        }
    }

    private static ReplyPayload<CustomerMembership> unknown() {
        return ReplyPayload.failed(new ReplyError("CUSTOMER_NOT_FOUND", "This customer does not exist.", false));
    }
}
