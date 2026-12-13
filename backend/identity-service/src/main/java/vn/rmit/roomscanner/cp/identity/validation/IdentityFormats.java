package vn.rmit.roomscanner.cp.identity.validation;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.nio.charset.StandardCharsets;

import com.google.i18n.phonenumbers.PhoneNumberUtil;

public final class IdentityFormats {
    private static final Pattern EMAIL = Pattern.compile("^[A-Za-z0-9_-]+@[A-Za-z0-9_-]+(\\.[A-Za-z0-9_-]+)+$");
    private static final Pattern PLUS_AND_DIGITS = Pattern.compile("^\\+\\d+$");
    private static final Set<Integer> CALLING_CODES = PhoneNumberUtil.getInstance().getSupportedCallingCodes();
    private static final int BCRYPT_MAX_BYTES = 72;

    private IdentityFormats() {
    }

    public static boolean isValidEmail(String email) {
        return email != null && email.length() < 255 && EMAIL.matcher(email).matches();
    }
    
    public static String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    public static List<String> missingPasswordRules(String password) {
        List<String> missing = new ArrayList<>();
        if (password.length() < 8) {
            missing.add("at least 8 characters");
        }
        if (password.chars().noneMatch(Character::isDigit)) {
            missing.add("a number");
        }
        if (password.chars().noneMatch(Character::isUpperCase)) {
            missing.add("an uppercase letter");
        }
        if (password.chars().allMatch(Character::isLetterOrDigit)) {
            missing.add("a special character");
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > BCRYPT_MAX_BYTES) {
            missing.add("at most 72 characters (fewer if it uses accented letters)");
        }
        return missing;
    }

    public static Optional<PhoneNumber> parsePhone(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String compact = raw.replaceAll("[\\s-]", "");
        if (!PLUS_AND_DIGITS.matcher(compact).matches()) {
            return Optional.empty();
        }
        String digits = compact.substring(1);
        for (int length = 1; length <= 3 && length < digits.length(); length++) {
            int code = Integer.parseInt(digits.substring(0, length));
            if (CALLING_CODES.contains(code)) {
                String national = digits.substring(length);
                return national.length() < 13 ? Optional.of(new PhoneNumber("+" + code, national)) : Optional.empty();
            }
        }
        return Optional.empty();
    }

    public record PhoneNumber(String dialCode, String nationalNumber) {
        public String e164() {
            return dialCode + nationalNumber;
        }
    }
}
