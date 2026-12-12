package vn.rmit.roomscanner.cp.identity.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;

class ActivationTokensTest {

    @Test
    void tokenCarriesItsOwnerAndOnlyItsHashIsStored() {
        UUID userId = UUID.randomUUID();
        ActivationTokens.Issued token = ActivationTokens.issue(userId);

        assertThat(ActivationTokens.userIdOf(token.value())).hasValue(userId);
        assertThat(token.hash()).isEqualTo(ActivationTokens.hash(token.value())).hasSize(32);
        assertThat(token.value()).doesNotContain("=", "+", "/");
        assertThat(ActivationTokens.issue(userId).value()).isNotEqualTo(token.value());
    }

    @Test
    void malformedTokensHaveNoOwner() {
        assertThat(ActivationTokens.userIdOf(null)).isEmpty();
        assertThat(ActivationTokens.userIdOf("not-a-token")).isEmpty();
        assertThat(ActivationTokens.userIdOf("zzzzzzzz-zzzz-zzzz-zzzz-zzzzzzzzzzzz.abc")).isEmpty();
        assertThat(ActivationTokens.userIdOf(UUID.randomUUID() + ".")).isEmpty();
    }
}
