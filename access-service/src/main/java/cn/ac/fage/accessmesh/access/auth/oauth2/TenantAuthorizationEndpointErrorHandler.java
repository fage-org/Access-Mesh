package cn.ac.fage.accessmesh.access.auth.oauth2;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.core.http.converter.OAuth2ErrorHttpMessageConverter;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationException;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationToken;
import org.springframework.security.web.RedirectStrategy;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.security.web.DefaultRedirectStrategy;
import org.springframework.util.StringUtils;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.util.UriUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 授权端点的错误响应（T-ACCESS-183）：回调地址已校验通过时按 RFC 6749 §4.1.2.1 重定向回客户端并带上
 * {@code error} 等参数；回调地址缺失或不合法（不能重定向）时直接应答 HTTP 400 + 协议错误 JSON。
 * <p>
 * 框架对后一种情形走容器的 {@code sendError}，经 Spring Boot 的错误页处理后响应体变成
 * {@code {"timestamp","status","error","path"}}，协议错误码与描述丢失，标准客户端解析不出原因。
 * </p>
 */
final class TenantAuthorizationEndpointErrorHandler implements AuthenticationFailureHandler {

    private static final HttpMessageConverter<OAuth2Error> ERROR_CONVERTER = new OAuth2ErrorHttpMessageConverter();

    private final RedirectStrategy redirectStrategy = new DefaultRedirectStrategy();

    @Override
    public void onAuthenticationFailure(HttpServletRequest request, HttpServletResponse response,
                                        AuthenticationException exception) throws IOException {
        if (!(exception instanceof OAuth2AuthorizationCodeRequestAuthenticationException failed)) {
            // 协议异常之外的处理失败：不披露细节，按服务器错误应答
            response.sendError(HttpStatus.INTERNAL_SERVER_ERROR.value());
            return;
        }
        OAuth2AuthorizationCodeRequestAuthenticationToken authorizationRequest =
                failed.getAuthorizationCodeRequestAuthentication();
        String redirectUri = authorizationRequest == null ? null : authorizationRequest.getRedirectUri();
        if (!StringUtils.hasText(redirectUri)) {
            ServletServerHttpResponse httpResponse = new ServletServerHttpResponse(response);
            httpResponse.setStatusCode(HttpStatus.BAD_REQUEST);
            ERROR_CONVERTER.write(failed.getError(), null, httpResponse);
            return;
        }
        OAuth2Error error = failed.getError();
        UriComponentsBuilder uriBuilder = UriComponentsBuilder.fromUriString(redirectUri)
                .queryParam(OAuth2ParameterNames.ERROR, error.getErrorCode());
        if (StringUtils.hasText(error.getDescription())) {
            uriBuilder.queryParam(OAuth2ParameterNames.ERROR_DESCRIPTION,
                    UriUtils.encode(error.getDescription(), StandardCharsets.UTF_8));
        }
        if (StringUtils.hasText(error.getUri())) {
            uriBuilder.queryParam(OAuth2ParameterNames.ERROR_URI,
                    UriUtils.encode(error.getUri(), StandardCharsets.UTF_8));
        }
        if (StringUtils.hasText(authorizationRequest.getState())) {
            uriBuilder.queryParam(OAuth2ParameterNames.STATE,
                    UriUtils.encode(authorizationRequest.getState(), StandardCharsets.UTF_8));
        }
        // build(true)：各参数已显式编码，不再整体编码
        this.redirectStrategy.sendRedirect(request, response, uriBuilder.build(true).toUriString());
    }
}
