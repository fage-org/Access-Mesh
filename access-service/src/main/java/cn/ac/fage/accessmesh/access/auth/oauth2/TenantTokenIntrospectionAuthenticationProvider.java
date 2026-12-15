package cn.ac.fage.accessmesh.access.auth.oauth2;

import cn.ac.fage.accessmesh.access.auth.security.AuthFailureLog;
import cn.ac.fage.accessmesh.access.tenant.service.TenantGateUnavailableException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenIntrospection;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenIntrospectionAuthenticationToken;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;

/**
 * 令牌自省端点的外层包装（T-ACCESS-183）：框架只看授权记录里的失效标记与有效期；这之后再核对一遍当前状态，
 * 任一不成立就按 {@code active=false} 应答。
 * <p>
 * 访问令牌核对撤销黑名单、签发它的客户端仍启用、租户与用户状态、委托链期限；刷新令牌核对授权记录里的
 * 事实与当前状态。自省不限定令牌归属：任何已认证的机密客户端都能自省本租户的令牌（供资源方校验接入的令牌），
 * 沿用框架行为。状态读不到可信结果时回 {@code temporarily_unavailable}。
 * </p>
 */
final class TenantTokenIntrospectionAuthenticationProvider implements AuthenticationProvider {

    private static final Logger log = LoggerFactory.getLogger(TenantTokenIntrospectionAuthenticationProvider.class);

    private static final String ACTIVE = "active";

    private final AuthenticationProvider delegate;

    private final TenantOAuth2AuthorizationService authorizations;

    private final OAuth2AuthorizationStateValidator states;

    private final JwtDecoder signatureDecoder;

    private final Clock clock;

    TenantTokenIntrospectionAuthenticationProvider(AuthenticationProvider delegate,
            TenantOAuth2AuthorizationService authorizations, OAuth2AuthorizationStateValidator states,
            JwtDecoder signatureDecoder) {
        this(delegate, authorizations, states, signatureDecoder, Clock.systemUTC());
    }

    TenantTokenIntrospectionAuthenticationProvider(AuthenticationProvider delegate,
            TenantOAuth2AuthorizationService authorizations, OAuth2AuthorizationStateValidator states,
            JwtDecoder signatureDecoder, Clock clock) {
        this.delegate = delegate;
        this.authorizations = authorizations;
        this.states = states;
        this.signatureDecoder = signatureDecoder;
        this.clock = clock;
    }

    @Override
    public Authentication authenticate(Authentication authentication) throws AuthenticationException {
        try {
            Authentication result = this.delegate.authenticate(authentication);
            if (!(result instanceof OAuth2TokenIntrospectionAuthenticationToken introspection) || !isActive(introspection)) {
                return result;
            }
            return staleReason(introspection.getToken()) == null ? result : inactive(introspection);
        }
        catch (TenantGateUnavailableException | OAuth2StateUnavailableException | DataAccessException unavailable) {
            // 状态读不到可信结果：不按「没发现问题」应答 active，也不让基础设施故障变成没有协议语义的服务器错误
            log.warn("OAUTH2_STATE_UNAVAILABLE endpoint=introspection reason={} clientIp={}",
                    unavailable.getClass().getSimpleName(), AuthFailureLog.clientIp());
            throw new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.TEMPORARILY_UNAVAILABLE));
        }
    }

    @Override
    public boolean supports(Class<?> authentication) {
        return OAuth2TokenIntrospectionAuthenticationToken.class.isAssignableFrom(authentication);
    }

    private static boolean isActive(OAuth2TokenIntrospectionAuthenticationToken introspection) {
        Map<String, Object> claims = introspection.getTokenClaims().getClaims();
        return claims != null && Boolean.TRUE.equals(claims.get(ACTIVE));
    }

    /** 状态仍成立返回 null；否则返回原因。访问令牌是 JWT，验不过签名的按刷新令牌核对。 */
    private String staleReason(String token) {
        Jwt jwt;
        try {
            jwt = this.signatureDecoder.decode(token);
        }
        catch (JwtException notAnAccessToken) {
            return staleAuthorizationReason(token);
        }
        TenantRequestContext tenant = TenantRequestContext.current();
        return tenant == null ? "introspection without tenant context" : this.states.verifyAccessToken(jwt, tenant);
    }

    private String staleAuthorizationReason(String token) {
        OAuth2Authorization authorization = this.authorizations.findByToken(token, OAuth2TokenType.REFRESH_TOKEN);
        AuthorizationFacts facts = authorization == null ? null : AuthorizationFacts.from(authorization);
        if (facts == null) {
            return "authorization without tenant facts";
        }
        if (this.states.chainExpired(facts, Instant.now(this.clock))) {
            return "delegation chain expired";
        }
        return this.states.verify(facts);
    }

    private static OAuth2TokenIntrospectionAuthenticationToken inactive(
            OAuth2TokenIntrospectionAuthenticationToken introspection) {
        return new OAuth2TokenIntrospectionAuthenticationToken(introspection.getToken(),
                (Authentication) introspection.getPrincipal(), OAuth2TokenIntrospection.builder().build());
    }
}
