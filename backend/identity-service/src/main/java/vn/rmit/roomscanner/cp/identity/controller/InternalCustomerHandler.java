package vn.rmit.roomscanner.cp.identity.controller;

import java.util.UUID;

import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import vn.rmit.roomscanner.cp.identity.error.ApiException;
import vn.rmit.roomscanner.cp.identity.service.CustomerProfileService;
import vn.rmit.roomscanner.cp.messaging.InternalCalls;
import vn.rmit.roomscanner.cp.messaging.InternalResponder;

@Component
public class InternalCustomerHandler {
    public record Contact(String email) {
    }

    private final CustomerProfileService profiles;

    private final InternalResponder rpc;

    public InternalCustomerHandler(InternalResponder rpc, CustomerProfileService profiles) {
        this.rpc = rpc;
        this.profiles = profiles;
    }

    // {@code 404 CUSTOMER_NOT_FOUND} for an unknown ID.
    public Contact contact(UUID customerId) {
        return new Contact(profiles.email(customerId));
    }

    @KafkaListener(topics = "rs.cp.identity.contact.request", groupId = "rs.cp.identity.internal",
            autoStartup = "${cp.internal.enabled:true}")
    public void onContact(String raw) {
        rpc.handle(raw, InternalCalls.CONTACT, body -> {
            try {
                return rpc.ok(contact(UUID.fromString(body.path("customerId").asText())));
            } catch (ApiException e) {
                return rpc.error(e.status().value(), e.toResponse().error().code(), e.getMessage());
            }
        });
    }
}
