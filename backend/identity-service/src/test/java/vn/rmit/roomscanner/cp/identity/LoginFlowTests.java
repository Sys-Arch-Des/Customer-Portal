package vn.rmit.roomscanner.cp.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.web.servlet.MvcResult;

import vn.rmit.roomscanner.cp.identity.repository.RoutingCacheRepository;
import vn.rmit.roomscanner.cp.identity.service.AccessTokens;

@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false"})
@AutoConfigureMockMvc
class LoginFlowTests extends LoginTestSupport {

    @Autowired
    private AccessTokens accessTokens;

    @Autowired
    private StringRedisTemplate routingRedis;

    @Test
    void emailLoginIssuesAJweAndRefreshTokenFromTheAccountShardOnly() throws Exception {
        Account account = activated("TH");
        clearInvocations(logins);

        MvcResult result = login(account.email(), PASSWORD)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.data.customer.role").value("CUSTOMER"))
                .andExpect(jsonPath("$.data.refreshToken").value(startsWith("2.")))
                .andReturn();

        String access = field(result, "$.data.accessToken");
        assertThat(access.split("\\.")).hasSize(5); //JWE, not JWS
        assertThat(accessTokens.read(access)).hasValueSatisfying(claims -> {
            assertThat(claims.userId().toString()).isEqualTo(readUnchecked(result, "$.data.customer.customerId"));
            assertThat(claims.role()).isEqualTo("CUSTOMER");
        });
        verify(logins).lockByEmail(argThat(shard -> shard.shardId() == 2), eq(account.email()));
        verify(logins, never()).lockByEmail(argThat(shard -> shard.shardId() != 2), anyString());
        verify(logins, never()).lockByUserId(any(), any());
    }

    @Test
    void emailCacheMissUsesTheDirectoryCachesTheRouteAndQueriesOneShard() throws Exception {
        Account account = activated("VN");
        String key = RoutingCacheRepository.emailKey(account.email());
        routingRedis.delete(key);
        clearInvocations(logins);

        login(account.email(), PASSWORD).andExpect(status().isOk());

        verify(logins).lockByUserId(argThat(shard -> shard.shardId() == 1), any());
        verify(logins, never()).lockByEmail(any(), anyString());
        assertThat(routingRedis.opsForValue().get(key)).isEqualTo("1");
    }

    @Test
    void phoneLoginReachesTheSameAccountOnItsShard() throws Exception {
        Account account = activated("VN");
        String byEmail = field(login(account.email(), PASSWORD).andExpect(status().isOk()).andReturn(),
                "$.data.customer.customerId");
        clearInvocations(logins);

        login(account.phone(), PASSWORD)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.customer.customerId").value(byEmail));

        verify(logins).lockByUserId(argThat(shard -> shard.shardId() == 1), any());
        verify(logins, never()).lockByUserId(argThat(shard -> shard.shardId() != 1), any());
    }

    @Test
    void unknownEmailGets401AfterZeroShardQueries() throws Exception {
        clearInvocations(logins);

        login("nobody_" + UUID.randomUUID() + "@example.com", PASSWORD)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("INVALID_CREDENTIALS"));

        verifyNoInteractions(logins);
    }

    @Test
    void pendingAccountGets403OnlyAfterTheCorrectPassword() throws Exception {
        Account account = registered("VN");

        login(account.email(), WRONG).andExpect(status().isUnauthorized());
        login(account.email(), PASSWORD)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("ACCOUNT_NOT_ACTIVATED"));
    }

    @Test
    void refreshRotatesAndAReusedRefreshTokenRevokesTheWholeSession() throws Exception {
        Account account = activated("VN");
        String oldRefresh = field(login(account.email(), PASSWORD).andReturn(), "$.data.refreshToken");

        MvcResult rotated = refresh(oldRefresh).andExpect(status().isOk()).andReturn();
        String newRefresh = field(rotated, "$.data.refreshToken");
        String newAccess = field(rotated, "$.data.accessToken");
        assertThat(newRefresh).isNotEqualTo(oldRefresh);
        me(newAccess).andExpect(status().isOk());

        refresh(oldRefresh)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("REFRESH_TOKEN_INVALID"));
        refresh(newRefresh).andExpect(status().isUnauthorized());
        me(newAccess).andExpect(status().isUnauthorized());
    }

    @Test
    void logoutRevokesTheAccessTokenInRedisAndTheRefreshToken() throws Exception {
        Account account = activated("TH");
        MvcResult session = login(account.phone(), PASSWORD).andExpect(status().isOk()).andReturn();
        String access = field(session, "$.data.accessToken");
        String refreshToken = field(session, "$.data.refreshToken");

        me(access)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.email").value(account.email()))
                .andExpect(jsonPath("$.data.phone").value(account.phone()));

        logout(refreshToken, access).andExpect(status().isNoContent());

        me(access)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("UNAUTHENTICATED"));
        refresh(refreshToken).andExpect(status().isUnauthorized());
    }

    @Test
    void meWithoutAValidAccessTokenGets401() throws Exception {
        me(null).andExpect(status().isUnauthorized());
        me("not-a-jwe").andExpect(status().isUnauthorized());
    }

    private static String readUnchecked(MvcResult result, String path) {
        try {
            return field(result, path);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}