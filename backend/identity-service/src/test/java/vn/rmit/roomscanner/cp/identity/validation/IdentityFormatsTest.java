package vn.rmit.roomscanner.cp.identity.validation;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** CP-REG-M01..M03 without Spring or a database. */
class IdentityFormatsTest {

    @ParameterizedTest
    @ValueSource(strings = {"customer@example.com", "a_b-c@my-domain.co.uk", "A1@x.vn"})
    void acceptsEmailsThatFollowM02(String email) {
        assertThat(IdentityFormats.isValidEmail(email)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"a@@example.com", "a@b@example.com", "a@examplecom", "john.doe@example.com",
            "a+b@example.com", "@example.com", "a@.com", "a b@example.com"})
    void rejectsEmailsThatBreakM02(String email) {
        assertThat(IdentityFormats.isValidEmail(email)).isFalse();
    }

    @Test
    void rejectsAnEmailOf255Characters() {
        String email = "a".repeat(243) + "@example.com";
        assertThat(email).hasSize(255);
        assertThat(IdentityFormats.isValidEmail(email)).isFalse();
        assertThat(IdentityFormats.isValidEmail(email.substring(1))).isTrue();
    }

    @Test
    void normalizesEmailForTheDirectory() {
        assertThat(IdentityFormats.normalizeEmail(" A@Example.COM ")).isEqualTo("a@example.com");
    }

    @Test
    void namesEveryMissingPasswordRule() {
        assertThat(IdentityFormats.missingPasswordRules("Passw0rd!")).isEmpty();
        assertThat(IdentityFormats.missingPasswordRules("abcdefgh"))
                .containsExactly("a number", "an uppercase letter", "a special character");
        assertThat(IdentityFormats.missingPasswordRules("Pa0!")).containsExactly("at least 8 characters");
    }

    @Test
    void splitsAPhoneIntoDialingCodeAndDigits() {
        assertThat(IdentityFormats.parsePhone("+84912345678"))
                .hasValueSatisfying(phone -> {
                    assertThat(phone.dialCode()).isEqualTo("+84");
                    assertThat(phone.nationalNumber()).isEqualTo("912345678");
                    assertThat(phone.e164()).isEqualTo("+84912345678");
                });
        assertThat(IdentityFormats.parsePhone("+84 912-345-678")).map(IdentityFormats.PhoneNumber::e164)
                .hasValue("+84912345678");
        assertThat(IdentityFormats.parsePhone("+12025550123")).map(IdentityFormats.PhoneNumber::dialCode)
                .hasValue("+1");
        assertThat(IdentityFormats.parsePhone("+85512345678")).map(IdentityFormats.PhoneNumber::dialCode)
                .hasValue("+855");
    }

    @Test
    void acceptsTwelveDigitsAfterTheCodeButNotThirteen() {
        assertThat(IdentityFormats.parsePhone("+84" + "9".repeat(12))).isPresent();
        assertThat(IdentityFormats.parsePhone("+84" + "9".repeat(13))).isEmpty();
    }

    @Test
    void limitsPasswordsToBcryptsSeventyTwoBytes() {
        String ascii72 = "Aa1!" + "a".repeat(68);
        assertThat(ascii72.getBytes(java.nio.charset.StandardCharsets.UTF_8)).hasSize(72);
        assertThat(IdentityFormats.missingPasswordRules(ascii72)).isEmpty();
        assertThat(IdentityFormats.missingPasswordRules(ascii72 + "a"))
                .hasSize(1).allMatch(rule -> rule.contains("72"));

        // "é" is 2 bytes: 4 + 34 x 2 = 72 bytes in only 38 characters.
        String accented72 = "Aa1!" + "é".repeat(34);
        assertThat(IdentityFormats.missingPasswordRules(accented72)).isEmpty();
        assertThat(IdentityFormats.missingPasswordRules(accented72 + "é"))
                .hasSize(1).allMatch(rule -> rule.contains("72"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0912345678", "+", "+84", "+999123456", "+84abc", "84912345678"})
    void rejectsPhonesWithoutAValidDialingCode(String phone) {
        assertThat(IdentityFormats.parsePhone(phone)).isEmpty();
    }
}
