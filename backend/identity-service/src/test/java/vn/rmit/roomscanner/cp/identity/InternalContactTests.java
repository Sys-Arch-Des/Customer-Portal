package vn.rmit.roomscanner.cp.identity;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false"})
@AutoConfigureMockMvc
public class InternalContactTests extends LoginTestSupport{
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
