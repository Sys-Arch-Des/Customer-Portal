package vn.rmit.roomscanner.cp.booking.service;

import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Component;

import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.InternalCalls;

/** CP-only Kafka identity.contact request/reply. */
@Component
public class CustomerContacts {

    /** Identity gave no email this time; try again later. */
    public static final class ContactUnavailable extends RuntimeException {
        ContactUnavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private record Contact(String email) {
    }

    private final InternalCalls calls;
    private final EnvelopeCodec codec;

    public CustomerContacts(InternalCalls calls, EnvelopeCodec codec) {
        this.calls = calls;
        this.codec = codec;
    }

    public String emailOf(UUID customerId) {
        Contact contact;
        try {
            contact = calls.call(InternalCalls.CONTACT, customerId.toString(), Map.of("customerId", customerId))
                    .read(codec, Contact.class);
        } catch (RuntimeException unavailable) {
            throw new ContactUnavailable("Identity gave no contact", unavailable);
        }
        if (contact == null || contact.email() == null || contact.email().isBlank()) {
            throw new ContactUnavailable("Identity returned no email", null);
        }
        return contact.email();
    }
}
