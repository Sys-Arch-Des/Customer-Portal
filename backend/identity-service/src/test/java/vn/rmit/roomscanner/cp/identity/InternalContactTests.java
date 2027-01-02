package vn.rmit.roomscanner.cp.identity;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import vn.rmit.roomscanner.cp.messaging.InternalCalls;
import vn.rmit.roomscanner.cp.messaging.requestreply.RequestReplyClient;

@Testcontainers
@org.springframework.test.annotation.DirtiesContext
@SpringBootTest(properties = {"cp.messaging.reply-topics=rs.cp.identity.contact.response",
        "eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false"})
@AutoConfigureMockMvc
public class InternalContactTests extends LoginTestSupport {
    @Container
    static final KafkaContainer BROKER = new KafkaContainer("apache/kafka:4.1.1");

    @DynamicPropertySource
    static void broker(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", BROKER::getBootstrapServers);
    }

    @Autowired
    private RequestReplyClient client;

    @Test
    void contactOverKafkaIncludesOnlyTheRequestedCustomerOrReturnsNotFound() throws Exception {
        Account account = activated("VN");
        UUID id = directoryDb.sql("SELECT user_id FROM account_directory WHERE email_normalized = :email")
                .param("email", account.email()).query(UUID.class).single();
        var calls = InternalCalls.kafka(client);
        var contact = calls.call(InternalCalls.CONTACT, id.toString(), Map.of("customerId", id));
        assertThat(contact.status()).isEqualTo(200);
        assertThat(contact.body().path("email").asText()).isEqualTo(account.email());
        UUID missing = UUID.randomUUID();
        var refusal = calls.call(InternalCalls.CONTACT, missing.toString(), Map.of("customerId", missing));
        assertThat(refusal.status()).isEqualTo(404);
        assertThat(refusal.body().path("error").path("code").asText()).isEqualTo("CUSTOMER_NOT_FOUND");
    }

    private static final String PATH = "/internal/v1/customers/{id}/contact";

    @Autowired
    private MockMvc http;

    @Autowired
    private JdbcClient directoryDb;

    @Test
    void returnsTheEmailFromEitherShard() throws Exception {
        for (String country : new String[] {"VN", "TH"}) {
            Account account = activated(country);
            UUID id = directoryDb.sql("SELECT user_id FROM account_directory WHERE email_normalized = :email")
                    .param("email", account.email()).query(UUID.class).single();

            http.perform(get(PATH, id)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.email").value(account.email()));
        }
    }

    @Test
    void anUnknownCustomerIs404() throws Exception {
        http.perform(get(PATH, UUID.randomUUID())).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("CUSTOMER_NOT_FOUND"));
    }
}
