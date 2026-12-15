package cn.ac.fage.accessmesh.access.auth.oauth2;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;

import java.io.IOException;

/**
 * 协议端点的错误响应（T-ACCESS-183）：{@code temporarily_unavailable}（状态无法判定、等锁超时）一律应答 HTTP 503。
 * <p>
 * 框架的端点过滤器对协议错误固定回 HTTP 400，客户端会把 400 当成不可重试的请求错误；服务暂时不可用按 RFC 6749
 * 的意图是 503。协议入口与 userinfo 之外的端点（令牌、自省、撤销）都套上这一层，同一类故障在全协议面上应答一致。
 * 其余协议错误原样交给各端点自己的处理器。
 * </p>
 */
final class TenantProtocolErrorHandler implements AuthenticationFailureHandler {

    private final AuthenticationFailureHandler otherwise;

    TenantProtocolErrorHandler(AuthenticationFailureHandler otherwise) {
        this.otherwise = otherwise;
    }

    @Override
    public void onAuthenticationFailure(HttpServletRequest request, HttpServletResponse response,
                                        AuthenticationException exception) throws IOException, ServletException {
        if (exception instanceof OAuth2AuthenticationException failed
                && OAuth2ErrorCodes.TEMPORARILY_UNAVAILABLE.equals(failed.getError().getErrorCode())) {
            OAuth2ProtocolResponses.unavailable(response);
            return;
        }
        this.otherwise.onAuthenticationFailure(request, response, exception);
    }
}
