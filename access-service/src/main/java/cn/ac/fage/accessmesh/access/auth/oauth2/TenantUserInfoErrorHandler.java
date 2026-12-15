package cn.ac.fage.accessmesh.access.auth.oauth2;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.http.converter.OAuth2ErrorHttpMessageConverter;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;

import java.io.IOException;

/**
 * userinfo 端点的错误响应（T-ACCESS-183）：沿用框架对该端点的状态码约定——{@code invalid_token} 401、
 * {@code insufficient_scope} 403、其它 400。{@code invalid_request} 不带描述：它只会来自框架对意外异常的包装，
 * 描述里是内部异常消息。{@code temporarily_unavailable} 的 503 应答由外层的 {@link TenantProtocolErrorHandler} 负责。
 */
final class TenantUserInfoErrorHandler implements AuthenticationFailureHandler {

    private static final HttpMessageConverter<OAuth2Error> ERROR_CONVERTER = new OAuth2ErrorHttpMessageConverter();

    @Override
    public void onAuthenticationFailure(HttpServletRequest request, HttpServletResponse response,
                                        AuthenticationException exception) throws IOException {
        OAuth2Error error = ((OAuth2AuthenticationException) exception).getError();
        String code = error.getErrorCode();
        if (OAuth2ErrorCodes.INVALID_REQUEST.equals(code)) {
            error = new OAuth2Error(code);
        }
        HttpStatus status = OAuth2ErrorCodes.INVALID_TOKEN.equals(code) ? HttpStatus.UNAUTHORIZED
                : OAuth2ErrorCodes.INSUFFICIENT_SCOPE.equals(code) ? HttpStatus.FORBIDDEN : HttpStatus.BAD_REQUEST;
        ServletServerHttpResponse httpResponse = new ServletServerHttpResponse(response);
        httpResponse.setStatusCode(status);
        ERROR_CONVERTER.write(error, null, httpResponse);
    }
}
