package cn.ac.fage.accessmesh.access.auth.oauth2;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.server.authorization.oidc.web.OidcUserInfoEndpointFilter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * userinfo 端点的失败应答（T-ACCESS-183）：框架的端点过滤器把提供器抛出的存储异常包成带异常消息的
 * {@code invalid_request}；包装提供器把它翻成 {@code temporarily_unavailable}，错误处理器再按 503 应答。
 */
class TenantUserInfoEndpointFailureTest {

    private static final ObjectMapper JSON = JsonMapper.builder().build();

    private static final String INTERNAL = "SELECT password FROM sys_user WHERE id = 42";

    private static final String UNAVAILABLE_BODY = "{\"error\":\"temporarily_unavailable\",\"error_description\":"
            + "\"The authorization server is currently unable to handle the request.\"}";

    private final TenantUserInfoErrorHandler handler = new TenantUserInfoErrorHandler();

    @Test
    @DisplayName("用例前提：不包装的话，框架的端点过滤器把存储异常应答成 400 invalid_request 并带出异常消息")
    void frameworkFilterWouldExposeTheFailureWithoutWrapping() throws Exception {
        MockHttpServletResponse response = perform(mockMvc(false, false));

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getContentAsString(StandardCharsets.UTF_8))
            .contains("\"error\":\"invalid_request\"").contains(INTERNAL);
    }

    @Test
    @DisplayName("包装之后：存储异常翻成 temporarily_unavailable，响应里不再有异常消息")
    void wrappingRemovesTheInternalMessage() throws Exception {
        MockHttpServletResponse response = perform(mockMvc(true, false));

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getContentAsString(StandardCharsets.UTF_8))
            .contains("\"error\":\"temporarily_unavailable\"").doesNotContain(INTERNAL);
    }

    @Test
    @DisplayName("装配形态（包装 + 错误处理器）：存储异常应答 503 + temporarily_unavailable，禁止缓存，不带异常消息")
    void storageFailureIsAnsweredAsUnavailable() throws Exception {
        MockHttpServletResponse response = perform(mockMvc(true, true));

        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        assertThat(response.getContentAsString(StandardCharsets.UTF_8)).isEqualTo(UNAVAILABLE_BODY);
    }

    @Test
    @DisplayName("其它协议错误沿用框架的状态码：invalid_token 401、insufficient_scope 403；invalid_request 不带描述")
    void otherProtocolErrorsKeepTheFrameworkStatusCodes() throws Exception {
        assertFailure(OAuth2ErrorCodes.INVALID_TOKEN, "Access Token is invalid", 401,
                "{\"error\":\"invalid_token\",\"error_description\":\"Access Token is invalid\"}");
        assertFailure(OAuth2ErrorCodes.INSUFFICIENT_SCOPE, null, 403, "{\"error\":\"insufficient_scope\"}");
        assertFailure(OAuth2ErrorCodes.INVALID_REQUEST, INTERNAL, 400, "{\"error\":\"invalid_request\"}");
    }

    private void assertFailure(String code, String description, int status, String body) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        this.handler.onAuthenticationFailure(new MockHttpServletRequest(), response,
                new OAuth2AuthenticationException(new OAuth2Error(code, description, null)));

        assertThat(response.getStatus()).as(code).isEqualTo(status);
        assertThat(JSON.readTree(response.getContentAsString(StandardCharsets.UTF_8))).as(code)
                .isEqualTo(JSON.readTree(body));
    }

    private static MockHttpServletResponse perform(MockMvc mvc) throws Exception {
        return mvc.perform(get("/userinfo")).andReturn().getResponse();
    }

    /** 真实的框架端点过滤器，提供器读存储即失败；按参数决定是否包一层、是否换错误处理器。 */
    private static MockMvc mockMvc(boolean wrapped, boolean customHandler) {
        AuthenticationProvider failing = new AuthenticationProvider() {
            @Override
            public Authentication authenticate(Authentication authentication) {
                throw new DataAccessResourceFailureException(INTERNAL);
            }

            @Override
            public boolean supports(Class<?> authentication) {
                return true;
            }
        };
        OidcUserInfoEndpointFilter filter = new OidcUserInfoEndpointFilter(
                new ProviderManager(wrapped ? new TenantUserInfoAuthenticationProvider(failing) : failing));
        if (customHandler) {
            filter.setAuthenticationFailureHandler(new TenantProtocolErrorHandler(new TenantUserInfoErrorHandler()));
        }
        // 端点过滤器从安全上下文取已认证的访问令牌：这里给一个已认证的主体
        OncePerRequestFilter authenticated = new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                            FilterChain chain) throws ServletException, IOException {
                SecurityContextHolder.getContext()
                        .setAuthentication(new TestingAuthenticationToken("42", "n/a", "ROLE_USER"));
                chain.doFilter(request, response);
            }
        };
        return MockMvcBuilders.standaloneSetup(new Object()).addFilters(authenticated, filter).build();
    }
}
