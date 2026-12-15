package cn.ac.fage.accessmesh.access.auth.oauth2;

import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationCode;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;

import java.security.Principal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 协议面单测共用的夹具：注册客户端与带委托链事实、三枚令牌的授权记录（T-ACCESS-183）。
 */
final class OAuth2TestFixtures {

    static final Instant NOW = Instant.parse("2026-12-15T00:00:00Z");

    static final String ACCESS_JTI = "jti-access-1";

    static final String CODE = "code-1";

    static final String ACCESS_TOKEN = "access-1";

    static final String REFRESH_TOKEN = "refresh-1";

    /** 租户 1 的客户端 {@code app}（行 id 7）。 */
    static final RegisteredClient CLIENT = client("7", "app");

    /** 同租户的另一个客户端：用来验证令牌只能由所属客户端操作。 */
    static final RegisteredClient OTHER_CLIENT = client("8", "other-app");

    static final Authentication CLIENT_PRINCIPAL = new OAuth2ClientAuthenticationToken(CLIENT,
            ClientAuthenticationMethod.CLIENT_SECRET_BASIC, "secret");

    static final Authentication OTHER_CLIENT_PRINCIPAL = new OAuth2ClientAuthenticationToken(OTHER_CLIENT,
            ClientAuthenticationMethod.CLIENT_SECRET_BASIC, "other-secret");

    /** 委托链事实：租户 1、用户 42，会话代次与凭据代次都是 1，链在 {@value #NOW} 起一年内有效。 */
    static final AuthorizationFacts FACTS = AuthorizationFacts.user(1L, 42L, 1L, 1L, NOW, NOW.plus(Duration.ofDays(365)));

    private OAuth2TestFixtures() {
    }

    /** {@link #CLIENT} 的授权码授权记录，盖有 {@link #FACTS}：三枚令牌都未消费。 */
    static OAuth2Authorization delegation() {
        return delegationOf(CLIENT);
    }

    /** 已兑换的授权码授权：授权码失效，访问令牌（{@value #ACCESS_JTI}）与刷新令牌仍然有效。 */
    static OAuth2Authorization consumedCode() {
        OAuth2Authorization delegation = delegation();
        return OAuth2Authorization.from(delegation)
                .invalidate(delegation.getToken(OAuth2AuthorizationCode.class).getToken()).build();
    }

    /** 没有盖章（缺少委托链事实）的授权记录：签发授权码时没盖上的那种。 */
    static OAuth2Authorization withoutFacts() {
        return withTokens(OAuth2Authorization.withRegisteredClient(CLIENT).principalName("42")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .attribute(Principal.class.getName(), UsernamePasswordAuthenticationToken.authenticated("42", "n/a", List.of()))
                .authorizedScopes(Set.of("openid")).build());
    }

    /** 指定客户端名下、盖有 {@link #FACTS} 的授权码授权记录。 */
    static OAuth2Authorization delegationOf(RegisteredClient client) {
        return withTokens(FACTS.stamp(OAuth2Authorization.withRegisteredClient(client).principalName("42")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .attribute(Principal.class.getName(), UsernamePasswordAuthenticationToken.authenticated("42", "n/a", List.of()))
                .authorizedScopes(Set.of("openid")).build()));
    }

    private static RegisteredClient client(String id, String clientId) {
        return RegisteredClient.withId(id).clientId(clientId).clientSecret("secret")
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
                .redirectUri("https://app.example/cb").scope("openid")
                .clientSettings(ClientSettings.builder().build())
                .tokenSettings(TokenSettings.builder().accessTokenTimeToLive(Duration.ofMinutes(10))
                        .reuseRefreshTokens(false).build())
                .build();
    }

    private static OAuth2Authorization withTokens(OAuth2Authorization authorization) {
        OAuth2AuthorizationCode code = new OAuth2AuthorizationCode(CODE, NOW, NOW.plusSeconds(300));
        OAuth2AccessToken access = new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, ACCESS_TOKEN, NOW,
                NOW.plusSeconds(600), Set.of("openid"));
        OAuth2RefreshToken refresh = new OAuth2RefreshToken(REFRESH_TOKEN, NOW, NOW.plus(Duration.ofDays(7)));
        return OAuth2Authorization.from(authorization)
                .token(code)
                .token(access, metadata -> {
                    metadata.put(OAuth2Authorization.Token.CLAIMS_METADATA_NAME, Map.of("jti", ACCESS_JTI, "sub", "42"));
                })
                .refreshToken(refresh)
                .build();
    }
}
