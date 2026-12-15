package cn.ac.fage.accessmesh.access.auth.oauth2;

import cn.ac.fage.accessmesh.access.auth.security.AuthFailureLog;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenRevocationAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

/**
 * 令牌撤销端点（T-ACCESS-183，RFC 7009）：授权记录里的失效标记与访问令牌的撤销黑名单一起写。
 * <p>
 * 框架只把被撤销的令牌在授权记录里标记失效。访问令牌是自包含的 JWT，资源方离线验签只看令牌本身，
 * 记录里的失效标记要靠自省才能看到——所以作废访问令牌时另把 {@code jti} 写进撤销黑名单，这是给资源方的
 * 即时失效通道。随刷新轮换出去的旧访问令牌在授权记录里已经查不到，只靠黑名单撤销。
 * </p>
 * <p>
 * 令牌只能由它的所属客户端撤销：先核对归属，再写任何东西。黑名单只对验签通过的访问令牌写入，
 * 验签不过的不写——否则任何人都能拿任意字符串制造黑名单键。
 * </p>
 * <p>
 * 授权记录的改写先锁行：框架保存授权记录是整行回写，不锁行会把并发刷新刚写入的新令牌覆盖回旧值。
 * 未知令牌按 RFC 7009 §2.2 同样应答成功；令牌属于其它客户端时回 {@code invalid_client}。
 * </p>
 */
final class TenantTokenRevocationAuthenticationProvider implements AuthenticationProvider {

    private static final Logger log = LoggerFactory.getLogger(TenantTokenRevocationAuthenticationProvider.class);

    private final AuthorizationRowLock rowLock;

    private final TenantOAuth2AuthorizationService authorizations;

    private final OAuth2TokenBlacklist blacklist;

    private final JwtDecoder signatureDecoder;

    TenantTokenRevocationAuthenticationProvider(AuthorizationRowLock rowLock,
            TenantOAuth2AuthorizationService authorizations, OAuth2TokenBlacklist blacklist,
            JwtDecoder signatureDecoder) {
        this.rowLock = rowLock;
        this.authorizations = authorizations;
        this.blacklist = blacklist;
        this.signatureDecoder = signatureDecoder;
    }

    @Override
    public Authentication authenticate(Authentication authentication) throws AuthenticationException {
        OAuth2TokenRevocationAuthenticationToken revocation = (OAuth2TokenRevocationAuthenticationToken) authentication;
        OAuth2ClientAuthenticationToken clientPrincipal = authenticatedClient(revocation);
        RegisteredClient registeredClient = clientPrincipal.getRegisteredClient();
        String token = revocation.getToken();

        try {
            return revoke(revocation, clientPrincipal, registeredClient, token);
        }
        catch (DataAccessException unavailable) {
            // 记录写不进数据库或黑名单写不进 Redis：按无法判定拒绝，不让基础设施故障变成没有协议语义的服务器错误
            log.warn("OAUTH2_STATE_UNAVAILABLE endpoint=revocation reason={} clientIp={}",
                    unavailable.getClass().getSimpleName(), AuthFailureLog.clientIp());
            throw new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.TEMPORARILY_UNAVAILABLE));
        }
    }

    private Authentication revoke(OAuth2TokenRevocationAuthenticationToken revocation, OAuth2ClientAuthenticationToken clientPrincipal,
                                  RegisteredClient registeredClient, String token) {
        OAuth2Token revokedToken = this.rowLock.withLock(token, null, authorization -> {
            if (authorization == null) {
                return null;
            }
            requireOwned(authorization.getRegisteredClientId(), registeredClient);
            this.authorizations.revoke(authorization, token);
            return authorization.getToken(token).getToken();
        });
        if (revokedToken != null) {
            return new OAuth2TokenRevocationAuthenticationToken(revokedToken, clientPrincipal);
        }
        // 授权记录里查不到：刷新令牌与已过期的授权码至此作罢；旧访问令牌按令牌自身的声明核对归属后进黑名单
        blacklistDetachedAccessToken(token, registeredClient);
        return revocation;
    }

    @Override
    public boolean supports(Class<?> authentication) {        return OAuth2TokenRevocationAuthenticationToken.class.isAssignableFrom(authentication);
    }

    /** 令牌端点过滤器已经完成客户端认证；拿不到已认证的客户端一律按 {@code invalid_client} 拒绝。 */
    private static OAuth2ClientAuthenticationToken authenticatedClient(Authentication authentication) {
        if (authentication.getPrincipal() instanceof OAuth2ClientAuthenticationToken clientPrincipal
                && clientPrincipal.isAuthenticated()) {
            return clientPrincipal;
        }
        throw new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_CLIENT));
    }

    /** 撤销请求里的令牌必须属于发起请求的客户端（RFC 7009 §2.1）。 */
    private static void requireOwned(String ownerClientId, RegisteredClient registeredClient) {
        if (!registeredClient.getId().equals(ownerClientId)) {
            throw new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_CLIENT));
        }
    }

    /**
     * 不在授权记录里的访问令牌进黑名单。验签不过的输入直接忽略：刷新令牌不是 JWT，验签不过或已过期的
     * 访问令牌不需要黑名单。验签通过时按令牌里的 {@code client_id} 与 {@code tid} 声明核对归属。
     */
    private void blacklistDetachedAccessToken(String token, RegisteredClient registeredClient) {
        Jwt jwt;
        try {
            jwt = this.signatureDecoder.decode(token);
        }
        catch (JwtException notAnAccessToken) {
            return;
        }
        if (!ownedBy(jwt, registeredClient)) {
            throw new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_CLIENT));
        }
        if (jwt.getExpiresAt() != null) {
            this.blacklist.revoke(jwt.getId(), jwt.getExpiresAt());
        }
    }

    /** 令牌声明里的客户端与租户是否就是发起撤销请求的客户端与其所在租户；声明残缺的令牌不算它的。 */
    private static boolean ownedBy(Jwt jwt, RegisteredClient registeredClient) {
        try {
            return registeredClient.getClientId().equals(jwt.getClaimAsString(AuthorizationFacts.CLIENT_ID_CLAIM))
                    && AuthorizationFacts.fromClaims(jwt).tenantId()
                            == TenantRequestContext.require().tenantId();
        }
        catch (RuntimeException withoutFacts) {
            return false;
        }
    }
}
