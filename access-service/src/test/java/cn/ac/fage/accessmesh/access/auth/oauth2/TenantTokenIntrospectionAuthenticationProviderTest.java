package cn.ac.fage.accessmesh.access.auth.oauth2;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidationException;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenIntrospection;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenIntrospectionAuthenticationToken;

import java.util.List;
import java.util.Map;

import static cn.ac.fage.accessmesh.access.auth.oauth2.OAuth2TestFixtures.ACCESS_TOKEN;
import static cn.ac.fage.accessmesh.access.auth.oauth2.OAuth2TestFixtures.CLIENT_PRINCIPAL;
import static cn.ac.fage.accessmesh.access.auth.oauth2.OAuth2TestFixtures.NOW;
import static cn.ac.fage.accessmesh.access.auth.oauth2.OAuth2TestFixtures.REFRESH_TOKEN;
import static cn.ac.fage.accessmesh.access.auth.oauth2.OAuth2TestFixtures.delegation;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 令牌自省的外层包装（T-ACCESS-183）：框架判为有效之后，按当前状态再核对一遍；状态读不到可信结果时回
 * {@code temporarily_unavailable}，不按「没发现问题」应答 active。
 */
@ExtendWith(MockitoExtension.class)
class TenantTokenIntrospectionAuthenticationProviderTest {

    private static final String ISSUER = "https://access.example/oauth2/acme";

    @Mock
    private AuthenticationProvider delegate;

    @Mock
    private TenantOAuth2AuthorizationService authorizations;

    @Mock
    private OAuth2AuthorizationStateValidator states;

    @Mock
    private JwtDecoder signatureDecoder;

    private TenantTokenIntrospectionAuthenticationProvider provider;

    @BeforeEach
    void setUp() {
        this.provider = new TenantTokenIntrospectionAuthenticationProvider(this.delegate, this.authorizations,
                this.states, this.signatureDecoder);
        TenantRequestContext.bind(new TenantRequestContext(1L, "acme", ISSUER, 1L));
    }

    @AfterEach
    void tearDown() {
        TenantRequestContext.clear();
    }

    @Test
    @DisplayName("访问令牌在框架看来有效、当前状态仍成立：原样应答")
    void stillValidAccessTokenIsAnsweredAsIs() {
        var request = request(ACCESS_TOKEN);
        var active = active(ACCESS_TOKEN);
        when(this.delegate.authenticate(request)).thenReturn(active);
        Jwt jwt = accessToken();
        when(this.signatureDecoder.decode(ACCESS_TOKEN)).thenReturn(jwt);
        when(this.states.verifyAccessToken(jwt, TenantRequestContext.current())).thenReturn(null);

        assertThat(this.provider.authenticate(request)).isSameAs(active);
    }

    @Test
    @DisplayName("当前状态不成立（已撤销、用户停用……）：改答 active=false；刷新令牌按授权记录里的事实核对")
    void staleTokensBecomeInactive() {
        var request = request(ACCESS_TOKEN);
        when(this.delegate.authenticate(request)).thenReturn(active(ACCESS_TOKEN));
        Jwt jwt = accessToken();
        when(this.signatureDecoder.decode(ACCESS_TOKEN)).thenReturn(jwt);
        when(this.states.verifyAccessToken(jwt, TenantRequestContext.current())).thenReturn("access token revoked");

        assertThat(isActive(this.provider.authenticate(request))).isFalse();

        var refreshRequest = request(REFRESH_TOKEN);
        when(this.delegate.authenticate(refreshRequest)).thenReturn(active(REFRESH_TOKEN));
        when(this.signatureDecoder.decode(REFRESH_TOKEN))
                .thenThrow(new JwtValidationException("不是 JWT", List.of(new OAuth2Error(OAuth2ErrorCodes.INVALID_TOKEN))));
        when(this.authorizations.findByToken(REFRESH_TOKEN, OAuth2TokenType.REFRESH_TOKEN)).thenReturn(delegation());
        when(this.states.verify(OAuth2TestFixtures.FACTS)).thenReturn("credential changed");

        assertThat(isActive(this.provider.authenticate(refreshRequest))).isFalse();
    }

    @Test
    @DisplayName("框架没认出令牌：原样应答，不做状态核对")
    void unknownTokenIsAnsweredAsIs() {
        var request = request("junk");
        when(this.delegate.authenticate(request)).thenReturn(request);

        assertThat(this.provider.authenticate(request)).isSameAs(request);
        verifyNoInteractions(this.signatureDecoder, this.states, this.authorizations);
    }

    @Test
    @DisplayName("状态读不到可信结果（门禁、黑名单或存储故障）：temporarily_unavailable")
    void unavailableStateIsTemporarilyUnavailable() {
        var request = request(ACCESS_TOKEN);
        when(this.delegate.authenticate(request)).thenReturn(active(ACCESS_TOKEN));
        Jwt jwt = accessToken();
        when(this.signatureDecoder.decode(ACCESS_TOKEN)).thenReturn(jwt);
        when(this.states.verifyAccessToken(jwt, TenantRequestContext.current()))
                .thenThrow(new OAuth2StateUnavailableException(new IllegalStateException("redis")));

        assertTemporarilyUnavailable(() -> this.provider.authenticate(request));

        var other = request("junk");
        when(this.delegate.authenticate(other)).thenThrow(new DataAccessResourceFailureException("postgres"));
        assertTemporarilyUnavailable(() -> this.provider.authenticate(other));
    }

    private static OAuth2TokenIntrospectionAuthenticationToken request(String token) {
        return new OAuth2TokenIntrospectionAuthenticationToken(token, CLIENT_PRINCIPAL,
                OAuth2TokenIntrospection.builder().build());
    }

    private static OAuth2TokenIntrospectionAuthenticationToken active(String token) {
        return new OAuth2TokenIntrospectionAuthenticationToken(token, CLIENT_PRINCIPAL,
                OAuth2TokenIntrospection.builder().claim("active", true).build());
    }

    private static Jwt accessToken() {
        return Jwt.withTokenValue("t").header("alg", "RS256").claim("tid", "1").claim("se", "1").claim("cv", "1")
                .claim("subject_type", "USER").claim("sub", "42").claim("client_id", "app").jti("jti-access-1")
                .issuedAt(NOW).expiresAt(NOW.plusSeconds(600)).build();
    }

    /** 与被测代码同一判据：声明里 active 为 true 才算有效。 */
    private static boolean isActive(Authentication authentication) {
        Map<String, Object> claims = ((OAuth2TokenIntrospectionAuthenticationToken) authentication).getTokenClaims()
                .getClaims();
        return claims != null && Boolean.TRUE.equals(claims.get("active"));
    }

    private static void assertTemporarilyUnavailable(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(OAuth2AuthenticationException.class,
                thrown -> assertThat(thrown.getError().getErrorCode())
                        .isEqualTo(OAuth2ErrorCodes.TEMPORARILY_UNAVAILABLE));
    }
}
