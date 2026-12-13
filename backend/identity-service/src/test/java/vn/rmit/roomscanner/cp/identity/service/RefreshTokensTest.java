package vn.rmit.roomscanner.cp.identity.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;

class RefreshTokensTest {
    @Test
    void parsesShardAndSessionAndMatchesTheStoredHash() {
        UUID sessionId = UUID.randomUUID();
        RefreshTokens.Issued issued = RefreshTokens.issue((short) 2, sessionId);

        assertThat(RefreshTokens.parse(issued.value())).hasValueSatisfying(parsed -> {
            assertThat(parsed.shardId()).isEqualTo((short) 2);
            assertThat(parsed.sessionId()).isEqualTo(sessionId);
            assertThat(RefreshTokens.matches(issued.hash(), parsed.hash())).isTrue();
        });
    }

    @Test
    void changedSecretNoLongerMatches() {
        RefreshTokens.Issued issued = RefreshTokens.issue((short) 1, UUID.randomUUID());
        String tampered = issued.value().substring(0, issued.value().length() - 1) + "A";

        assertThat(RefreshTokens.parse(tampered)).hasValueSatisfying(parsed ->
                assertThat(RefreshTokens.matches(issued.hash(), parsed.hash())).isEqualTo(tampered.equals(issued.value())));
    }

    @Test
    void rejectsMalformedValues() {
        assertThat(RefreshTokens.parse(null)).isEmpty();
        assertThat(RefreshTokens.parse("")).isEmpty();
        assertThat(RefreshTokens.parse("1.not-a-uuid.secret")).isEmpty();
        assertThat(RefreshTokens.parse("x." + UUID.randomUUID() + ".secret")).isEmpty();
        assertThat(RefreshTokens.parse("1." + UUID.randomUUID() + ".")).isEmpty();
        assertThat(RefreshTokens.parse("1." + UUID.randomUUID() + ".a.b")).isEmpty();
    }
}
