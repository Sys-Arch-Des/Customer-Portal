package vn.rmit.roomscanner.cp.payment.config;

import java.net.http.HttpClient;
import java.time.Clock;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.client.loadbalancer.DeferringLoadBalancerInterceptor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.client.RestClient;

/** PayPal REST client, clock and the expiry sweep. */
@Configuration
@EnableScheduling
@EnableConfigurationProperties({PaymentProperties.class, ReconciliationProperties.class, ProviderAccountProperties.class})
public class PaymentConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    /** Direct HTTPS client for PayPal (never load balanced). Short timeouts: a slow reply is an unknown outcome. */
    @Bean
    RestClient paypalRestClient(PaymentProperties properties, RestClient.Builder builder) {
        PaymentProperties.PayPal paypal = properties.paypal();
        JdkClientHttpRequestFactory requests = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(paypal.connectTimeout()).build());
        requests.setReadTimeout(paypal.readTimeout());
        return builder.baseUrl(paypal.baseUrl().toString()).requestFactory(requests).build();
    }

    /** Vietcombank's public rate list (D28), read in the background only. */
    @Bean
    RestClient vietcombankRestClient(PaymentProperties properties, RestClient.Builder builder) {
        PaymentProperties.Vietcombank bank = properties.fx().vietcombank();
        JdkClientHttpRequestFactory requests = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(bank.timeout())
                        .followRedirects(HttpClient.Redirect.NORMAL).build());
        requests.setReadTimeout(bank.timeout());
        return builder.requestFactory(requests).build();
    }

    /** Booking's internal quote read (HTTP-28 for a booking). {@code http://booking-service} resolves through Eureka. */
    @Bean
    RestClient bookingRestClient(PaymentProperties properties, RestClient.Builder builder,
                                 ObjectProvider<DeferringLoadBalancerInterceptor> loadBalancer) {
        PaymentProperties.Booking booking = properties.booking();
        JdkClientHttpRequestFactory requests = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(booking.timeout()).build());
        requests.setReadTimeout(booking.timeout());
        builder.baseUrl(booking.baseUrl().toString()).requestFactory(requests);
        if (booking.loadBalanced()) {
            builder.requestInterceptor(loadBalancer.getObject());
        }
        return builder.build();
    }
}
