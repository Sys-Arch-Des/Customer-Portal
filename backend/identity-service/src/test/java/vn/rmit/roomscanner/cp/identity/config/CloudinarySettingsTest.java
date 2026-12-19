package vn.rmit.roomscanner.cp.identity.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class CloudinarySettingsTest {
    @Test
    void readsKeySecretAndCloudFromTheUrl() {
        assertThat(new CloudinarySettings("cloudinary://123456:abc-DEF_9@my-cloud", "f").credentials())
                .hasValueSatisfying(credentials -> {
                    assertThat(credentials.cloudName()).isEqualTo("my-cloud");
                    assertThat(credentials.apiKey()).isEqualTo("123456");
                    assertThat(credentials.apiSecret()).isEqualTo("abc-DEF_9");
                });
    }

    @Test
    void emptyUrlTurnsAvatarUploadOff() {
        assertThat(new CloudinarySettings("", "f").credentials()).isEmpty();
        assertThat(new CloudinarySettings(null, "f").credentials()).isEmpty();
    }

    @Test
    void malformedUrlStopsStartup() {
        assertThatThrownBy(() -> new CloudinarySettings("https://my-cloud", "f").credentials())
                .isInstanceOf(IllegalStateException.class);
    }
}
