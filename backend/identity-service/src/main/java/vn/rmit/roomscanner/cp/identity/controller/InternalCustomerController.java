package vn.rmit.roomscanner.cp.identity.controller;

import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import vn.rmit.roomscanner.cp.identity.service.CustomerProfileService;

/*Service-to-service read of a customer's current email. Notification calls it when it sends a booking email
 * (CP contract §8.16). Reached through Eureka only; the Gateway has no {@code /internal/**} route.
 */
@RestController
public class InternalCustomerController {
    public record Contact(String email) {
    }

    private final CustomerProfileService profiles;

    public InternalCustomerController(CustomerProfileService profiles) {
        this.profiles = profiles;
    }

    // {@code 404 CUSTOMER_NOT_FOUND} for an unknown ID.
    @GetMapping("/internal/v1/customers/{customerId}/contact")
    public Contact contact(@PathVariable UUID customerId) {
        return new Contact(profiles.email(customerId));
    }
}
