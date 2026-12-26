package vn.rmit.roomscanner.cp.notification.mail;

import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Component;

import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.InternalCalls;

/** CP-only Kafka identity.contact request/reply. */
@Component
public class CustomerContacts {
    private record Contact(String email) {
    }

    private final InternalCalls calls;
    private final EnvelopeCodec codec;

    public CustomerContacts(InternalCalls calls, EnvelopeCodec codec) {
        this.calls = calls;
        this.codec = codec;
    }

    // Throws {@link MailFailure}: permanent for an unknown customer, temporary when Identity gives no answer.
    public String emailOf(UUID customerId) {
        Contact contact;
        try {
            contact = calls.call(InternalCalls.CONTACT, customerId.toString(), Map.of("customerId", customerId))
                    .read(codec, Contact.class);
        } catch (InternalCalls.Refusal e) {
            throw new MailFailure("Identity refused contact lookup", e.status != 404);
        } catch (RuntimeException unavailable) {
            throw new MailFailure("Identity unreachable", true);
        }
        if (contact == null || contact.email() == null || contact.email().isBlank()) {
            throw new MailFailure("Identity returned no email", true);
        }
        return contact.email();
    }
}
