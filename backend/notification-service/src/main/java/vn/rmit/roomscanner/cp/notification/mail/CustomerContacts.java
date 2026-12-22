package vn.rmit.roomscanner.cp.notification.mail;

import java.time.Duration;
import java.util.UUID;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.client.loadbalancer.DeferringLoadBalancerInterceptor;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/* Reads a customer's current email from Identity when an email is sent (contract §8.16). It is not stored here,
 * because the customer can change it. {@code http://identity-service} resolves through Eureka unless disabled.
 */
@Component
public class CustomerContacts {
    private record Contact(String email) {
    }

    private final RestClient identity;

    public CustomerContacts(RestClient.Builder builder, @Value("${cp.notification.identity.url}") String url,
                            @Value("${cp.notification.identity.load-balanced}") boolean loadBalanced,
                            ObjectProvider<DeferringLoadBalancerInterceptor> loadBalancer) {
        SimpleClientHttpRequestFactory timeouts = new SimpleClientHttpRequestFactory();
        timeouts.setConnectTimeout(Duration.ofSeconds(2));
        timeouts.setReadTimeout(Duration.ofSeconds(3));
        builder.baseUrl(url).requestFactory(timeouts);
        if (loadBalanced) {
            builder.requestInterceptor(loadBalancer.getObject());
        }
        this.identity = builder.build();
    }

    // Throws {@link MailFailure}: permanent for an unknown customer, temporary when Identity gives no answer.
    public String emailOf(UUID customerId) {
        Contact contact;
        try {
            contact = identity.get().uri("/internal/v1/customers/{customerId}/contact", customerId)
                    .retrieve().body(Contact.class);
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            throw new MailFailure("Identity HTTP " + status, status != 404);
        } catch (RestClientException | IllegalArgumentException | IllegalStateException e) {
            // The load balancer throws IllegalArgumentException when Eureka has no Identity instance.
            throw new MailFailure("Identity unreachable", true);
        }
        if (contact == null || contact.email() == null || contact.email().isBlank()) {
            throw new MailFailure("Identity returned no email", true);
        }
        return contact.email();
    }
}
