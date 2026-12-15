package cn.ac.fage.accessmesh.access.auth.oauth2;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.oidc.OidcProviderMetadataClaimNames;
import org.springframework.security.oauth2.core.oidc.OidcScopes;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationResponseType;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationServerMetadataClaimNames;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 租户级 OIDC 发现文档（{@code GET /oauth2/{tenantCode}/.well-known/openid-configuration}，T-ACCESS-183）。
 * <p>
 * 本服务只有这一份发现文档：RFC 8414 的 {@code /.well-known/oauth-authorization-server} 路径在租户路径之外，
 * 不由协议面提供；OIDC 发现文档同时带 OAuth2 元数据，通用 OAuth2 客户端也用它。
 * </p>
 * <p>
 * 框架自带的发现文档会把端点能力写满：令牌交换授权、注销端点、mTLS 与 DPoP 绑定、六种客户端认证方式。
 * 这些在本服务大多没有启用，而框架的文档构造器删不掉已写入的声明。所以这里在框架的端点过滤器之前直接
 * 写出实际提供的清单——文档里出现的端点与能力都真实可用。
 * </p>
 */
final class TenantDiscoveryFilter extends OncePerRequestFilter {

    private static final RequestMatcher DISCOVERY = PathPatternRequestMatcher.withDefaults()
            .matcher(HttpMethod.GET, "/oauth2/*/.well-known/openid-configuration");

    /** 机密客户端在令牌与自省端点上的认证方式；公开客户端以 {@code none}（不带密钥）出现在令牌与撤销端点。 */
    private static final List<String> CONFIDENTIAL_METHODS = List.of(
            ClientAuthenticationMethod.CLIENT_SECRET_BASIC.getValue(),
            ClientAuthenticationMethod.CLIENT_SECRET_POST.getValue());

    private static final List<String> REVOCATION_METHODS = List.of(
            ClientAuthenticationMethod.CLIENT_SECRET_BASIC.getValue(),
            ClientAuthenticationMethod.CLIENT_SECRET_POST.getValue(),
            ClientAuthenticationMethod.NONE.getValue());

    /** 协议层支持的标准 OIDC 范围（userinfo 据它们返回声明）；客户端能申请的范围仍以各自登记的为准。 */
    private static final List<String> SUPPORTED_SCOPES = List.of(
            OidcScopes.OPENID, OidcScopes.PROFILE, OidcScopes.EMAIL, OidcScopes.PHONE);

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final AuthorizationServerSettings settings;

    TenantDiscoveryFilter(AuthorizationServerSettings settings) {
        this.settings = settings;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!DISCOVERY.matches(request)) {
            chain.doFilter(request, response);
            return;
        }
        write(response, document(TenantRequestContext.require().issuer()));
    }

    /** 指定租户 Issuer 下的发现文档；端点地址由 Issuer 与端点路径拼出，与框架自己的拼法一致。 */
    private Map<String, Object> document(String issuer) {
        Map<String, Object> document = new LinkedHashMap<>();
        document.put(OAuth2AuthorizationServerMetadataClaimNames.ISSUER, issuer);
        document.put(OAuth2AuthorizationServerMetadataClaimNames.AUTHORIZATION_ENDPOINT,
                endpoint(issuer, settings.getAuthorizationEndpoint()));
        document.put(OAuth2AuthorizationServerMetadataClaimNames.TOKEN_ENDPOINT,
                endpoint(issuer, settings.getTokenEndpoint()));
        document.put(OidcProviderMetadataClaimNames.USER_INFO_ENDPOINT,
                endpoint(issuer, settings.getOidcUserInfoEndpoint()));
        document.put(OAuth2AuthorizationServerMetadataClaimNames.JWKS_URI,
                endpoint(issuer, settings.getJwkSetEndpoint()));
        document.put(OAuth2AuthorizationServerMetadataClaimNames.INTROSPECTION_ENDPOINT,
                endpoint(issuer, settings.getTokenIntrospectionEndpoint()));
        document.put(OAuth2AuthorizationServerMetadataClaimNames.INTROSPECTION_ENDPOINT_AUTH_METHODS_SUPPORTED,
                CONFIDENTIAL_METHODS);
        document.put(OAuth2AuthorizationServerMetadataClaimNames.REVOCATION_ENDPOINT,
                endpoint(issuer, settings.getTokenRevocationEndpoint()));
        document.put(OAuth2AuthorizationServerMetadataClaimNames.REVOCATION_ENDPOINT_AUTH_METHODS_SUPPORTED,
                REVOCATION_METHODS);
        document.put(OAuth2AuthorizationServerMetadataClaimNames.TOKEN_ENDPOINT_AUTH_METHODS_SUPPORTED,
                List.of(ClientAuthenticationMethod.CLIENT_SECRET_BASIC.getValue(),
                        ClientAuthenticationMethod.CLIENT_SECRET_POST.getValue(),
                        ClientAuthenticationMethod.NONE.getValue()));
        document.put(OAuth2AuthorizationServerMetadataClaimNames.RESPONSE_TYPES_SUPPORTED,
                List.of(OAuth2AuthorizationResponseType.CODE.getValue()));
        document.put(OAuth2AuthorizationServerMetadataClaimNames.GRANT_TYPES_SUPPORTED,
                List.of(AuthorizationGrantType.AUTHORIZATION_CODE.getValue(),
                        AuthorizationGrantType.REFRESH_TOKEN.getValue(),
                        AuthorizationGrantType.CLIENT_CREDENTIALS.getValue()));
        document.put(OAuth2AuthorizationServerMetadataClaimNames.CODE_CHALLENGE_METHODS_SUPPORTED,
                List.of(TenantAuthorizationServerConfiguration.PKCE_CHALLENGE_METHOD));
        document.put(OidcProviderMetadataClaimNames.SUBJECT_TYPES_SUPPORTED, List.of("public"));
        document.put(OidcProviderMetadataClaimNames.ID_TOKEN_SIGNING_ALG_VALUES_SUPPORTED,
                List.of(TenantAuthorizationServerConfiguration.ID_TOKEN_SIGNING_ALGORITHM));
        document.put(OAuth2AuthorizationServerMetadataClaimNames.SCOPES_SUPPORTED, SUPPORTED_SCOPES);
        return document;
    }

    private static String endpoint(String issuer, String endpointPath) {
        return UriComponentsBuilder.fromUriString(issuer).path(endpointPath).build().toUriString();
    }

    /**
     * 直接写出响应。本过滤器排在框架的响应头过滤器之前，响应不会经过它，禁止缓存的响应头要在这里自己写
     * （RFC 6749 §5.1；发现文档与 JWKS 都不带密钥材料本身，这里按全部协议响应同一口径保守处理）。
     */
    private static void write(HttpServletResponse response, Map<String, Object> document) throws IOException {
        response.setStatus(HttpStatus.OK.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setHeader(HttpHeaders.PRAGMA, "no-cache");
        response.getWriter().write(JSON.writeValueAsString(document));
        response.getWriter().flush();
    }
}
