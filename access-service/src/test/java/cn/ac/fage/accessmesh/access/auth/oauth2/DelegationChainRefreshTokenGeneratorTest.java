package cn.ac.fage.accessmesh.access.auth.oauth2;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;
import org.springframework.security.oauth2.server.authorization.token.DefaultOAuth2TokenContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenContext;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 刷新令牌的有效期不超过委托链的绝对期限（T-ACCESS-183）；签发时链已经到期则按 {@code invalid_grant} 拒绝，
 * 不让「到期时间不晚于签发时间」的令牌走到构造器的断言上。
 */
class DelegationChainRefreshTokenGeneratorTest {

    private static final Instant NOW = Instant.parse("2026-12-15T00:00:00Z");

    private static final RegisteredClient CLIENT = RegisteredClient.withId("7").clientId("app")
            .clientSecret("secret").clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
            .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
            .redirectUri("https://app.example/cb").scope("openid")
            .clientSettings(ClientSettings.builder().build())
            .tokenSettings(TokenSettings.builder().refreshTokenTimeToLive(Duration.ofSeconds(1200)).build())
            .build();

    private final DelegationChainRefreshTokenGenerator generator =
            new DelegationChainRefreshTokenGenerator(Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    @DisplayName("刷新令牌的有效期不超过委托链期限：链快到期时随链到期，链期限充裕时按客户端的有效期")
    void refreshTokenExpiresNoLaterThanTheChain() {
        OAuth2RefreshToken nearEnd = generate(AuthorizationFacts.user(1L, 42L, 1L, 1L, NOW.minusSeconds(1140), NOW.plusSeconds(60)));
        OAuth2RefreshToken plenty = generate(AuthorizationFacts.user(1L, 42L, 1L, 1L, NOW.minusSeconds(60), NOW.plusSeconds(3600)));

        assertThat(nearEnd.getExpiresAt()).isEqualTo(NOW.plusSeconds(60));
        assertThat(plenty.getExpiresAt()).isEqualTo(NOW.plusSeconds(1200));
    }

    @Test
    @DisplayName("签发时委托链已经到期：invalid_grant，不构造到期时间不晚于签发时间的刷新令牌")
    void expiredChainIsRefusedInsteadOfFailingOnTheTokenAssertion() {
        // 到期检查通过之后、签发之前跨过了链的到期时刻：记录仍在，链的到期时间不晚于此刻
        for (Instant chainExpiresAt : List.of(NOW, NOW.minusSeconds(1))) {
            AuthorizationFacts expired = AuthorizationFacts.user(1L, 42L, 1L, 1L, NOW.minusSeconds(1200), chainExpiresAt);

            assertThatThrownBy(() -> generate(expired)).isInstanceOfSatisfying(OAuth2AuthenticationException.class,
                    thrown -> assertThat(thrown.getError().getErrorCode()).isEqualTo(OAuth2ErrorCodes.INVALID_GRANT));
        }
    }

    private OAuth2RefreshToken generate(AuthorizationFacts facts) {
        return (OAuth2RefreshToken) this.generator.generate(context(facts));
    }

    private static OAuth2TokenContext context(AuthorizationFacts facts) {
        OAuth2Authorization authorization = facts.stamp(OAuth2Authorization.withRegisteredClient(CLIENT)
                .principalName("42").authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE).build());
        return DefaultOAuth2TokenContext.builder().registeredClient(CLIENT).authorization(authorization)
                .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN).tokenType(OAuth2TokenType.REFRESH_TOKEN)
                .build();
    }
}
