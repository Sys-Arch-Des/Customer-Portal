package vn.rmit.roomscanner.cp.gateway;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "eureka.client.enabled=false",
        "spring.data.redis.port=1"
})
class RoutingUnavailableTests {

    @DynamicPropertySource
    static void deadIdentityInstance(DynamicPropertyRegistry registry) {
        registry.add("spring.cloud.discovery.client.simple.instances.identity-service[0].uri",
                () -> "http://127.0.0.1:" + closedPort());
    }

    // A port that was free a moment ago. Reactor Netty needs a port of 2 to 5 digits, so not port 1.
    private static int closedPort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Autowired
    private WebTestClient client;

    @Test
    void routeWithNoInstanceAnswers503() {
        client.get().uri("/api/v1/providers").exchange()
                .expectStatus().isEqualTo(503)
                .expectHeader().valueEquals("Retry-After", "10")
                .expectBody().jsonPath("$.error.code").isEqualTo("SERVICE_UNAVAILABLE");
    }

    @Test
    void routeWhoseOnlyInstanceIsDeadAnswers503() {
        client.get().uri("/api/v1/auth/countries").exchange()
                .expectStatus().isEqualTo(503)
                .expectBody().jsonPath("$.error.code").isEqualTo("SERVICE_UNAVAILABLE");
    }
}