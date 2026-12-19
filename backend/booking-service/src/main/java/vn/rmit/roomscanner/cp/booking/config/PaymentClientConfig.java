package vn.rmit.roomscanner.cp.booking.config;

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
}
