package cn.ac.fage.accessmesh.access.auth.oauth2;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.web.authentication.AuthenticationConverter;
import org.springframework.util.StringUtils;

import java.util.HashMap;
import java.util.Map;

/**
 * 公开客户端的客户端认证转换（T-ACCESS-183），决定公开客户端（认证方式 {@code NONE}）能在哪些端点上证明身份。
 * <p>
 * 框架只认带 {@code code_verifier} 的公开客户端请求；刷新请求没有这个参数，公开客户端因此刷不了令牌，
 * 撤销端点更是完全不认公开客户端。本产品的公开客户端凭刷新令牌轮换、也能撤销自己的令牌：
 * 刷新（{@code grant_type=refresh_token}）与撤销（撤销端点上不带 {@code grant_type} 的请求）在请求上没有任何
 * 客户端凭据时（没有 Basic 认证头、没有 {@code client_secret}——带了的请求已被排在前面的机密客户端转换器认领），
 * 以表单里的 {@code client_id} 表明身份。{@code client_id} 是公开信息，不构成证明；约束在认证提供器
 * （客户端须登记为公开客户端）与后续提供器（刷新令牌须属于这个客户端、只能撤销自己的令牌）。
 * </p>
 * <p>
 * 认证方式 {@code NONE} 只在令牌端点与撤销端点上成立。自省只对机密客户端开放：公开客户端即使在自省请求上
 * 带出刷新请求的样子（{@code grant_type=refresh_token}），或带上自己的 PKCE 证明，也完成不了客户端认证。
 * 框架的 PKCE 转换同样不区分端点，所以它不直接挂在认证链上，只在令牌端点上由本转换器转交。
 * </p>
 */
final class TenantPublicClientAuthenticationConverter implements AuthenticationConverter {

    /** 令牌端点的末段（如 {@code /token}）：端点设置带 {@code /oauth2} 前缀，而请求路径是 {@code /oauth2/{tenantCode}/token}。 */
    private final String tokenSuffix;

    private final String revocationSuffix;

    /** 框架的 PKCE 转换：授权码兑换的公开客户端请求，核验在认证提供器里。 */
    private final AuthenticationConverter codeExchange;

    TenantPublicClientAuthenticationConverter(AuthorizationServerSettings settings,
            AuthenticationConverter codeExchange) {
        this.tokenSuffix = lastSegment(settings.getTokenEndpoint());
        this.revocationSuffix = lastSegment(settings.getTokenRevocationEndpoint());
        this.codeExchange = codeExchange;
    }

    @Override
    public Authentication convert(HttpServletRequest request) {
        // 客户端认证过滤器只挂在授权服务器的端点上：路径以令牌端点或撤销端点结尾的请求就是这两种请求
        String requestUri = request.getRequestURI();
        if (requestUri.endsWith(this.tokenSuffix)) {
            return AuthorizationGrantType.REFRESH_TOKEN.getValue()
                    .equals(request.getParameter(OAuth2ParameterNames.GRANT_TYPE))
                    ? clientIdentifierOnly(request) : this.codeExchange.convert(request);
        }
        if (requestUri.endsWith(this.revocationSuffix)) {
            return clientIdentifierOnly(request);
        }
        return null;
    }

    /** 只带 {@code client_id}、没有任何凭据的公开客户端认证请求。 */
    private static OAuth2ClientAuthenticationToken clientIdentifierOnly(HttpServletRequest request) {
        String[] clientIds = request.getParameterValues(OAuth2ParameterNames.CLIENT_ID);
        if (clientIds == null || clientIds.length != 1 || !StringUtils.hasText(clientIds[0])) {
            throw new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_REQUEST));
        }
        Map<String, Object> additionalParameters = new HashMap<>();
        for (Map.Entry<String, String[]> parameter : request.getParameterMap().entrySet()) {
            if (!OAuth2ParameterNames.CLIENT_ID.equals(parameter.getKey())) {
                additionalParameters.put(parameter.getKey(),
                        parameter.getValue().length == 1 ? parameter.getValue()[0] : parameter.getValue());
            }
        }
        return new OAuth2ClientAuthenticationToken(clientIds[0], ClientAuthenticationMethod.NONE, null,
                additionalParameters);
    }

    private static String lastSegment(String endpoint) {
        return endpoint.substring(endpoint.lastIndexOf('/'));
    }
}
