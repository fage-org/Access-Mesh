package cn.ac.fage.accessmesh.access.auth.oauth2;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 授权端点的用户认证桥接（T-ACCESS-183）：桥接出的用户进入安全上下文，会话绑定的代次登记到本次请求，供授权码盖章。
 */
class TenantAuthorizationEndpointAuthenticationFilterTest {

    private static final TenantAuthenticationBridge.TenantSession SESSION =
            new TenantAuthenticationBridge.TenantSession(
                    UsernamePasswordAuthenticationToken.authenticated("42", "n/a",
                            List.of(new SimpleGrantedAuthority("ROLE_USER"))), 7L, 9L);

    @BeforeEach
    void bindTenant() {
        SecurityContextHolder.clearContext();
        TenantRequestContext.bind(new TenantRequestContext(1L, "acme", "https://access.example/oauth2/acme", 7L));
    }

    @AfterEach
    void unbindTenant() {
        SecurityContextHolder.clearContext();
        TenantRequestContext.clear();
    }

    @Test
    @DisplayName("桥接出的用户进入安全上下文，会话连同登录时绑定的代次登记到本次请求")
    void bridgedSessionIsBoundToTheRequest() throws Exception {
        AtomicReference<Authentication> authentication = new AtomicReference<>();
        TenantAuthorizationEndpointAuthenticationFilter filter =
                new TenantAuthorizationEndpointAuthenticationFilter((request, tenant) -> SESSION);

        filter.doFilter(new MockHttpServletRequest("GET", "/oauth2/acme/authorize"), new MockHttpServletResponse(),
                (request, response) -> {
                    authentication.set(SecurityContextHolder.getContext().getAuthentication());
                    assertThat(TenantRequestContext.current().session()).isSameAs(SESSION);
                });

        assertThat(authentication.get()).isNotNull();
        // 认证结果换成能随授权记录落库的形态
        assertThat(authentication.get().getClass()).isEqualTo(UsernamePasswordAuthenticationToken.class);
        assertThat(authentication.get().getName()).isEqualTo("42");
        assertThat(authentication.get().getAuthorities()).extracting("authority").containsExactly("ROLE_USER");
    }

    @Test
    @DisplayName("未登录：不登记会话，请求保持未认证")
    void unauthenticatedRequestKeepsNoSession() throws Exception {
        AtomicReference<Authentication> authentication = new AtomicReference<>();
        TenantAuthorizationEndpointAuthenticationFilter filter =
                new TenantAuthorizationEndpointAuthenticationFilter((request, tenant) -> null);

        filter.doFilter(new MockHttpServletRequest("POST", "/oauth2/acme/authorize"), new MockHttpServletResponse(),
                (request, response) -> {
                    authentication.set(SecurityContextHolder.getContext().getAuthentication());
                    assertThat(TenantRequestContext.current().session()).isNull();
                });

        assertThat(authentication.get()).isNull();
    }

    @Test
    @DisplayName("桥接接口只对有效会话返回结果：返回未认证或匿名结果时不登记会话")
    void unauthenticatedBridgeResultIsIgnored() throws Exception {
        TenantAuthenticationBridge.TenantSession unauthenticated = new TenantAuthenticationBridge.TenantSession(
                UsernamePasswordAuthenticationToken.unauthenticated("42", "n/a"), 7L, 9L);
        TenantAuthorizationEndpointAuthenticationFilter filter =
                new TenantAuthorizationEndpointAuthenticationFilter((request, tenant) -> unauthenticated);

        FilterChain chain = (request, response) -> {
            assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
            assertThat(TenantRequestContext.current().session()).isNull();
        };
        filter.doFilter(new MockHttpServletRequest("GET", "/oauth2/acme/authorize"), new MockHttpServletResponse(), chain);
    }
}
