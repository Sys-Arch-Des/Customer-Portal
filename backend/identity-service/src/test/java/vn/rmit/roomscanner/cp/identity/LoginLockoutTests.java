package vn.rmit.roomscanner.cp.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;

import com.jayway.jsonpath.JsonPath;

@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false",
        "cp.identity.lockout.duration=2s"})
@AutoConfigureMockMvc
class LoginLockoutTests extends LoginTestSupport {

    @Test
    void mixedEmailAndPhoneFailuresShareOneCounterAndLockOnTheFifth() throws Exception {
        Account account = activated("VN");

        login(account.email(), WRONG).andExpect(status().isUnauthorized());
        login(account.phone(), WRONG).andExpect(status().isUnauthorized());
        login(account.email(), WRONG).andExpect(status().isUnauthorized());
        login(account.phone(), WRONG).andExpect(status().isUnauthorized());
        login(account.phone(), WRONG)
                .andExpect(status().isLocked())
                .andExpect(jsonPath("$.error.code").value("ACCOUNT_LOCKED"))
                .andExpect(jsonPath("$.error.retryable").value(true))
                .andExpect(jsonPath("$.error.lockedUntil").exists())
                .andExpect(header().exists("Retry-After"));
    }

    @Test
    void correctPasswordIsRefusedDuringTheLockAndAcceptedAfterIt() throws Exception {
        Account account = activated("TH");
        for (int i = 0; i < 4; i++) {
            login(account.email(), WRONG).andExpect(status().isUnauthorized());
        }
        login(account.email(), WRONG).andExpect(status().isLocked());

        login(account.email(), PASSWORD).andExpect(status().isLocked());
        login(account.phone(), PASSWORD).andExpect(status().isUnauthorized()); 
        //the account lock refuses the phone, but as a 401 so it does not reveal the email-phone link

        Thread.sleep(2_500); //attempts during the lock did not extend it
        login(account.email(), PASSWORD).andExpect(status().isOk());
    }

    @Test
    void fourFailuresThenASuccessResetTheCount() throws Exception {
        Account account = activated("VN");
        for (int i = 0; i < 4; i++) {
            login(account.email(), WRONG).andExpect(status().isUnauthorized());
        }
        login(account.email(), PASSWORD).andExpect(status().isOk());
        for (int i = 0; i < 4; i++) {
            login(account.email(), WRONG).andExpect(status().isUnauthorized());
        }
    }

    @Test
    void unknownEmailGetsTheSame401And423AsARealAccount() throws Exception {
        String unknown = "nobody_" + UUID.randomUUID().toString().substring(0, 8) + "@example.com";
        Account real = activated("VN");

        for (int i = 0; i < 4; i++) {
            String unknownBody = body(login(unknown, WRONG).andExpect(status().isUnauthorized()));
            String realBody = body(login(real.email(), WRONG).andExpect(status().isUnauthorized()));
            assertThat(unknownBody).isEqualTo(realBody);
        }

        String unknownLocked = body(login(unknown, WRONG)
                .andExpect(status().isLocked())
                .andExpect(header().exists("Retry-After")));
        String realLocked = body(login(real.email(), WRONG)
                .andExpect(status().isLocked())
                .andExpect(header().exists("Retry-After")));

        Map<String, Object> unknownError = JsonPath.read(unknownLocked, "$.error");
        Map<String, Object> realError = JsonPath.read(realLocked, "$.error");
        assertThat(unknownError.keySet()).isEqualTo(realError.keySet());
        assertThat(unknownError.get("code")).isEqualTo(realError.get("code"));
        assertThat(unknownError.get("message")).isEqualTo(realError.get("message"));
    }

    private static String body(org.springframework.test.web.servlet.ResultActions actions) throws Exception {
        return actions.andReturn().getResponse().getContentAsString();
    }
}