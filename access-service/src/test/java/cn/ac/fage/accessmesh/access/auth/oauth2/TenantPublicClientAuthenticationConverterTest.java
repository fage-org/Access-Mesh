package cn.ac.fage.accessmesh.access.auth.oauth2;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.web.authentication.PublicClientAuthenticationConverter;
import org.springframework.security.web.authentication.AuthenticationConverter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 公开客户端的客户端认证转换（T-ACCESS-183）：公开客户端的身份只在令牌端点的刷新请求与撤销端点上凭表单里的
 * client_id 表明；授权码兑换的 PKCE 请求转交框架的转换器，自省端点上任何形式都不产生公开客户端的认证请求。
 */
class TenantPublicClientAuthenticationConverterTest {

    /** 框架的 PKCE 转换器：装配时从框架的转换器链里摘下来，交给本转换器调用。 */
    private final AuthenticationConverter pkce = new PublicClientAuthenticationConverter();

    private final TenantPublicClientAuthenticationConverter converter = new TenantPublicClientAuthenticationConverter(
            AuthorizationServerSettings.builder().build(), this.pkce);

    @Test
    @DisplayName("刷新请求没有任何客户端凭据：按表单里的 client_id 生成公开客户端的认证请求")
    void refreshWithoutCredentialsBecomesPublicClientAuthentication() {
        MockHttpServletRequest request = tokenRequest("refresh_token");
        request.setParameter("client_id", "spa");
        request.setParameter("refresh_token", "r-1");

        OAuth2ClientAuthenticationToken token = (OAuth2ClientAuthenticationToken) this.converter.convert(request);

        assertThat(token.getPrincipal()).isEqualTo("spa");
        assertThat(token.getClientAuthenticationMethod()).isEqualTo(ClientAuthenticationMethod.NONE);
        assertThat(token.getCredentials()).isNull();
        assertThat(token.isAuthenticated()).as("转换只产出未认证的请求").isFalse();
        assertThat(token.getAdditionalParameters()).containsEntry("refresh_token", "r-1")
                .containsEntry("grant_type", "refresh_token").doesNotContainKey("client_id");
    }

    @Test
    @DisplayName("撤销请求没有任何客户端凭据：同样按表单里的 client_id 生成公开客户端的认证请求")
    void revocationWithoutCredentialsBecomesPublicClientAuthentication() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/oauth2/acme/revoke");
        request.setParameter("client_id", "spa");
        request.setParameter("token", "r-1");

        OAuth2ClientAuthenticationToken token = (OAuth2ClientAuthenticationToken) this.converter.convert(request);

        assertThat(token.getPrincipal()).isEqualTo("spa");
        assertThat(token.getClientAuthenticationMethod()).isEqualTo(ClientAuthenticationMethod.NONE);
        assertThat(token.getAdditionalParameters()).containsEntry("token", "r-1").doesNotContainKey("client_id")
                .doesNotContainKey("grant_type");
    }

    @Test
    @DisplayName("令牌端点上的授权码兑换（PKCE）原样转交框架的转换器；其它授权类型不归本转换器")
    void codeExchangeIsDelegatedToTheFrameworkPkceConverter() {
        MockHttpServletRequest pkce = tokenRequest("authorization_code");
        pkce.setParameter("client_id", "spa");
        pkce.setParameter("code", "c-1");
        pkce.setParameter("code_verifier", "v-1");

        OAuth2ClientAuthenticationToken token = (OAuth2ClientAuthenticationToken) this.converter.convert(pkce);

        assertThat(token.getPrincipal()).isEqualTo("spa");
        assertThat(token.getClientAuthenticationMethod()).isEqualTo(ClientAuthenticationMethod.NONE);
        assertThat(token.getAdditionalParameters()).containsEntry("code", "c-1").containsEntry("code_verifier", "v-1");
        assertThat(this.converter.convert(tokenRequest("client_credentials"))).isNull();
    }

    @Test
    @DisplayName("自省端点：带上刷新请求的样子或 PKCE 参数都不产生公开客户端的认证请求，留给机密客户端的转换器")
    void introspectionNeverBecomesPublicClientAuthentication() {
        assertThat(this.converter.convert(introspection("client_id", "spa", "token", "a-1")))
            .as("只带 client_id").isNull();
        assertThat(this.converter.convert(introspection("client_id", "spa", "token", "a-1",
            "grant_type", "refresh_token"))).as("伪装成刷新请求").isNull();
        assertThat(this.converter.convert(introspection("client_id", "spa", "token", "a-1",
            "grant_type", "authorization_code", "code", "c-1", "code_verifier", "v-1")))
            .as("带上 PKCE 证明").isNull();
        // 同一组参数放到令牌端点上就是有效的 PKCE 认证请求：区别只在端点
        MockHttpServletRequest tokenEndpoint = tokenRequest("authorization_code");
        tokenEndpoint.setParameter("client_id", "spa");
        tokenEndpoint.setParameter("code", "c-1");
        tokenEndpoint.setParameter("code_verifier", "v-1");
        assertThat(this.converter.convert(tokenEndpoint)).isNotNull();
    }

    @Test
    @DisplayName("刷新请求缺 client_id 或重复出现：invalid_request")
    void missingOrDuplicatedClientIdIsInvalidRequest() {
        assertThatThrownBy(() -> this.converter.convert(tokenRequest("refresh_token")))
                .isInstanceOfSatisfying(OAuth2AuthenticationException.class,
                        thrown -> assertThat(thrown.getError().getErrorCode()).isEqualTo(OAuth2ErrorCodes.INVALID_REQUEST));

        MockHttpServletRequest duplicated = tokenRequest("refresh_token");
        duplicated.setParameter("client_id", "spa", "other");
        assertThatThrownBy(() -> this.converter.convert(duplicated))
                .isInstanceOfSatisfying(OAuth2AuthenticationException.class,
                        thrown -> assertThat(thrown.getError().getErrorCode()).isEqualTo(OAuth2ErrorCodes.INVALID_REQUEST));
    }

    private static MockHttpServletRequest tokenRequest(String grantType) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/oauth2/acme/token");
        if (grantType != null) {
            request.setParameter("grant_type", grantType);
        }
        return request;
    }

    private static MockHttpServletRequest introspection(String... parameters) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/oauth2/acme/introspect");
        for (int index = 0; index < parameters.length; index += 2) {
            request.setParameter(parameters[index], parameters[index + 1]);
        }
        return request;
    }
}
