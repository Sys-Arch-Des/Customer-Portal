package vn.rmit.roomscanner.cp.identity.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

import vn.rmit.roomscanner.cp.identity.config.IdentitySettings;
import vn.rmit.roomscanner.cp.identity.error.ApiException;

class PassportCipherTest {
    private static final String VALID_KEY = "00".repeat(32);

    @Test
    void refusesToStartWhenEnabledWithoutAKey() {
        assertThatThrownBy(() -> new PassportCipher(settings(true, "")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("PASSPORT_KEY_V1 is not set");
        assertThatThrownBy(() -> new PassportCipher(settings(true, null)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void refusesToStartWithAMalformedKey() {
        assertThatThrownBy(() -> new PassportCipher(settings(true, "not-hex")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("must be hex");
        assertThatThrownBy(() -> new PassportCipher(settings(true, "00".repeat(16))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("32 bytes");
    }

    @Test
    void whenDisabledAPassportIsAFieldErrorAndNoPassportIsFine() {
        PassportCipher cipher = new PassportCipher(settings(false, ""));

        assertThat(cipher.encrypt(null)).isNull();
        assertThatThrownBy(() -> cipher.encrypt("B1234567"))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("cannot be saved");
    }

    @Test
    void whenEnabledEncryptsWithTheKeyVersionPrefix() {
        byte[] encrypted = new PassportCipher(settings(true, VALID_KEY)).encrypt("B1234567");

        assertThat(encrypted[0]).isEqualTo((byte) 1);
        assertThat(encrypted).hasSize(1 + 12 + "B1234567".length() + 16);
    }

    private static IdentitySettings settings(boolean enabled, String key) {
        return new IdentitySettings(null, null, null, null, key, enabled, null);
    }
}