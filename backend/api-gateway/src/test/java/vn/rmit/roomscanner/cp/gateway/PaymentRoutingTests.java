package vn.rmit.roomscanner.cp.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import com.sun.net.httpserver.HttpServer;

import reactor.core.publisher.Mono;
import vn.rmit.roomscanner.cp.gateway.auth.RevocationCheck;
import vn.rmit.roomscanner.cp.gateway.auth.TestTokens;

/** PayPal reaches Payment's callbacks without a customer token; nobody reaches {@code /internal/**}. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "eureka.client.enabled=false",
        "spring.data.redis.port=1"
})
class PaymentRoutingTests {
    private static final List<String> paymentCalls = new CopyOnWriteArrayList<>();
    private static final HttpServer payment = startPayment();

    private static HttpServer startPayment() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                String userId = exchange.getRequestHeaders().getFirst("X-User-Id");
                String key = exchange.getRequestHeaders().getFirst("Idempotency-Key");
                paymentCalls.add(exchange.getRequestMethod() + " " + exchange.getRequestURI() + " as "
                        + (userId == null ? "guest" : userId) + (key == null ? "" : " key " + key));
                byte[] body = "ok".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @DynamicPropertySource
    static void paymentInstance(DynamicPropertyRegistry registry) {
        registry.add("spring.cloud.discovery.client.simple.instances.payment-service[0].uri",
                () -> "http://127.0.0.1:" + payment.getAddress().getPort());
    }

    @AfterAll
    static void stopPayment() {
        payment.stop(0);
    }

    @TestConfiguration
    static class NothingRevoked {
        @Bean
        @Primary
        RevocationCheck nothingRevoked() {
            return sid -> Mono.just(false);
        }
    }

    @Autowired
    private WebTestClient client;

    @BeforeEach
    void resetCalls() {
        paymentCalls.clear();
    }

    @Test
    void payPalReturnAndWebhookReachPaymentWithoutAToken() {
        client.get().uri("/api/v1/payment-callbacks/paypal/return?token=ORDER-1&PayerID=BUYER")
                .header("X-User-Id", "spoofed")
                .exchange()
                .expectStatus().isOk();
        client.post().uri("/api/v1/payment-callbacks/paypal/webhook")
                .contentType(MediaType.APPLICATION_JSON).bodyValue("{\"id\":\"WH-1\"}")
                .exchange()
                .expectStatus().isOk();

        assertThat(paymentCalls).containsExactly(
                "GET /api/v1/payment-callbacks/paypal/return?token=ORDER-1&PayerID=BUYER as guest",
                "POST /api/v1/payment-callbacks/paypal/webhook as guest");
    }

    @Test
    void aNewPaymentAttemptReachesPaymentNotBookingWithTheCustomerAndKey() {
        client.post().uri("/api/v1/bookings/o-1/payment-attempts").header("Idempotency-Key", "retry-key-1")
                .exchange()
                .expectStatus().isUnauthorized();
        client.post().uri("/api/v1/bookings/o-1/payment-attempts")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.valid())
                .header("Idempotency-Key", "retry-key-1")
                .contentType(MediaType.APPLICATION_JSON).bodyValue("{\"paymentProvider\":\"PAYPAL\"}")
                .exchange()
                .expectStatus().isOk();

        // HTTP-30 (contract §8.4): Payment's route wins over the general /api/v1/bookings/** Booking route.
        assertThat(paymentCalls).containsExactly(
                "POST /api/v1/bookings/o-1/payment-attempts as " + TestTokens.USER_ID + " key retry-key-1");
    }

    @Test
    void paymentStatusNeedsACustomerToken() {
        client.get().uri("/api/v1/payments/pay-1").exchange().expectStatus().isUnauthorized();
        client.get().uri("/api/v1/payments/pay-1")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.valid())
                .exchange()
                .expectStatus().isOk();

        assertThat(paymentCalls).containsExactly("GET /api/v1/payments/pay-1 as " + TestTokens.USER_ID);
    }

    @Test
    void theInternalCheckoutRouteIsNotExposed() {
        client.post().uri("/internal/v1/booking-payments")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.valid())
                .contentType(MediaType.APPLICATION_JSON).bodyValue("{}")
                .exchange()
                .expectStatus().isNotFound();

        assertThat(paymentCalls).isEmpty();
    }
}
