package cn.ac.fage.accessmesh.access.auth.oauth2;

import cn.ac.fage.accessmesh.access.tenant.entity.SysTenant;
import cn.ac.fage.accessmesh.access.tenant.service.TenantAccessGuard;
import cn.ac.fage.accessmesh.access.tenant.service.domain.TenantDomainService;
import cn.ac.fage.accessmesh.common.security.TenantGateState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContextHolder;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 协议入口的租户路径解析（T-ACCESS-183）：绑定租户上下文、改写 Issuer；下游核对令牌状态读不到可信结果时按 503 应答。
 */
@ExtendWith(MockitoExtension.class)
class TenantPathContextFilterTest {

    private static final String ISSUER = "https://access.example.com/oauth2/acme";

    @Mock
    private TenantDomainService tenants;

    @Mock
    private TenantAccessGuard accessGuard;

    private TenantPathContextFilter filter;

    @BeforeEach
    void setUp() {
        var issuer = new OAuth2ServerProperties.Issuer("https://access.example.com");
        var signing = new OAuth2ServerProperties.Signing("k", List.of("k=key"));
        this.filter = new TenantPathContextFilter(this.tenants, this.accessGuard,
                new OAuth2ServerProperties(issuer, signing, null), AuthorizationServerSettings.builder().build());
    }

    @Test
    @DisplayName("下游核对令牌状态读不到可信结果（userinfo）：503 + temporarily_unavailable 的协议错误 JSON")
    void stateUnavailableDownstreamIsAnsweredAsUnavailable() throws Exception {
        enableTenant();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/oauth2/acme/userinfo");
        MockHttpServletResponse response = new MockHttpServletResponse();

        this.filter.doFilter(request, response, (servletRequest, servletResponse) -> {
            assertThat(TenantRequestContext.require().issuer()).as("下游看到的是租户 Issuer").isEqualTo(ISSUER);
            throw new OAuth2StateUnavailableException(new IllegalStateException("redis"));
        });

        assertUnavailable(response);
    }

    @Test
    @DisplayName("下游核对状态时读库失败（如 userinfo 查用户）：同样 503，不变成服务器错误")
    void storageFailureDownstreamIsAnsweredAsUnavailable() throws Exception {
        enableTenant();
        MockHttpServletResponse response = new MockHttpServletResponse();

        this.filter.doFilter(new MockHttpServletRequest("GET", "/oauth2/acme/userinfo"), response,
                (servletRequest, servletResponse) -> {
                    throw new DataAccessResourceFailureException("postgres");
                });

        assertUnavailable(response);
    }

    @Test
    @DisplayName("查租户时数据库不可用：同样 503，不放行也不变成服务器错误")
    void tenantLookupFailureIsAnsweredAsUnavailable() throws Exception {
        when(this.tenants.findByCode("acme")).thenThrow(new DataAccessResourceFailureException("postgres"));
        MockHttpServletResponse response = new MockHttpServletResponse();

        this.filter.doFilter(new MockHttpServletRequest("POST", "/oauth2/acme/token"), response,
                (servletRequest, servletResponse) -> fail("租户没查到就进入下游了"));

        assertUnavailable(response);
        verifyNoInteractions(this.accessGuard);
    }

    private static void assertUnavailable(MockHttpServletResponse response) throws Exception {
        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(response.getContentAsString(StandardCharsets.UTF_8))
                .contains("\"error\":\"temporarily_unavailable\"");
        assertThat(TenantRequestContext.current()).as("请求线程上的租户上下文已清理").isNull();
        assertThat(AuthorizationServerContextHolder.getContext()).isNull();
    }

    @Test
    @DisplayName("下游的其它异常原样上抛，不被当成状态无法判定")
    void otherFailuresPropagate() throws Exception {
        enableTenant();

        assertThatThrownBy(() -> this.filter.doFilter(new MockHttpServletRequest("GET", "/oauth2/acme/userinfo"),
                new MockHttpServletResponse(),
                (servletRequest, servletResponse) -> {
                    throw new IllegalStateException("boom");
                }))
                .isInstanceOf(IllegalStateException.class).hasMessage("boom");
        assertThat(TenantRequestContext.current()).isNull();
    }

    private void enableTenant() {
        SysTenant tenant = new SysTenant();
        tenant.setId(1L);
        tenant.setCode("acme");
        when(this.tenants.findByCode("acme")).thenReturn(tenant);
        when(this.accessGuard.requireEnabled(1L)).thenReturn(TenantGateState.fromWire("ENABLED|3|1"));
    }
}
