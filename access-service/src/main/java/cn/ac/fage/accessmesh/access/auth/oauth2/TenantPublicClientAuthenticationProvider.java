package cn.ac.fage.accessmesh.access.auth.oauth2;

import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;

/**
 * 公开客户端的客户端认证（T-ACCESS-183），替换框架的公开客户端认证提供器。
 * <p>
 * 授权码兑换仍由框架的提供器核验 PKCE 证明。刷新与撤销没有 {@code code_verifier} 可核验，改为登记校验：
 * 客户端须存在且登记为公开客户端（认证方式为 {@code NONE}），刷新另要求登记了 {@code refresh_token} 授权。
 * 凭据归属由后续提供器核对：刷新令牌须属于这个客户端，只能撤销这个客户端自己的令牌。
 * </p>
 * <p>
 * 机密客户端不带密钥刷新走不到「通过」：它的认证方式里没有 {@code NONE}，按 {@code invalid_client} 拒绝。
 * </p>
 */
final class TenantPublicClientAuthenticationProvider implements AuthenticationProvider {

    private static final String ERROR_URI = "https://datatracker.ietf.org/doc/html/rfc6749#section-3.2.1";

    /** 框架的公开客户端认证提供器：授权码兑换的 PKCE 证明由它核验。 */
    private final AuthenticationProvider codeExchange;

    private final RegisteredClientRepository registeredClients;

    TenantPublicClientAuthenticationProvider(AuthenticationProvider codeExchange,
            RegisteredClientRepository registeredClients) {
        this.codeExchange = codeExchange;
        this.registeredClients = registeredClients;
    }

    @Override
    public Authentication authenticate(Authentication authentication) throws AuthenticationException {
        OAuth2ClientAuthenticationToken clientAuthentication = (OAuth2ClientAuthenticationToken) authentication;
        if (!ClientAuthenticationMethod.NONE.equals(clientAuthentication.getClientAuthenticationMethod())) {
            return null;
        }
        String grantType = (String) clientAuthentication.getAdditionalParameters().get(OAuth2ParameterNames.GRANT_TYPE);
        boolean refresh = AuthorizationGrantType.REFRESH_TOKEN.getValue().equals(grantType);
        // 撤销请求不带 grant_type：不带 grant_type 的 NONE 请求只可能来自撤销端点
        boolean revocation = grantType == null;
        if (!refresh && !revocation) {
            return this.codeExchange.authenticate(authentication);
        }
        RegisteredClient registeredClient = this.registeredClients
            .findByClientId(clientAuthentication.getPrincipal().toString());
        if (registeredClient == null
                || !registeredClient.getClientAuthenticationMethods().contains(ClientAuthenticationMethod.NONE)) {
            throw new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_CLIENT,
                    "Client authentication failed: " + OAuth2ParameterNames.CLIENT_ID, ERROR_URI));
        }
        if (refresh && !registeredClient.getAuthorizationGrantTypes().contains(AuthorizationGrantType.REFRESH_TOKEN)) {
            throw new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.UNAUTHORIZED_CLIENT,
                    "Client is not authorized to use the refresh_token grant", ERROR_URI));
        }
        return new OAuth2ClientAuthenticationToken(registeredClient, ClientAuthenticationMethod.NONE, null);
    }

    @Override
    public boolean supports(Class<?> authentication) {
        return OAuth2ClientAuthenticationToken.class.isAssignableFrom(authentication);
    }
}
