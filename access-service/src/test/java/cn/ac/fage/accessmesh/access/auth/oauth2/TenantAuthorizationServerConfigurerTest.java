package cn.ac.fage.accessmesh.access.auth.oauth2;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContext;
import org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContextHolder;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.web.OAuth2AuthorizationEndpointFilter;
import org.springframework.security.web.DefaultSecurityFilterChain;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.util.matcher.AnyRequestMatcher;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

/**
 * 协议面关闭 OIDC 会话跟踪（T-ACCESS-183）：框架给授权端点装上的会话策略会被换掉；找不到授权端点过滤器时启动失败。
 */
class TenantAuthorizationServerConfigurerTest {

    @Test
    @DisplayName("带 openid 的授权请求成功后，框架的会话登记策略被换成空实现：不创建 Servlet 会话")
    void sessionTrackingIsNeutralizedAfterTheChainIsBuilt() throws Exception {
        // 链里 AuthorizationServerContextFilter 先把服务上下文绑到线程，授权请求转换器靠它区分 PAR 请求
        AuthorizationServerContextHolder.setContext(new AuthorizationServerContext() {
            @Override
            public String getIssuer() {
                return "https://access.example/oauth2/acme";
            }

            @Override
            public AuthorizationServerSettings getAuthorizationServerSettings() {
                return AuthorizationServerSettings.builder().build();
            }
        });
        try {
            OAuth2AuthorizationEndpointFilter filter = authorizationEndpoint();
            // 框架在启用 OIDC 时的做法：授权成功时登记会话（这里用「创建会话」复刻它的副作用）
            filter.setSessionAuthenticationStrategy(
                    (authentication, request, response) -> request.getSession().getId());
            SecurityFilterChain chain = new DefaultSecurityFilterChain(AnyRequestMatcher.INSTANCE, List.of(filter));

            // 阳性对照：不处置时授权请求会留下会话
            MockHttpServletRequest before = authorizationRequest();
            filter.doFilter(before, new MockHttpServletResponse(), new MockFilterChain());
            assertThat(before.getSession(false)).as("处置前").isNotNull();

            TenantAuthorizationServerConfigurer.withoutServletSession(chain);

            MockHttpServletRequest after = authorizationRequest();
            filter.doFilter(after, new MockHttpServletResponse(), new MockFilterChain());
            assertThat(after.getSession(false)).as("处置后：授权成功不再创建会话").isNull();
        }
        finally {
            AuthorizationServerContextHolder.resetContext();
        }
    }

    @Test
    @DisplayName("过滤器链里找不到授权端点过滤器：启动失败，不让会话策略悄悄生效")
    void missingAuthorizationEndpointFilterFailsFast() {
        SecurityFilterChain chain = new DefaultSecurityFilterChain(AnyRequestMatcher.INSTANCE, List.of());

        assertThatIllegalStateException()
                .isThrownBy(() -> TenantAuthorizationServerConfigurer.withoutServletSession(chain))
                .withMessageContaining("没有授权端点过滤器");
    }

    /** 只把授权请求标记为已认证（框架的认证提供器做的事），授权成功后的应答这里不关心。 */
    private static OAuth2AuthorizationEndpointFilter authorizationEndpoint() {
        OAuth2AuthorizationEndpointFilter filter = new OAuth2AuthorizationEndpointFilter(authentication -> {
            OAuth2AuthorizationCodeRequestAuthenticationToken request =
                    (OAuth2AuthorizationCodeRequestAuthenticationToken) authentication;
            return new OAuth2AuthorizationCodeRequestAuthenticationToken(request.getAuthorizationUri(),
                    request.getClientId(), (Authentication) request.getPrincipal(),
                    request.getRedirectUri(), request.getState(),
                    request.getScopes(), request.getAdditionalParameters());
        }, "/oauth2/*/authorize");
        filter.setAuthenticationSuccessHandler((request, response, authentication) -> {
        });
        return filter;
    }

    private static MockHttpServletRequest authorizationRequest() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/oauth2/acme/authorize");
        request.setServletPath("/oauth2/acme/authorize");
        String query = "response_type=code&client_id=app&redirect_uri=https://app.example/cb&scope=openid"
                + "&state=s&code_challenge=zaLe6pYCOjfW9UFKr5I74RygVpXiOxwLcjOJ6dZAf9o&code_challenge_method=S256";
        // 框架只认出现在查询串里的授权参数：MockHttpServletRequest 不会从查询串解析出参数，两处都要给
        request.setQueryString(query);
        for (String pair : query.split("&")) {
            int split = pair.indexOf('=');
            request.addParameter(pair.substring(0, split), pair.substring(split + 1));
        }
        return request;
    }
}
