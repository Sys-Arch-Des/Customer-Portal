package vn.rmit.roomscanner.cp.identity.validation;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import vn.rmit.roomscanner.cp.identity.dto.RegisterRequest;

/** The annotations on RegisterRequest give one clear message per invalid field (CP-REG-M04). */
class RegisterRequestValidationTest {

    private static ValidatorFactory factory;
    private static Validator validator;

    @BeforeAll
    static void createValidator() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void closeValidator() {
        factory.close();
    }

    @Test
    void acceptsTheBacklogExample() {
        assertThat(errors(valid())).isEmpty();
    }

    @Test
    void passwordErrorNamesTheMissingRules() {
        RegisterRequest request = new RegisterRequest("a@example.com", "+84912345678", "VN",
                LocalDate.of(2000, 6, 15), "abcdefgh", null);

        assertThat(errors(request)).containsOnlyKeys("password");
        assertThat(errors(request).get("password"))
                .isEqualTo("Password needs a number, an uppercase letter, a special character.");
    }

    @Test
    void reportsEveryInvalidOrMissingField() {
        RegisterRequest request = new RegisterRequest("a@@example.com", "+84" + "1".repeat(13), "",
                null, "Passw0rd!", "AB-123");

        assertThat(errors(request)).containsOnlyKeys("email", "phone", "countryOfResidence", "birthday",
                "passportNumber");
    }

    private static RegisterRequest valid() {
        return new RegisterRequest("customer@example.com", "+84912345678", "VN", LocalDate.of(2000, 6, 15),
                "Passw0rd!", null);
    }

    private static Map<String, String> errors(RegisterRequest request) {
        return validator.validate(request).stream().collect(Collectors.toMap(
                violation -> violation.getPropertyPath().toString(), ConstraintViolation::getMessage,
                (first, second) -> first));
    }
}
