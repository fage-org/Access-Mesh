package cn.ac.fage.accessmesh.access.auth.oauth2;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 公开客户端的客户端认证（T-ACCESS-183）：刷新凭登记校验通过，授权码兑换交给框架核验 PKCE；
 * 机密客户端不带密钥刷新被拒。
 */
@ExtendWith(MockitoExtension.class)
class TenantPublicClientAuthenticationProviderTest {

    @Mock
    private AuthenticationProvider codeExchange;

    @Mock
    private RegisteredClientRepository registeredClients;

    private TenantPublicClientAuthenticationProvider provider;

    @BeforeEach
    void setUp() {
        this.provider = new TenantPublicClientAuthenticationProvider(this.codeExchange, this.registeredClients);
    }

    @Test
    @DisplayName("公开客户端刷新：客户端存在、登记为公开且登记了 refresh_token 授权 → 通过并带注册客户端")
    void publicClientRefreshIsAuthenticated() {
        when(this.registeredClients.findByClientId("spa")).thenReturn(client("spa", ClientAuthenticationMethod.NONE, true));

        Authentication result = this.provider.authenticate(refreshRequest("spa"));

        assertThat(result.isAuthenticated()).isTrue();
        assertThat(((OAuth2ClientAuthenticationToken) result).getRegisteredClient().getClientId()).isEqualTo("spa");
        verifyNoInteractions(this.codeExchange);
    }

    @Test
    @DisplayName("机密客户端不带密钥刷新：invalid_client；客户端未知同样 invalid_client")
    void confidentialOrUnknownClientWithoutSecretIsRejected() {
        when(this.registeredClients.findByClientId("app"))
                .thenReturn(client("app", ClientAuthenticationMethod.CLIENT_SECRET_BASIC, true));
        assertError(OAuth2ErrorCodes.INVALID_CLIENT, () -> this.provider.authenticate(refreshRequest("app")));

        when(this.registeredClients.findByClientId("ghost")).thenReturn(null);
        assertError(OAuth2ErrorCodes.INVALID_CLIENT, () -> this.provider.authenticate(refreshRequest("ghost")));
        verifyNoInteractions(this.codeExchange);
    }

    @Test
    @DisplayName("公开客户端没有登记 refresh_token 授权：unauthorized_client")
    void publicClientWithoutRefreshGrantIsUnauthorized() {
        when(this.registeredClients.findByClientId("spa")).thenReturn(client("spa", ClientAuthenticationMethod.NONE, false));

        assertError(OAuth2ErrorCodes.UNAUTHORIZED_CLIENT, () -> this.provider.authenticate(refreshRequest("spa")));
    }

    @Test
    @DisplayName("公开客户端撤销令牌：登记为公开即可通过，不要求 refresh_token 授权；机密客户端撤销被拒")
    void publicClientRevocationIsAuthenticated() {
        when(this.registeredClients.findByClientId("spa")).thenReturn(client("spa", ClientAuthenticationMethod.NONE, false));

        Authentication result = this.provider.authenticate(revocationRequest("spa"));

        assertThat(result.isAuthenticated()).isTrue();
        assertThat(((OAuth2ClientAuthenticationToken) result).getRegisteredClient().getClientId()).isEqualTo("spa");
        verifyNoInteractions(this.codeExchange);

        when(this.registeredClients.findByClientId("app"))
                .thenReturn(client("app", ClientAuthenticationMethod.CLIENT_SECRET_BASIC, true));
        assertError(OAuth2ErrorCodes.INVALID_CLIENT, () -> this.provider.authenticate(revocationRequest("app")));
    }

    @Test
    @DisplayName("授权码兑换的公开客户端请求交给框架核验 PKCE，不查刷新登记；非 NONE 方式的请求不归本提供器")
    void codeExchangeIsDelegatedToTheFramework() {
        OAuth2ClientAuthenticationToken codeRequest = new OAuth2ClientAuthenticationToken("spa",
                ClientAuthenticationMethod.NONE, null, Map.of("grant_type", "authorization_code", "code", "c-1"));
        Authentication authenticated = new OAuth2ClientAuthenticationToken(
                client("spa", ClientAuthenticationMethod.NONE, true), ClientAuthenticationMethod.NONE, null);
        when(this.codeExchange.authenticate(codeRequest)).thenReturn(authenticated);

        assertThat(this.provider.authenticate(codeRequest)).isSameAs(authenticated);
        verifyNoInteractions(this.registeredClients);

        OAuth2ClientAuthenticationToken basicRequest = new OAuth2ClientAuthenticationToken("app",
                ClientAuthenticationMethod.CLIENT_SECRET_BASIC, "secret", Map.of("grant_type", "refresh_token"));
        assertThat(this.provider.authenticate(basicRequest)).isNull();
    }

    private static OAuth2ClientAuthenticationToken refreshRequest(String clientId) {
        return new OAuth2ClientAuthenticationToken(clientId, ClientAuthenticationMethod.NONE, null,
                Map.of("grant_type", "refresh_token", "refresh_token", "r-1"));
    }

    /** 撤销端点上不带授权类型的公开客户端请求。 */
    private static OAuth2ClientAuthenticationToken revocationRequest(String clientId) {
        return new OAuth2ClientAuthenticationToken(clientId, ClientAuthenticationMethod.NONE, null, Map.of("token", "r-1"));
    }

    private static RegisteredClient client(String clientId, ClientAuthenticationMethod method, boolean refreshGrant) {
        RegisteredClient.Builder builder = RegisteredClient.withId("9").clientId(clientId)
                .clientAuthenticationMethod(method)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("https://app.example/cb");
        if (refreshGrant) {
            builder.authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN);
        }
        return builder.build();
    }

    private static void assertError(String errorCode, org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(OAuth2AuthenticationException.class,
                thrown -> assertThat(thrown.getError().getErrorCode()).isEqualTo(errorCode));
    }
}
