package vn.rmit.roomscanner.cp.identity.service;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.HexFormat;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.stereotype.Component;

import vn.rmit.roomscanner.cp.identity.config.IdentitySettings;

@Component
public class PassportCipher {
    private static final byte KEY_VERSION = 1;
    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;

    private final SecureRandom random = new SecureRandom();
    private final SecretKey key;

    public PassportCipher(IdentitySettings settings) {
        String hex = settings.passportKeyV1();
        this.key = (hex == null || hex.isBlank()) ? null : new SecretKeySpec(HexFormat.of().parseHex(hex), "AES");
    }

    //Null in, null out: the passport is optional
    public byte[] encrypt(String passportNumber) {
        if (passportNumber == null || passportNumber.isBlank()) {
            return null;
        }
        if (key == null) {
            throw new IllegalStateException("PASSPORT_KEY_V1 is not set");
        }
        try {
            byte[] iv = new byte[IV_LENGTH];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            byte[] encrypted = cipher.doFinal(passportNumber.getBytes(StandardCharsets.UTF_8));
            return ByteBuffer.allocate(1 + IV_LENGTH + encrypted.length)
                    .put(KEY_VERSION).put(iv).put(encrypted)
                    .array();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Passport encryption failed", e);
        }
    }
}
