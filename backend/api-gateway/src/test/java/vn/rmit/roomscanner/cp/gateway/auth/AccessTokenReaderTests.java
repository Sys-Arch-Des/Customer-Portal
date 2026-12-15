package vn.rmit.roomscanner.cp.gateway.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;

import org.junit.jupiter.api.Test;

class AccessTokenReaderTests {
    private final AccessTokenReader reader = new AccessTokenReader(TestTokens.KEY, Clock.systemUTC());

    @Test
    void readsATokenIssuedWithTheIdentityKey() {
        assertThat(reader.read(TestTokens.valid())).hasValueSatisfying(claims -> {
            assertThat(claims.userId()).isEqualTo(TestTokens.USER_ID);
            assertThat(claims.role()).isEqualTo("CUSTOMER");
            assertThat(claims.sessionId()).isEqualTo(TestTokens.SESSION_ID);
        });
    }

    @Test
    void rejectsAnExpiredToken() {
        String expired = TestTokens.token(TestTokens.KEY, TestTokens.SESSION_ID, Instant.now().minusSeconds(1));
        assertThat(reader.read(expired)).isEmpty();
    }

    @Test
    void rejectsATokenMadeWithAnotherKey() {
        String forged = TestTokens.token(TestTokens.OTHER_KEY, TestTokens.SESSION_ID, Instant.now().plusSeconds(900));
        assertThat(reader.read(forged)).isEmpty();
    }

    @Test
    void rejectsGarbage() {
        assertThat(reader.read("not-a-token")).isEmpty();
        assertThat(reader.read("")).isEmpty();
        assertThat(reader.read(null)).isEmpty();
    }

    @Test
    void withoutAKeyEveryTokenIsRejected() {
        AccessTokenReader noKey = new AccessTokenReader("", Clock.systemUTC());
        assertThat(noKey.read(TestTokens.valid())).isEmpty();
    }

    @Test
    void refusesToStartWithAWrongKey() {
        assertThatThrownBy(() -> new AccessTokenReader("c2hvcnQ=", Clock.systemUTC()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("32 bytes");
    }
}
