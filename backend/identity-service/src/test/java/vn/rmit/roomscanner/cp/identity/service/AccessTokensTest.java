package vn.rmit.roomscanner.cp.identity.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.Assert.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import vn.rmit.roomscanner.cp.identity.service.AccessTokens;

class AccessTokensTest {
    private static final String KEY = Base64.getEncoder().encodeToString(new byte[32]);
    private static final Instant T0 = Instant.parse("2026-12-13T10:00:00Z");
    private static final Duration TTL = Duration.ofMinutes(15);

    private static AccessTokens at(Instant instant, String key) {
        return new AccessTokens(key, TTL, Clock.fixed(instant, ZoneOffset.UTC));
    }

    @Test
    void issuedTokenIsAJweWhosePayloadCarriesUserRoleAndSession() {
        UUID userId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        AccessTokens.Issued issued = at(T0, KEY).issue(userId, "CUSTOMER", sessionId);

        assertThat(issued.token().split("\\.")).hasSize(5); //JWE compact form, not a 3-part JWS
        assertThat(issued.expiresAt()).isEqualTo(T0.plus(TTL));
        assertThat(at(T0.plusSeconds(60), KEY).read(issued.token())).hasValueSatisfying(claims -> {
            assertThat(claims.userId()).isEqualTo(userId);
            assertThat(claims.role()).isEqualTo("CUSTOMER");
            assertThat(claims.sessionId()).isEqualTo(sessionId);
        });
    }

    @Test
    void expiredTokenIsRejected() {
        String token = at(T0, KEY).issue(UUID.randomUUID(), "CUSTOMER", UUID.randomUUID()).token();

        assertThat(at(T0.plus(TTL), KEY).read(token)).isEmpty();
    }

    @Test
    void tokenFromAnotherKeyOrGarbageIsRejected() {
        String otherKey = Base64.getEncoder().encodeToString("x".repeat(32).getBytes());
        String token = at(T0, otherKey).issue(UUID.randomUUID(), "CUSTOMER", UUID.randomUUID()).token();

        assertThat(at(T0, KEY).read(token)).isEmpty();
        assertThat(at(T0, KEY).read("not-a-token")).isEmpty();
        assertThat(at(T0, KEY).read(null)).isEmpty();
    }

    @Test
    void keyMustBe32Bytes() {
        assertThatThrownBy(() -> at(T0, Base64.getEncoder().encodeToString(new byte[16])))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> at(T0, "")).isInstanceOf(IllegalStateException.class);
    }
}
