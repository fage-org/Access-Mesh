package cn.ac.fage.accessmesh.access.auth.oauth2;

import cn.ac.fage.accessmesh.access.auth.entity.SysOauth2Client;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.core.oidc.IdTokenClaimNames;
import org.springframework.security.oauth2.core.oidc.endpoint.OidcParameterNames;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;
import org.springframework.security.oauth2.server.authorization.token.JwtEncodingContext;

import java.net.URL;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 访问令牌与 ID 令牌的声明定制（T-ACCESS-183）：资源方据 {@code tid}/{@code se}/{@code cv}/{@code subject_type}
 * 核对租户与状态，声明名与取值形态是对外契约；声明随授权记录落库，必须能经记录的 JSON 编解码原样读回。
 */
class TenantTokenCustomizerTest {

    private static final Instant NOW = Instant.parse("2026-12-15T00:00:00Z");

    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private static final long CHAIN_SECONDS = 1200;

    private static final String KID = "access-service-test-kid";

    private static final RegisteredClient CLIENT = RegisteredClient.withId("7").clientId("app")
            .clientSecret("secret").clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
            .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
            .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
            .redirectUri("https://app.example/cb").scope("openid").scope("profile")
            .clientSettings(ClientSettings.builder().build())
            .tokenSettings(TokenSettings.builder().accessTokenTimeToLive(Duration.ofMinutes(10)).build())
            .build();

    private final TenantRegisteredClientRepository clients = mock(TenantRegisteredClientRepository.class);

    private final TenantTokenCustomizer customizer = new TenantTokenCustomizer(clients, properties(), CLOCK);

    private static OAuth2ServerProperties properties() {
        return new OAuth2ServerProperties(new OAuth2ServerProperties.Issuer("https://access.example"),
                new OAuth2ServerProperties.Signing(KID, List.of(KID + "=private-key-material")), null);
    }

    @BeforeEach
    void bindTenant() {
        TenantRequestContext.bind(new TenantRequestContext(1L, "acme", "https://access.example/oauth2/acme", 1L));
    }

    @AfterEach
    void unbindTenant() {
        TenantRequestContext.clear();
    }

    @Test
    @DisplayName("用户委托访问令牌：声明齐全，scope 为排序后的空格分隔串，aud 取客户端登记的受众，exp 不超过委托链期限")
    void userAccessTokenCarriesDelegationFacts() {
        when(clients.clientRow(any(), eq(7L))).thenReturn(clientRow("api-1, api-2"));
        // 客户端的有效期 1 小时，链只剩 20 分钟：令牌随链到期
        JwtEncodingContext context = userContext(Set.of("profile", "openid"), Duration.ofSeconds(CHAIN_SECONDS), 3600);

        customizer.customize(context);

        Map<String, Object> claims = context.getClaims().build().getClaims();
        assertThat(context.getJwsHeader().build().getKeyId()).as("签发密钥由当前 kid 指定").isEqualTo(KID);
        assertThat(claims).containsEntry("client_id", "app").containsEntry("scope", "openid profile")
                .containsEntry("tid", "1").containsEntry("subject_type", "USER").containsEntry("se", "1")
                .containsEntry("cv", "1");
        assertThat(claims.get("aud")).as("客户端登记了受众才写 aud").isEqualTo(List.of("api-1", "api-2"));
        assertThat(claims).containsEntry("chain_iat", NOW.getEpochSecond())
                .containsEntry("chain_exp", NOW.plusSeconds(CHAIN_SECONDS).getEpochSecond());
        assertThat(claims.get("exp")).as("令牌有效期不超过链的剩余时间")
                .isEqualTo(NOW.plusSeconds(CHAIN_SECONDS));
        assertThat(claims).containsEntry("iat", NOW).containsEntry("sub", "42");
    }

    @Test
    @DisplayName("客户端没登记受众时不写 aud；链剩余时间充裕时令牌按客户端的有效期到期")
    void noAudienceAndUnclampedExpiry() {
        when(clients.clientRow(any(), eq(7L))).thenReturn(clientRow(null));
        JwtEncodingContext context = userContext(Set.of("openid"), Duration.ofHours(2), 600);

        customizer.customize(context);

        Map<String, Object> claims = context.getClaims().build().getClaims();
        assertThat(claims).doesNotContainKey("aud").containsEntry("scope", "openid");
        assertThat(claims.get("exp")).isEqualTo(NOW.plusSeconds(600));
    }

    @Test
    @DisplayName("签发时委托链已经到期：invalid_grant，不签出到期时间不晚于签发时间的令牌")
    void expiredChainIsRefusedInsteadOfSigningAnAlreadyExpiredToken() {
        when(clients.clientRow(any(), eq(7L))).thenReturn(clientRow(null));
        // 到期检查通过之后、签发之前跨过了链的到期时刻：记录仍在，链的到期时间不晚于此刻
        for (Instant chainExpiresAt : List.of(NOW, NOW.minusSeconds(1))) {
            AuthorizationFacts expired = AuthorizationFacts.user(1L, 42L, 1L, 1L, NOW.minusSeconds(1200), chainExpiresAt);
            JwtEncodingContext context = JwtEncodingContext.with(JwsHeader.with(SignatureAlgorithm.RS256), baseClaims("42"))
                    .registeredClient(CLIENT).tokenType(OAuth2TokenType.ACCESS_TOKEN)
                    .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE).authorizedScopes(Set.of("openid"))
                    .authorization(expired.stamp(OAuth2Authorization.withRegisteredClient(CLIENT).principalName("42")
                            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE).build()))
                    .build();

            assertThatThrownBy(() -> customizer.customize(context)).isInstanceOfSatisfying(
                    OAuth2AuthenticationException.class,
                    thrown -> assertThat(thrown.getError().getErrorCode()).isEqualTo(OAuth2ErrorCodes.INVALID_GRANT));
        }
    }

    @Test
    @DisplayName("没有授权范围时不写 scope")
    void scopeIsOmittedWhenNothingWasAuthorized() {
        when(clients.clientRow(any(), eq(7L))).thenReturn(clientRow(null));
        JwtEncodingContext context = userContext(Set.of(), Duration.ofHours(2), 600);

        customizer.customize(context);

        assertThat(context.getClaims().build().getClaims()).doesNotContainKey("scope");
    }

    @Test
    @DisplayName("client_credentials 令牌是服务主体：sub 仍是 client_id，没有委托链声明")
    void serviceTokenHasNoDelegationChain() {
        when(clients.clientRow(any(), eq(7L))).thenReturn(clientRow("orders-api"));
        JwtEncodingContext context = serviceContext();

        customizer.customize(context);

        Map<String, Object> claims = context.getClaims().build().getClaims();
        assertThat(claims).containsEntry("subject_type", "SERVICE").containsEntry("tid", "1").containsEntry("se", "1")
                // 服务主体没有用户凭据代次：cv 恒为 0，声明集合与用户令牌一致
                .containsEntry("cv", "0").containsEntry("client_id", "app").containsEntry("scope", "orders")
                .containsEntry("sub", "app").containsEntry("aud", List.of("orders-api"));
        assertThat(claims).doesNotContainKey("chain_iat").doesNotContainKey("chain_exp");
        assertThat(claims.get("exp")).isEqualTo(NOW.plusSeconds(600));
    }

    @Test
    @DisplayName("ID 令牌只追加 tid；其它类型的令牌原样放过")
    void idTokenOnlyGetsTenantClaim() {
        JwtEncodingContext idToken = JwtEncodingContext.with(JwsHeader.with(SignatureAlgorithm.RS256),
                baseClaims("42").claim(IdTokenClaimNames.AZP, "app"))
                .registeredClient(CLIENT).tokenType(new OAuth2TokenType(OidcParameterNames.ID_TOKEN)).build();
        customizer.customize(idToken);
        // 起点声明之外只多出 tid
        assertThat(idToken.getClaims().build().getClaims()).containsOnlyKeys("iss", "sub", "aud", "iat", "nbf",
                "exp", "jti", "azp", "tid").containsEntry("tid", "1");

        JwtEncodingContext other = JwtEncodingContext.with(JwsHeader.with(SignatureAlgorithm.RS256), baseClaims("42"))
                .registeredClient(CLIENT).tokenType(new OAuth2TokenType("custom")).build();
        customizer.customize(other);
        assertThat(other.getClaims().build().getClaims()).doesNotContainKey("tid");
    }

    @Test
    @DisplayName("用户委托令牌缺少授权事实：签发失败，不签出没有租户事实的令牌")
    void userTokenWithoutFactsIsRefused() {
        JwtEncodingContext context = JwtEncodingContext.with(JwsHeader.with(SignatureAlgorithm.RS256), baseClaims("42"))
                .registeredClient(CLIENT).tokenType(OAuth2TokenType.ACCESS_TOKEN)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .authorization(OAuth2Authorization.withRegisteredClient(CLIENT).principalName("42")
                        .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE).build())
                .build();
        assertThatIllegalStateException().isThrownBy(() -> customizer.customize(context))
                .withMessageContaining("缺少授权事实");
    }

    @Test
    @DisplayName("定制出的声明能经授权记录的 JSON 编解码原样读回，值类型都在序列化白名单内")
    void customizedClaimsSurviveAuthorizationRecordPersistence() throws Exception {
        when(clients.clientRow(any(), eq(7L))).thenReturn(clientRow("api-1, api-2"));
        JwtEncodingContext user = userContext(Set.of("profile", "openid"), Duration.ofHours(2), 600);
        JwtEncodingContext service = serviceContext();
        customizer.customize(user);
        customizer.customize(service);

        var json = TenantOAuth2AuthorizationService.authorizationJson();
        for (Map<String, Object> claims : List.of(user.getClaims().build().getClaims(),
                service.getClaims().build().getClaims())) {
            for (Object value : claims.values()) {
                assertThat(value.getClass()).as("声明值的类型 %s", value.getClass().getName())
                        // iss 由框架的 JwtClaimsSet.Builder 存成 URL
                        .isIn(String.class, Long.class, Instant.class, URL.class, ArrayList.class);
            }
            Map<String, Object> restored = json.readValue(json.writeValueAsString(claims),
                    json.getTypeFactory().constructMapType(Map.class, String.class, Object.class));
            assertThat(restored).containsExactlyInAnyOrderEntriesOf(claims);
        }
    }

    private JwtEncodingContext userContext(Set<String> scopes, Duration chain, long accessTokenTtlSeconds) {
        AuthorizationFacts facts = AuthorizationFacts.user(1L, 42L, 1L, 1L, NOW, NOW.plus(chain));
        OAuth2Authorization authorization = facts.stamp(
                OAuth2Authorization.withRegisteredClient(CLIENT).principalName("42")
                        .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE).build());
        TokenSettings settings = TokenSettings.builder()
                .accessTokenTimeToLive(Duration.ofSeconds(accessTokenTtlSeconds)).build();
        RegisteredClient client = RegisteredClient.from(CLIENT).tokenSettings(settings).build();
        // 框架只在授权范围非空时写 scope（集合形态）
        JwtClaimsSet.Builder claims = baseClaims("42");
        if (!scopes.isEmpty()) {
            claims.claim(OAuth2ParameterNames.SCOPE, scopes);
        }
        return JwtEncodingContext.with(JwsHeader.with(SignatureAlgorithm.RS256), claims).registeredClient(client)
                .tokenType(OAuth2TokenType.ACCESS_TOKEN)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE).authorizedScopes(scopes)
                .authorization(authorization).build();
    }

    /**
     * 与框架 JwtGenerator 交给定制器的起点一致：iss、sub（主体名）、aud=[client_id]、iat、nbf、exp、jti。
     * scope 只在授权范围非空时由调用方追加（集合形态），ID 令牌另有 azp。
     */
    private static JwtClaimsSet.Builder baseClaims(String subject) {
        return JwtClaimsSet.builder().issuer("https://access.example/oauth2/acme").subject(subject)
                .audience(List.of("app")).issuedAt(NOW).notBefore(NOW).expiresAt(NOW.plusSeconds(600)).id("jti-1");
    }

    /** client_credentials 的访问令牌：框架把主体名（client_id）写成 sub。 */
    private static JwtEncodingContext serviceContext() {
        return JwtEncodingContext.with(JwsHeader.with(SignatureAlgorithm.RS256),
                baseClaims("app").claim(OAuth2ParameterNames.SCOPE, Set.of("orders")))
                .registeredClient(CLIENT).tokenType(OAuth2TokenType.ACCESS_TOKEN)
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS).authorizedScopes(Set.of("orders"))
                .build();
    }

    private static SysOauth2Client clientRow(String audiences) {
        SysOauth2Client row = new SysOauth2Client();
        row.setId(7L);
        row.setTenantId(1L);
        row.setClientId("app");
        row.setAudiences(audiences);
        return row;
    }
}
