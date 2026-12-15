package cn.ac.fage.accessmesh.access.auth.oauth2;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.dao.DataAccessResourceFailureException;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidationException;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenRevocationAuthenticationToken;

import java.time.Instant;
import java.util.List;
import java.util.function.Function;

import static cn.ac.fage.accessmesh.access.auth.oauth2.OAuth2TestFixtures.ACCESS_TOKEN;
import static cn.ac.fage.accessmesh.access.auth.oauth2.OAuth2TestFixtures.CLIENT_PRINCIPAL;
import static cn.ac.fage.accessmesh.access.auth.oauth2.OAuth2TestFixtures.REFRESH_TOKEN;
import static cn.ac.fage.accessmesh.access.auth.oauth2.OAuth2TestFixtures.delegation;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 令牌撤销端点（T-ACCESS-183，RFC 7009）：先核对归属再写任何东西；记录里查不到的访问令牌按令牌声明核对归属后进黑名单。
 */
@ExtendWith(MockitoExtension.class)
class TenantTokenRevocationAuthenticationProviderTest {

    @Mock
    private AuthorizationRowLock rowLock;

    @Mock
    private TenantOAuth2AuthorizationService authorizations;

    @Mock
    private OAuth2TokenBlacklist blacklist;

    @Mock
    private JwtDecoder signatureDecoder;

    private TenantTokenRevocationAuthenticationProvider provider;

    @BeforeEach
    void setUp() {
        provider = new TenantTokenRevocationAuthenticationProvider(rowLock, authorizations, blacklist, signatureDecoder);
        TenantRequestContext.bind(new TenantRequestContext(1L, "acme", "https://access.example/oauth2/acme", 1L));
    }

    @org.junit.jupiter.api.AfterEach
    void unbindTenant() {
        TenantRequestContext.clear();
    }

    @Test
    @DisplayName("撤销自己的刷新令牌：授权记录里标记失效（访问令牌随之作废由记录层负责）")
    void revokingOwnRefreshTokenInvalidatesTheRecord() {
        var authorization = delegation();
        recordContains(REFRESH_TOKEN, authorization);

        var result = provider.authenticate(revocation(REFRESH_TOKEN));

        assertThat(result.isAuthenticated()).isTrue();
        assertThat(((OAuth2TokenRevocationAuthenticationToken) result).getToken()).isEqualTo(REFRESH_TOKEN);
        verify(authorizations).revoke(authorization, REFRESH_TOKEN);
        verifyNoInteractions(blacklist, signatureDecoder);
    }

    @Test
    @DisplayName("令牌属于别的客户端：invalid_client，不写记录也不写黑名单")
    void foreignTokenIsRefusedWithoutSideEffects() {
        recordContains(ACCESS_TOKEN, OAuth2TestFixtures.delegationOf(OAuth2TestFixtures.OTHER_CLIENT));

        assertError(OAuth2ErrorCodes.INVALID_CLIENT, () -> provider.authenticate(revocation(ACCESS_TOKEN)));

        verify(authorizations, never()).revoke(any(), any());
        verifyNoInteractions(blacklist);
    }

    @Test
    @DisplayName("记录里查不到、也验不过签的输入：按协议应答成功，什么都不写")
    void unknownInputSucceedsSilently() {
        when(signatureDecoder.decode("junk"))
                .thenThrow(new JwtValidationException("验签不过", List.of(new OAuth2Error(OAuth2ErrorCodes.INVALID_TOKEN))));

        var result = provider.authenticate(revocation("junk"));

        assertThat(result.isAuthenticated()).isFalse();
        verifyNoInteractions(authorizations, blacklist);
    }

    @Test
    @DisplayName("授权记录写不进数据库：temporarily_unavailable，不按撤销成功应答")
    void recordFailureIsTemporarilyUnavailable() {
        recordContains(REFRESH_TOKEN, delegation());
        doThrow(new DataAccessResourceFailureException("postgres")).when(authorizations).revoke(any(), any());

        assertError(OAuth2ErrorCodes.TEMPORARILY_UNAVAILABLE, () -> provider.authenticate(revocation(REFRESH_TOKEN)));
    }

    @Test
    @DisplayName("记录里查不到的访问令牌：验签通过且声明里的客户端与租户对得上才进黑名单")
    void detachedAccessTokenIsBlacklistedOnlyForItsOwner() {
        when(signatureDecoder.decode(ACCESS_TOKEN)).thenReturn(accessToken("app", 1L));

        var result = provider.authenticate(revocation(ACCESS_TOKEN));

        assertThat(result.isAuthenticated()).isFalse();
        verify(blacklist).revoke("jti-access-1", Instant.parse("2026-12-15T00:10:00Z"));

        // 声明里的客户端或租户对不上：invalid_client，不写黑名单
        when(signatureDecoder.decode("foreign")).thenReturn(accessToken("other-app", 1L));
        assertError(OAuth2ErrorCodes.INVALID_CLIENT, () -> provider.authenticate(revocation("foreign")));
        when(signatureDecoder.decode("elsewhere")).thenReturn(accessToken("app", 2L));
        assertError(OAuth2ErrorCodes.INVALID_CLIENT, () -> provider.authenticate(revocation("elsewhere")));
        verify(blacklist).revoke(any(), any());
    }

    @Test
    @DisplayName("记录里查不到的访问令牌要进黑名单、黑名单写不进 Redis：temporarily_unavailable，不按撤销成功应答")
    void blacklistFailureIsTemporarilyUnavailable() {
        when(signatureDecoder.decode(ACCESS_TOKEN)).thenReturn(accessToken("app", 1L));
        doThrow(new DataAccessResourceFailureException("redis")).when(blacklist).revoke(any(), any());

        assertError(OAuth2ErrorCodes.TEMPORARILY_UNAVAILABLE, () -> provider.authenticate(revocation(ACCESS_TOKEN)));
    }

    private void recordContains(String token, OAuth2Authorization authorization) {
        doAnswer(invocation -> ((Function<OAuth2Authorization, Object>) invocation.getArgument(2)).apply(authorization))
                .when(rowLock).withLock(org.mockito.ArgumentMatchers.eq(token), isNull(), any());
    }

    private static OAuth2TokenRevocationAuthenticationToken revocation(String token) {
        return new OAuth2TokenRevocationAuthenticationToken(token, CLIENT_PRINCIPAL, null);
    }

    private static Jwt accessToken(String clientId, long tenantId) {
        return Jwt.withTokenValue("t").header("alg", "RS256").claim("client_id", clientId)
                .claim(AuthorizationFacts.TENANT_CLAIM, String.valueOf(tenantId))
                .claim(AuthorizationFacts.SUBJECT_TYPE_CLAIM, AuthorizationFacts.SUBJECT_USER).claim("sub", "42")
                .claim(AuthorizationFacts.SESSION_EPOCH_CLAIM, "1")
                .claim(AuthorizationFacts.CREDENTIAL_VERSION_CLAIM, "1").jti("jti-access-1")
                .expiresAt(Instant.parse("2026-12-15T00:10:00Z")).build();
    }

    private static void assertError(String errorCode, org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOf(OAuth2AuthenticationException.class)
                .satisfies(thrown -> assertThat(((OAuth2AuthenticationException) thrown).getError().getErrorCode())
                        .isEqualTo(errorCode));
    }
}
