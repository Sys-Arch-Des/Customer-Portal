package vn.rmit.roomscanner.cp.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import vn.rmit.roomscanner.cp.identity.mail.SmtpActivationMailer;

@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false",
        "cp.identity.mail.provider=smtp", "spring.mail.host=10.255.255.1", "spring.mail.port=1025"})
class SmtpTimeoutTests extends IdentityTestDatabases {
    @DynamicPropertySource
    static void routingRedis(DynamicPropertyRegistry registry) {
        registry.add("ROUTING_REDIS_HOST", RegistrationFlowTests.ROUTING_REDIS::getHost);
        registry.add("ROUTING_REDIS_PORT", () -> RegistrationFlowTests.ROUTING_REDIS.getMappedPort(6379));
    }

    @Autowired
    private SmtpActivationMailer mailer;

    @Test
    void aSendToAnUnreachableServerFailsWithinTheTimeout() {
        boolean sent = assertTimeoutPreemptively(Duration.ofSeconds(10), () -> mailer.sendActivation(
                "user@example.com", "http://localhost:5173/activate?token=x", UUID.randomUUID()));

        assertThat(sent).isFalse();
    }
}
