package cn.ac.fage.accessmesh.access.auth.oauth2;

import org.springframework.security.crypto.keygen.Base64StringKeyGenerator;
import org.springframework.security.crypto.keygen.StringKeyGenerator;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator;

import java.time.Clock;
import java.time.Instant;
import java.util.Base64;

/**
 * 刷新令牌生成器（T-ACCESS-183）：不透明的随机值（与框架默认生成器同一强度），有效期不超过委托链的绝对期限。
 * <p>
 * 框架默认生成器有两个差异，所以在这里自己生成：
 * </p>
 * <ul>
 *   <li>每枚刷新令牌按客户端的 refreshTokenTTL 重新计满，轮换可以无限续期；这里把到期时间压到链的
 *       {@code chain_exp}，到期后必须重新授权（链期限不设全局独立配置）。</li>
 *   <li>授权码流程下框架不给公开客户端签发刷新令牌。本产品的公开客户端凭刷新令牌轮换（契约 §6.3 公开客户端
 *       示例的用法），这里照常签发；刷新入口见 {@link TenantPublicClientAuthenticationConverter}。</li>
 * </ul>
 */
final class DelegationChainRefreshTokenGenerator implements OAuth2TokenGenerator<OAuth2Token> {

    /** 96 字节熵的 Base64URL 随机值，与框架默认生成器一致。 */
    private final StringKeyGenerator keyGenerator =
            new Base64StringKeyGenerator(Base64.getUrlEncoder().withoutPadding(), 96);

    private final Clock clock;

    DelegationChainRefreshTokenGenerator() {
        this(Clock.systemUTC());
    }

    DelegationChainRefreshTokenGenerator(Clock clock) {
        this.clock = clock;
    }

    @Override
    public OAuth2Token generate(OAuth2TokenContext context) {
        if (!OAuth2TokenType.REFRESH_TOKEN.equals(context.getTokenType())) {
            return null;
        }
        RegisteredClient client = context.getRegisteredClient();
        // 只给用户委托签发刷新令牌；client_credentials 的服务主体直接重新申请令牌即可，不存在需要续期的委托
        AuthorizationGrantType grant = context.getAuthorizationGrantType();
        boolean delegation = AuthorizationGrantType.AUTHORIZATION_CODE.equals(grant)
                || AuthorizationGrantType.REFRESH_TOKEN.equals(grant);
        if (!delegation || !client.getAuthorizationGrantTypes().contains(AuthorizationGrantType.REFRESH_TOKEN)) {
            return null;
        }
        AuthorizationFacts facts = context.getAuthorization() == null ? null
                : AuthorizationFacts.from(context.getAuthorization());
        Instant issuedAt = clock.instant();
        // 刷新入口查过链是否到期，到这里已过去片刻：此刻已经到期的链不再签发，否则令牌的到期时间不晚于签发时间
        if (facts != null && facts.chainExpired(issuedAt)) {
            throw new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_GRANT));
        }
        Instant expiresAt = issuedAt.plus(client.getTokenSettings().getRefreshTokenTimeToLive());
        if (facts != null && facts.chainExpiresAt() != null && facts.chainExpiresAt().isBefore(expiresAt)) {
            expiresAt = facts.chainExpiresAt();
        }
        return new OAuth2RefreshToken(keyGenerator.generateKey(), issuedAt, expiresAt);
    }
}
