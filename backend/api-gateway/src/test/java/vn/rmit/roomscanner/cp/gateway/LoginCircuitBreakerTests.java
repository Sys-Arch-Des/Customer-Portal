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
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import com.sun.net.httpserver.HttpServer;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "eureka.client.enabled=false",
        "spring.data.redis.port=1",
        "resilience4j.circuitbreaker.instances.login.wait-duration-in-open-state=1s"
})
class LoginCircuitBreakerTests {
    private static final AtomicInteger identityStatus = new AtomicInteger(200);
    private static final AtomicInteger identityCalls = new AtomicInteger();
    private static final HttpServer identity = startFakeIdentity();

    private static HttpServer startFakeIdentity() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                identityCalls.incrementAndGet();
                exchange.getRequestBody().readAllBytes();
                byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(identityStatus.get(), body.length);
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
    static void stopFakeIdentity() {
        identity.stop(0);
    }

    @Autowired
    private WebTestClient client;

    @Autowired
    private CircuitBreakerRegistry circuitBreakers;

    private CircuitBreaker login() {
        return circuitBreakers.circuitBreaker("login");
    }

    @BeforeEach
    void closeTheCircuit() {
        login().reset();
        identityCalls.set(0);
    }

    private WebTestClient.ResponseSpec postLogin() {
        return client.post().uri("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"identifier\":\"an@example.com\",\"password\":\"wrong\"}")
                .exchange();
    }

    private void waitForState(CircuitBreaker.State expected) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000;
        while (login().getState() != expected && System.currentTimeMillis() < deadline) {
            Thread.sleep(100);
        }
        assertThat(login().getState()).isEqualTo(expected);
    }

    @Test
    void badCredentialsStay401AndNeverOpenTheCircuit() {
        identityStatus.set(401);
        for (int i = 0; i < 10; i++) {
            postLogin().expectStatus().isUnauthorized();
        }

        assertThat(login().getState()).isEqualTo(CircuitBreaker.State.CLOSED);
        assertThat(identityCalls).hasValue(10);
    }

    @Test
    void failuresOpenTheCircuitAndThenItFailsFast() {
        identityStatus.set(500);
        for (int i = 0; i < 5; i++) {
            postLogin().expectStatus().isEqualTo(503);
        }
        assertThat(login().getState()).isEqualTo(CircuitBreaker.State.OPEN);

        int callsWhenOpened = identityCalls.get();
        postLogin().expectStatus().isEqualTo(503)
                .expectBody().jsonPath("$.error.code").isEqualTo("SERVICE_UNAVAILABLE");
        assertThat(identityCalls).hasValue(callsWhenOpened); // Identity was not called at all
    }

    @Test
    void afterRecoveryTheProbesCloseTheCircuit() throws InterruptedException {
        identityStatus.set(500);
        for (int i = 0; i < 5; i++) {
            postLogin().expectStatus().isEqualTo(503);
        }
        assertThat(login().getState()).isEqualTo(CircuitBreaker.State.OPEN);

        identityStatus.set(200);
        waitForState(CircuitBreaker.State.HALF_OPEN);
        for (int i = 0; i < 3; i++) {
            postLogin().expectStatus().isOk();
        }

        assertThat(login().getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }
}
