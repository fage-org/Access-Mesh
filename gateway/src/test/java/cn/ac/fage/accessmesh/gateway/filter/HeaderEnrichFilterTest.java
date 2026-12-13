package cn.ac.fage.accessmesh.gateway.filter;

import cn.ac.fage.accessmesh.gateway.config.GatewayProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 请求头增强过滤器回归锁（T-ACCESS-180 增主体类型头）。
 * <p>
 * 身份头（租户、用户、用户名、主体类型）与签名头同属一份凭证：主体类型码由 AuthTokenFilter 自会话读出，
 * 在此注入 {@code X-User-Type}，随后进入签名域，下游验签时一并核对。
 * </p>
 */
class HeaderEnrichFilterTest {

    private final AtomicReference<org.springframework.http.server.reactive.ServerHttpRequest> downstream =
        new AtomicReference<>();

    private void run(ServerWebExchange exchange) {
        run(new GatewayProperties(), exchange);
    }

    private void run(GatewayProperties properties, ServerWebExchange exchange) {
        new HeaderEnrichFilter(properties)
            .filter(exchange, passed -> {
                downstream.set(passed.getRequest());
                return Mono.empty();
            }).block();
    }

    @Test
    @DisplayName("已认证请求：注入请求 ID 与四枚身份头（含主体类型）")
    void shouldInjectIdentityHeadersIncludingSubjectType_whenAuthenticated() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
            MockServerHttpRequest.post("/api/access/user/list").build());
        exchange.getAttributes().put("requestId", "req-1");
        exchange.getAttributes().put("userId", 100L);
        exchange.getAttributes().put("tenantId", 1L);
        exchange.getAttributes().put("userName", "alice");
        exchange.getAttributes().put("subjectTypeCode", "LOCAL_USER");

        run(exchange);

        assertThat(downstream.get().getHeaders().getFirst("X-Request-Id")).isEqualTo("req-1");
        assertThat(downstream.get().getHeaders().getFirst("X-User-Id")).isEqualTo("100");
        assertThat(downstream.get().getHeaders().getFirst("X-Tenant-Id")).isEqualTo("1");
        assertThat(downstream.get().getHeaders().getFirst("X-User-Name")).isEqualTo("alice");
        assertThat(downstream.get().getHeaders().getFirst("X-User-Type")).isEqualTo("LOCAL_USER");
    }

    @Test
    @DisplayName("白名单请求：只注入请求 ID，不注入身份头")
    void shouldInjectOnlyRequestId_whenWhitelisted() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
            MockServerHttpRequest.post("/api/access/auth/login").build());
        exchange.getAttributes().put("requestId", "req-2");
        exchange.getAttributes().put("userId", 100L);
        exchange.getAttributes().put("tenantId", 1L);
        exchange.getAttributes().put("subjectTypeCode", "LOCAL_USER");
        exchange.getAttributes().put("skipAuth", true);

        run(exchange);

        assertThat(downstream.get().getHeaders().getFirst("X-Request-Id")).isEqualTo("req-2");
        for (String name : new String[]{"X-User-Id", "X-Tenant-Id", "X-User-Name", "X-User-Type"}) {
            assertThat(downstream.get().getHeaders().containsHeader(name)).as(name).isFalse();
        }
    }

    @Test
    @DisplayName("主体类型属性缺失：不写主体类型头")
    void shouldNotWriteSubjectTypeHeader_whenAttributeMissing() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
            MockServerHttpRequest.post("/api/access/user/list").build());
        exchange.getAttributes().put("userId", 100L);
        exchange.getAttributes().put("tenantId", 1L);

        run(exchange);

        assertThat(downstream.get().getHeaders().containsHeader("X-User-Type")).isFalse();
        assertThat(downstream.get().getHeaders().getFirst("X-User-Id")).isEqualTo("100");
    }

    @Test
    @DisplayName("身份头名是协议常量：配置里出现同名键也不改变下游读取的头名")
    void shouldKeepProtocolHeaderNames_whenConfigurationCarriesHeaderNameKeys() {
        // 租户/用户/主体类型三枚头名不再是配置项（绑定器忽略未知键），配置里写了同名键也不会让下游读不到身份
        MockEnvironment environment = new MockEnvironment()
            .withProperty("gateway.header.enrich.tenant-id", "X-Tenant")
            .withProperty("gateway.header.enrich.user-id", "X-Uid")
            .withProperty("gateway.header.enrich.user-type", "X-Subject");
        GatewayProperties bound = Binder.get(environment)
            .bindOrCreate("gateway", Bindable.of(GatewayProperties.class));
        MockServerWebExchange exchange = MockServerWebExchange.from(
            MockServerHttpRequest.post("/api/access/user/list").build());
        exchange.getAttributes().put("userId", 100L);
        exchange.getAttributes().put("tenantId", 1L);
        exchange.getAttributes().put("subjectTypeCode", "LOCAL_USER");

        run(bound, exchange);

        assertThat(downstream.get().getHeaders().getFirst("X-User-Id")).isEqualTo("100");
        assertThat(downstream.get().getHeaders().getFirst("X-Tenant-Id")).isEqualTo("1");
        assertThat(downstream.get().getHeaders().getFirst("X-User-Type")).isEqualTo("LOCAL_USER");
        for (String name : new String[]{"X-Uid", "X-Tenant", "X-Subject"}) {
            assertThat(downstream.get().getHeaders().containsHeader(name)).as(name).isFalse();
        }
    }
}
