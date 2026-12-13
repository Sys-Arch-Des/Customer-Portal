package vn.rmit.roomscanner.cp.identity.mail;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

import vn.rmit.roomscanner.cp.identity.config.IdentitySettings;

class ResendActivationMailerTest {
    @Test
    void refusesToStartWithoutAnApiKey() {
        IdentitySettings settings = new IdentitySettings(null, null, null, null, null, false,
                new IdentitySettings.Mail("resend", "", "onboarding@resend.dev"));

        assertThatThrownBy(() -> new ResendActivationMailer(settings))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("RESEND_API_KEY");
    }
}
