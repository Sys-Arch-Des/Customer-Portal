package vn.rmit.roomscanner.cp.gateway;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.web.reactive.server.WebTestClient;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "eureka.client.enabled=false",
        "spring.cloud.discovery.client.simple.instances.identity-service[0].uri=http://127.0.0.1:1",
        "spring.data.redis.port=1"
})
class RoutingUnavailableTests {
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
