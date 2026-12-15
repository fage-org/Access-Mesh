package cn.ac.fage.accessmesh.access.auth.oauth2;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.server.authorization.web.authentication.OAuth2ErrorAuthenticationFailureHandler;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 令牌、自省与撤销端点的错误响应（T-ACCESS-183）：{@code temporarily_unavailable} 应答 503，其余协议错误沿用框架的应答。
 */
class TenantProtocolErrorHandlerTest {

    private static final String UNAVAILABLE_BODY = "{\"error\":\"temporarily_unavailable\",\"error_description\":"
            + "\"The authorization server is currently unable to handle the request.\"}";

    private final TenantProtocolErrorHandler handler =
            new TenantProtocolErrorHandler(new OAuth2ErrorAuthenticationFailureHandler());

    @Test
    @DisplayName("状态无法判定：503 + temporarily_unavailable 的协议错误 JSON，禁止缓存，不带其它描述")
    void temporarilyUnavailableIsServiceUnavailable() throws Exception {
        MockHttpServletResponse response = failure(OAuth2ErrorCodes.TEMPORARILY_UNAVAILABLE);

        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(response.getContentAsString(StandardCharsets.UTF_8)).isEqualTo(UNAVAILABLE_BODY);
    }

    @Test
    @DisplayName("其它协议错误沿用框架端点过滤器的应答：400 + 原样的错误码")
    void otherErrorsKeepTheFrameworkResponse() throws Exception {
        assertThat(failure(OAuth2ErrorCodes.INVALID_CLIENT).getStatus()).isEqualTo(400);
        assertThat(failure(OAuth2ErrorCodes.INVALID_GRANT).getStatus()).isEqualTo(400);
        assertThat(failure(OAuth2ErrorCodes.UNSUPPORTED_GRANT_TYPE).getContentAsString(StandardCharsets.UTF_8))
                .contains("\"error\":\"unsupported_grant_type\"");
    }

    private MockHttpServletResponse failure(String code) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        this.handler.onAuthenticationFailure(new MockHttpServletRequest(), response,
                new OAuth2AuthenticationException(new OAuth2Error(code)));
        return response;
    }
}
