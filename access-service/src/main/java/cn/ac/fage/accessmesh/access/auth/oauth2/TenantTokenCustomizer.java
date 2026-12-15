package cn.ac.fage.accessmesh.access.auth.oauth2;

import cn.ac.fage.accessmesh.access.auth.entity.SysOauth2Client;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.core.oidc.IdTokenClaimNames;
import org.springframework.security.oauth2.core.oidc.endpoint.OidcParameterNames;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.token.JwtEncodingContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenCustomizer;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 访问令牌与 ID 令牌的声明定制（T-ACCESS-183）。
 * <p>
 * 访问令牌在框架的标准声明之外带 {@code tid}（租户）、{@code se}（签发时的会话代次）、{@code cv}（签发时的
 * 凭据代次）、{@code subject_type}（{@code USER} / {@code SERVICE}）、{@code client_id}，用户委托令牌另带
 * {@code chain_iat} / {@code chain_exp}（委托链起止，Unix 秒）。资源方据这些声明核对租户与状态；ID 令牌只追加
 * {@code tid}。{@code scope} 是空格分隔的字符串，{@code aud} 沿用既有口径：客户端登记了受众时写受众列表，
 * 没登记就不写（框架默认两者分别是数组与 client_id）。
 * </p>
 * <p>
 * 用户委托令牌的有效期不超过委托链的剩余时间：链快到期时访问令牌随链一起到期。
 * </p>
 */
public final class TenantTokenCustomizer implements OAuth2TokenCustomizer<JwtEncodingContext> {

    private final TenantRegisteredClientRepository clients;

    private final OAuth2ServerProperties properties;

    private final Clock clock;

    public TenantTokenCustomizer(TenantRegisteredClientRepository clients, OAuth2ServerProperties properties) {
        this(clients, properties, Clock.systemUTC());
    }

    TenantTokenCustomizer(TenantRegisteredClientRepository clients, OAuth2ServerProperties properties, Clock clock) {
        this.clients = clients;
        this.properties = properties;
        this.clock = clock;
    }

    @Override
    public void customize(JwtEncodingContext context) {
        TenantRequestContext tenant = TenantRequestContext.require();
        // 轮换期间清单里有多把密钥：不指定 kid 时编码器会命中其中任意一把，签出来的令牌对不上当前密钥
        context.getJwsHeader().keyId(properties.signing().activeKid());
        JwtClaimsSet.Builder claims = context.getClaims();
        if (OidcParameterNames.ID_TOKEN.equals(context.getTokenType().getValue())) {
            claims.claim(AuthorizationFacts.TENANT_CLAIM, String.valueOf(tenant.tenantId()));
            return;
        }
        if (!OAuth2TokenType.ACCESS_TOKEN.equals(context.getTokenType())) {
            return;
        }
        RegisteredClient client = context.getRegisteredClient();
        claims.claim(AuthorizationFacts.CLIENT_ID_CLAIM, client.getClientId());
        if (!context.getAuthorizedScopes().isEmpty()) {
            // 框架把 scope 写成数组；这里沿用现行口径写成空格分隔的字符串（RFC 9068），资源方的解析方式不变
            claims.claim(OAuth2ParameterNames.SCOPE,
                    context.getAuthorizedScopes().stream().sorted().collect(Collectors.joining(" ")));
        }
        List<String> audiences = audiences(tenant, client);
        if (audiences.isEmpty()) {
            claims.claims(values -> values.remove(IdTokenClaimNames.AUD));
        }
        else {
            claims.audience(audiences);
        }

        AuthorizationFacts facts = factsOf(context, tenant);
        claims.claim(AuthorizationFacts.TENANT_CLAIM, String.valueOf(facts.tenantId()));
        claims.claim(AuthorizationFacts.SUBJECT_TYPE_CLAIM, facts.subjectType());
        claims.claim(AuthorizationFacts.SESSION_EPOCH_CLAIM, String.valueOf(facts.sessionEpoch()));
        claims.claim(AuthorizationFacts.CREDENTIAL_VERSION_CLAIM, String.valueOf(facts.credentialVersion()));
        if (facts.chainExpiresAt() != null) {
            // 兑换与刷新入口查过链是否到期，到这里已过去片刻：此刻已经到期的链不再签发令牌
            if (facts.chainExpired(this.clock.instant())) {
                throw new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_GRANT));
            }
            claims.claim(AuthorizationFacts.CHAIN_ISSUED_AT_CLAIM, facts.chainIssuedAt().getEpochSecond());
            claims.claim(AuthorizationFacts.CHAIN_EXPIRES_AT_CLAIM, facts.chainExpiresAtEpochSeconds());
            Instant unclamped = clock.instant().plus(client.getTokenSettings().getAccessTokenTimeToLive());
            if (facts.chainExpiresAt().isBefore(unclamped)) {
                claims.expiresAt(facts.chainExpiresAt());
            }
        }
    }

    /** 令牌声明对应的事实：client_credentials 是服务主体；用户委托令牌取授权记录里盖章的事实。 */
    private static AuthorizationFacts factsOf(JwtEncodingContext context, TenantRequestContext tenant) {
        if (AuthorizationGrantType.CLIENT_CREDENTIALS.equals(context.getAuthorizationGrantType())) {
            return AuthorizationFacts.service(tenant.tenantId(), tenant.sessionEpoch());
        }
        OAuth2Authorization authorization = context.getAuthorization();
        AuthorizationFacts facts = authorization == null ? null : AuthorizationFacts.from(authorization);
        if (facts == null || !AuthorizationFacts.SUBJECT_USER.equals(facts.subjectType())) {
            throw new IllegalStateException("用户委托令牌缺少授权事实：授权记录没有在签发授权码时盖章");
        }
        return facts;
    }

    /** 客户端登记的令牌受众；同一请求里客户端行只读一次。 */
    private List<String> audiences(TenantRequestContext tenant, RegisteredClient client) {
        SysOauth2Client row = clients.clientRow(tenant, Long.parseLong(client.getId()));
        List<String> audiences = new ArrayList<>();
        if (row != null && row.getAudiences() != null) {
            for (String audience : row.getAudiences().split(",")) {
                if (!audience.isBlank()) {
                    audiences.add(audience.strip());
                }
            }
        }
        return audiences;
    }
}
