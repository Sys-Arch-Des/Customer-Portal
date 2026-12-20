package vn.rmit.roomscanner.cp.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;

@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false"})
@AutoConfigureMockMvc
class LoginLockoutLinkTests extends LoginTestSupport {
    @Test
    void accountLockedThroughEmailAnswersItsPhoneLikeAnUnknownPhoneUntilThePhoneFailsFiveTimes() throws Exception {
        Account account = activated("VN");
        String unknownPhone = "+849" + ThreadLocalRandom.current().nextInt(10_000_000, 99_999_999);

        //Lock the account through the email
        for (int i = 0; i < 4; i++) {
            login(account.email(), WRONG).andExpect(status().isUnauthorized());
        }
        login(account.email(), WRONG).andExpect(status().isLocked());

        //AC 1 and 3: the account phone and an unknown phone get the same 401
        String phoneBody = body(login(account.phone(), WRONG).andExpect(status().isUnauthorized()));
        String unknownBody = body(login(unknownPhone, WRONG).andExpect(status().isUnauthorized()));
        assertThat(phoneBody).isEqualTo(unknownBody);

        //AC 2: the correct password on the phone is still refused while the account is locked (phone failure 2)
        login(account.phone(), PASSWORD)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("INVALID_CREDENTIALS"));

        //Phone failures 3 and 4
        login(account.phone(), WRONG).andExpect(status().isUnauthorized());
        login(account.phone(), WRONG).andExpect(status().isUnauthorized());

        //AC 3: the phone answers 423 only after its own fifth failure
        String phoneLocked = body(login(account.phone(), WRONG)
                .andExpect(status().isLocked())
                .andExpect(jsonPath("$.error.code").value("ACCOUNT_LOCKED"))
                .andExpect(jsonPath("$.error.lockedUntil").exists())
                .andExpect(header().exists("Retry-After")));

        //The unknown phone locks the same way after its own five failures
        for (int i = 0; i < 3; i++) {
            login(unknownPhone, WRONG).andExpect(status().isUnauthorized());
        }
        String unknownLocked = body(login(unknownPhone, WRONG)
                .andExpect(status().isLocked())
                .andExpect(header().exists("Retry-After")));

        Map<String, Object> phoneError = JsonPath.read(phoneLocked, "$.error");
        Map<String, Object> unknownError = JsonPath.read(unknownLocked, "$.error");
        assertThat(phoneError.keySet()).isEqualTo(unknownError.keySet());
        assertThat(phoneError.get("code")).isEqualTo(unknownError.get("code"));
        assertThat(phoneError.get("message")).isEqualTo(unknownError.get("message"));
    }

    @Test
    void correctPasswordOnTheEmailIsStillRefusedWhileTheAccountIsLockedThroughThePhone() throws Exception {
        Account account = activated("TH");
        for (int i = 0; i < 4; i++) {
            login(account.phone(), WRONG).andExpect(status().isUnauthorized());
        }
        login(account.phone(), WRONG).andExpect(status().isLocked());

        //AC 2 in the other direction: email not locked on its own, so 401 even with the right password
        login(account.email(), PASSWORD)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("INVALID_CREDENTIALS"));
    }

    //the phone's first failure completes the account count. It must get the same 401 as an unknown phone.
    @Test
    void phoneFailureThatCompletesTheAccountCountAnswersLikeAnUnknownPhone() throws Exception {
        Account account = activated("VN");
        String unknownPhone = "+849" + ThreadLocalRandom.current().nextInt(10_000_000, 99_999_999);
        for (int i = 0; i < 4; i++) {
            login(account.email(), WRONG).andExpect(status().isUnauthorized());
        }

        String phoneBody = body(login(account.phone(), WRONG).andExpect(status().isUnauthorized()));
        String unknownBody = body(login(unknownPhone, WRONG).andExpect(status().isUnauthorized()));
        assertThat(phoneBody).isEqualTo(unknownBody);

        //The account is locked now, so the correct password is refused on both identifiers
        login(account.phone(), PASSWORD).andExpect(status().isUnauthorized()); //phone failure 2
        login(account.email(), PASSWORD).andExpect(status().isLocked());       //email failure 5
    }

    //the HTTP-03 mixed example: each identifier answers 423 only on its own fifth failure
    @Test
    void mixedThreeEmailAndTwoPhoneFailuresGive401UntilEachIdentifierFailsFiveTimes() throws Exception {
        Account account = activated("TH");
        for (int i = 0; i < 3; i++) {
            login(account.email(), WRONG).andExpect(status().isUnauthorized());
        }
        login(account.phone(), WRONG).andExpect(status().isUnauthorized());

        //The phone's 2nd failure locks the account (3 + 2), but the phone has failed only twice
        login(account.phone(), WRONG)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("INVALID_CREDENTIALS"));

        //The email's 4th failure is still 401. Its own 5th failure is the first 423.
        login(account.email(), WRONG).andExpect(status().isUnauthorized());
        login(account.email(), WRONG)
                .andExpect(status().isLocked())
                .andExpect(jsonPath("$.error.code").value("ACCOUNT_LOCKED"))
                .andExpect(jsonPath("$.error.lockedUntil").exists())
                .andExpect(header().exists("Retry-After"));
    }

    private static String body(ResultActions actions) throws Exception {
        return actions.andReturn().getResponse().getContentAsString();
    }
}
