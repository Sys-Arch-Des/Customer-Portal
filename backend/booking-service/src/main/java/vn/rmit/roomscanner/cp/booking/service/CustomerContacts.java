package vn.rmit.roomscanner.cp.booking.service;

import java.util.UUID;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Reads a customer's current email from Identity ({@code GET /internal/v1/customers/{id}/contact}) when PP-04 is
 * sent. PP shows it to the receptionist (PP v0.6 §4.5). Booking never stores it apart from the PP-04 payload that is
 * resent unchanged.
 */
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

    private final RestClient identity;

    public CustomerContacts(@Qualifier("identityRestClient") RestClient identity) {
        this.identity = identity;
    }

    public String emailOf(UUID customerId) {
        Contact contact;
        try {
            contact = identity.get().uri("/internal/v1/customers/{customerId}/contact", customerId)
                    .retrieve().body(Contact.class);
        } catch (RestClientException | IllegalArgumentException | IllegalStateException unavailable) {
            // IllegalArgumentException/IllegalStateException: no Identity instance registered in Eureka.
            throw new ContactUnavailable("Identity gave no contact: " + unavailable.getClass().getSimpleName(),
                    unavailable);
        }
        if (contact == null || contact.email() == null || contact.email().isBlank()) {
            throw new ContactUnavailable("Identity returned no email", null);
        }
        return contact.email();
    }
}
