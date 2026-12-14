package cn.ac.fage.accessmesh.gateway.filter;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * M2M 凭证识别过滤器测试矩阵（T-PERM-070，service-authentication.md §3.3）。
 * <p>锁定：完整凭证头 + 精确 M2M 路径 → skipAuth（仅透传、access-service 仲裁器终验）；
 * 半头/缺头/非 M2M 路径/方法不匹配 → 不置 skipAuth（回落 AuthTokenFilter 401）；
 * 管理端点不被凭证旁路（完整凭证头调管理端点同样不 skipAuth）。</p>
 */
class M2mCredentialFilterTest {

    private final M2mCredentialFilter filter = new M2mCredentialFilter();
    private final GatewayFilterChain chain = mock(GatewayFilterChain.class);

    private MockServerWebExchange exchange(String method, String path, String credentialId, String credentialSecret) {
        MockServerHttpRequest.BodyBuilder builder =
            MockServerHttpRequest.method(org.springframework.http.HttpMethod.valueOf(method), java.net.URI.create(path));
        if (credentialId != null) {
            builder.header(M2mCredentialFilter.HEADER_CREDENTIAL_ID, credentialId);
        }
        if (credentialSecret != null) {
            builder.header(M2mCredentialFilter.HEADER_CREDENTIAL_SECRET, credentialSecret);
        }
        return MockServerWebExchange.from(builder.build());
    }

    private boolean invokesWithSkipAuth(MockServerWebExchange exchange) {
        when(chain.filter(any())).thenReturn(Mono.empty());
        filter.filter(exchange, chain).block();
        return Boolean.TRUE.equals(exchange.getAttribute("skipAuth"));
    }

    @Test
    void allCredentialEndpointsShareGatewayAllowlist() {
        for (var endpoint : cn.ac.fage.accessmesh.common.security.M2mCredentialEndpoints.endpoints()) {
            assertThat(invokesWithSkipAuth(exchange(endpoint.method(), endpoint.path(), "sc-a", "sk-b")))
                .as(endpoint.path()).isTrue();
        }
    }

    @Test
    @DisplayName("完整凭证头 + M2M 路径（sync/full-sync/manifest）→ skipAuth=true")
    void completeCredentialOnM2mPath_setsSkipAuth() {
        assertThat(invokesWithSkipAuth(exchange("POST", "/api/access/resource-entity/sync", "sc-a", "sk-b"))).isTrue();
        assertThat(invokesWithSkipAuth(exchange("POST", "/api/access/resource-entity/full-sync", "sc-a", "sk-b"))).isTrue();
        assertThat(invokesWithSkipAuth(exchange("POST",
            "/api/access/integration/permission-manifest/full-sync", "sc-a", "sk-b"))).isTrue();
    }

    @Test
    @DisplayName("半头（缺 secret）→ 不 skipAuth（回落 AuthTokenFilter 401）")
    void halfHeaders_noSkipAuth() {
        assertThat(invokesWithSkipAuth(exchange("POST", "/api/access/resource-entity/sync", "sc-a", null))).isFalse();
        assertThat(invokesWithSkipAuth(exchange("POST", "/api/access/resource-entity/sync", null, "sk-b"))).isFalse();
    }

    @Test
    @DisplayName("完整凭证头 + M2M 清单端点（查询/同步族）→ skipAuth；管理端点 → 不 skipAuth（管理端点不被凭证旁路）")
    void completeCredential_m2mListedSkipAuth_butManagementBlocked() {
        assertThat(invokesWithSkipAuth(exchange("POST", "/api/access/auth/query-resources", "sc-a", "sk-b"))).isTrue();
        assertThat(invokesWithSkipAuth(exchange("POST", "/api/access/service-credential/list", "sc-a", "sk-b"))).isFalse();
        assertThat(invokesWithSkipAuth(exchange("POST", "/api/access/abstract-user/full-sync", "sc-a", "sk-b"))).isTrue();
    }

    @Test
    @DisplayName("方法不匹配（GET 同路径）→ 不 skipAuth（method+精确路径双因子）")
    void methodMismatch_noSkipAuth() {
        assertThat(invokesWithSkipAuth(exchange("GET", "/api/access/resource-entity/sync", "sc-a", "sk-b"))).isFalse();
    }

    @Test
    @DisplayName("空白头值视为缺失 → 不 skipAuth")
    void blankHeaderValues_noSkipAuth() {
        assertThat(invokesWithSkipAuth(exchange("POST", "/api/access/resource-entity/sync", " ", "sk-b"))).isFalse();
        assertThat(invokesWithSkipAuth(exchange("POST", "/api/access/resource-entity/sync", "sc-a", ""))).isFalse();
    }

    @ParameterizedTest(name = "M2M 端点的路径写法变体：{0}")
    @ValueSource(strings = {"/api/access/abstract-user/sync;x=1", "/api/access/abstract-user/sync/",
        "/api/access/abstract-user//sync", "/api/access/abstract-user/%73ync"})
    @DisplayName("端点的写法变体（矩阵参数、尾斜杠、重复斜杠、非保留字符编码）→ 与规范写法同一结论：skipAuth")
    void pathVariantsOfM2mEndpoint_setSkipAuth(String path) {
        // T-ACCESS-181：端点匹配按共享规范化路径，与服务端仲裁器白名单同一结论；
        // 不出现「网关按无凭证回落 401、服务端本会按 M2M 放行」的写法分裂
        assertThat(invokesWithSkipAuth(exchange("POST", path, "sc-a", "sk-b"))).as(path).isTrue();
    }

    @ParameterizedTest(name = "不是 M2M 端点的写法：{0}")
    @ValueSource(strings = {"/api/access/abstract-user%2Fsync", "/api/access/abstract-user/sync/extra",
        "/api/access/abstract-user/sync-other", "/api/access/service-credential/list;x=1"})
    @DisplayName("百分号转义的分隔符、相邻路径与其他端点（含其变体）→ 不 skipAuth")
    void encodedSeparatorOrSiblingPaths_doNotSkipAuth(String path) {
        // %2F 不升格为分隔符：解码后匹配的旧读法会把它当成 sync 端点
        assertThat(invokesWithSkipAuth(exchange("POST", path, "sc-a", "sk-b"))).as(path).isFalse();
    }
}
