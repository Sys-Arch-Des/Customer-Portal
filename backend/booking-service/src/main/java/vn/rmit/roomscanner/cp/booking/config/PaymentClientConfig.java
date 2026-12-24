package vn.rmit.roomscanner.cp.booking.config;

import java.net.URI;
import java.net.http.HttpClient;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cloud.client.loadbalancer.DeferringLoadBalancerInterceptor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/** RestClient for Payment Service. {@code http://payment-service} resolves through Eureka unless disabled. */
@Configuration
public class PaymentClientConfig {

    @Bean
    RestClient paymentRestClient(BookingProperties properties, RestClient.Builder builder,
                                 ObjectProvider<DeferringLoadBalancerInterceptor> loadBalancer) {
        BookingProperties.Payment payment = properties.payment();
        JdkClientHttpRequestFactory requests = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(payment.timeout()).build());
        requests.setReadTimeout(payment.timeout());
        // Boot's builder carries the service ObjectMapper (ISO instants, JavaTimeModule).
        builder.baseUrl(payment.baseUrl().toString()).requestFactory(requests);
        if (payment.loadBalanced()) {
            builder.requestInterceptor(loadBalancer.getObject());
        }
        return builder.build();
    }

    /** Identity's internal contact read for PP-04 {@code customerEmail} (M2-30). Short timeouts: it runs in a job. */
    @Bean
    RestClient identityRestClient(BookingProperties properties, RestClient.Builder builder,
                                  ObjectProvider<DeferringLoadBalancerInterceptor> loadBalancer) {
        return internalClient(properties.identity().baseUrl(), properties.identity().loadBalanced(), builder, loadBalancer);
    }

    @Bean
    RestClient ratingRestClient(BookingProperties properties, RestClient.Builder builder,
                                ObjectProvider<DeferringLoadBalancerInterceptor> loadBalancer) {
        return internalClient(properties.rating().baseUrl(), properties.rating().loadBalanced(), builder, loadBalancer);
    }

    private RestClient internalClient(URI url, boolean balanced, RestClient.Builder builder,
                                      ObjectProvider<DeferringLoadBalancerInterceptor> loadBalancer) {
        JdkClientHttpRequestFactory requests = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(2)).build());
        requests.setReadTimeout(java.time.Duration.ofSeconds(3));
        RestClient.Builder copy = builder.clone().baseUrl(url.toString()).requestFactory(requests);
        if (balanced) {
            copy.requestInterceptor(loadBalancer.getObject());
        }
        return copy.build();
    }
}
