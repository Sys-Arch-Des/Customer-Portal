package vn.rmit.roomscanner.cp.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import com.sun.net.httpserver.HttpServer;

import reactor.core.publisher.Mono;
import vn.rmit.roomscanner.cp.gateway.auth.RevocationCheck;
import vn.rmit.roomscanner.cp.gateway.auth.TestTokens;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "eureka.client.enabled=false",
        "spring.data.redis.port=1"
})
class JweRoutingTests {
    private static final AtomicInteger identityCalls = new AtomicInteger();
    private static final HttpServer identity = startEchoIdentity();

    private static HttpServer startEchoIdentity() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                identityCalls.incrementAndGet();
                String userId = exchange.getRequestHeaders().getFirst("X-User-Id");
                byte[] body = (userId == null ? "guest" : userId).getBytes(StandardCharsets.UTF_8);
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
    static void identityInstance(DynamicPropertyRegistry registry) {
        registry.add("spring.cloud.discovery.client.simple.instances.identity-service[0].uri",
                () -> "http://127.0.0.1:" + identity.getAddress().getPort());
    }

    @AfterAll
    static void stopEchoIdentity() {
        identity.stop(0);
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
        identityCalls.set(0);
    }

    @Test
    void spoofedUserIdWithoutATokenNeverReachesTheService() {
        client.get().uri("/api/v1/customers/me")
                .header("X-User-Id", "someone-else")
                .exchange()
                .expectStatus().isUnauthorized();

        assertThat(identityCalls).hasValue(0);
    }

    @Test
    void serviceReceivesTheUserIdFromTheTokenNotTheSpoofedOne() {
        client.get().uri("/api/v1/customers/me")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestTokens.valid())
                .header("X-User-Id", "someone-else")
                .exchange()
                .expectStatus().isOk()
                .expectBody(String.class).isEqualTo(TestTokens.USER_ID);
    }

    @Test
    void publicRouteReachesTheServiceAsAGuest() {
        client.get().uri("/api/v1/auth/countries")
                .header("X-User-Id", "someone-else")
                .exchange()
                .expectStatus().isOk()
                .expectBody(String.class).isEqualTo("guest");
    }
}
