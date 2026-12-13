package cn.ac.fage.accessmesh.gateway.filter;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpMethod;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

import org.mockito.Mockito;

/**
 * 路径规范化过滤器回归锁（T-ACCESS-180）。
 * <p>
 * 规范化路径写进 exchange 属性供后续匹配与签名域消费；{@code ..} 穿越段（含编码变体与借矩阵参数
 * 遮蔽的写法）和转义非法的路径回 HTTP 400 且不进入后续过滤器；拒绝响应带请求 ID、不回显原始路径。
 * 顺序锁：晚于请求 ID 生成与请求头清洗，早于一切会话、认证、白名单与业务过滤器。
 * </p>
 */
class PathNormalizationFilterTest {

    private final PathNormalizationFilter filter = new PathNormalizationFilter(JsonMapper.builder().build());
    private final AtomicReference<ServerWebExchange> chained = new AtomicReference<>();
    private final GatewayFilterChain chain = exchange -> {
        chained.set(exchange);
        return Mono.empty();
    };

    /** 泛型 getAttribute 直接套 assertThat 会重载歧义，先落到 String。 */
    private static String normalizedPathOf(ServerWebExchange exchange) {
        return exchange.getAttribute(PathNormalizationFilter.NORMALIZED_PATH_ATTRIBUTE);
    }

    private MockServerWebExchange exchange(String rawPath, String requestId) {
        MockServerHttpRequest.BaseBuilder<?> builder =
            MockServerHttpRequest.method(HttpMethod.POST, URI.create("http://localhost" + rawPath));
        if (requestId != null) {
            builder.header("X-Request-Id", requestId);
        }
        MockServerWebExchange exchange = MockServerWebExchange.from(builder.build());
        if (requestId != null) {
            exchange.getAttributes().put("requestId", requestId);
        }
        return exchange;
    }

    @Test
    @DisplayName("规范化路径写入属性并放行：查询串、矩阵参数、重复斜杠、当前目录段、尾斜杠都被归一")
    void shouldExposeNormalizedPathAndContinue_whenPathIsValid() {
        MockServerWebExchange exchange = exchange("/api/access//user/./list;x=1/?q=1#f", "req-1");

        filter.filter(exchange, chain).block();

        assertThat(chained.get()).isSameAs(exchange);
        assertThat(normalizedPathOf(exchange))
            .isEqualTo("/api/access/user/list");
    }

    @Test
    @DisplayName("根路径：属性为 /")
    void shouldExposeRoot_whenPathIsRoot() {
        MockServerWebExchange exchange = exchange("/?q=1", null);

        filter.filter(exchange, chain).block();

        assertThat(normalizedPathOf(exchange)).isEqualTo("/");
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = {
        "/api/access/auth/../user/list",
        "/api/..",
        "/..",
        "/../",
        "/api/access/..;/user/list",
        "/api/access/auth/..;jsessionid=x/user/list",
        "/api/access/auth/%2E%2E/user/list",
        "/api/access/auth/.%2E/user/list",
        "/api/access/%2e.;x=1/user/list",
        "//api/access/../user",
        "/api/access/./../user",
        "/api/access/%2E%2E"})
    @DisplayName("含 .. 穿越段（含编码变体与矩阵参数遮蔽）：HTTP 400，不进入后续过滤器")
    void shouldReject400_whenPathContainsTraversal(String rawPath) {
        MockServerWebExchange exchange = exchange(rawPath, "req-2");

        filter.filter(exchange, chain).block();

        assertThat(chained.get()).isNull();
        assertThat(exchange.getResponse().getStatusCode().value()).isEqualTo(400);
        assertThat(exchange.getResponse().getHeaders().getContentType().toString()).startsWith("application/json");
        String body = exchange.getResponse().getBodyAsString().block();
        assertThat(body).contains("\"code\":400").contains("\"requestId\":\"req-2\"").contains("\"traceId\":\"req-2\"");
        assertThat(body).doesNotContain("..").doesNotContain("/api");
    }

    @Test
    @DisplayName("转义非法或相对的路径：HTTP 400（此类请求在更早阶段已被框架拒绝，本处锁过滤器自身的契约）")
    void shouldReject400_whenPathIsMalformed() {
        for (String malformed : List.of("/api/access/user%", "/api/access/user%zz", "/api/access/%E7%94", "api/access")) {
            MockServerHttpRequest real = MockServerHttpRequest.post("/api/access/user/list").build();
            MockServerHttpRequest request = Mockito.spy(real);
            URI uri = Mockito.mock(URI.class);
            Mockito.when(uri.getRawPath()).thenReturn(malformed);
            Mockito.doReturn(uri).when(request).getURI();
            MockServerWebExchange exchange = MockServerWebExchange.from(request);
            exchange.getAttributes().put("requestId", "req-3");

            filter.filter(exchange, chain).block();

            assertThat(chained.get()).as(malformed).isNull();
            assertThat(exchange.getResponse().getStatusCode().value()).as(malformed).isEqualTo(400);
            assertThat(normalizedPathOf(exchange)).as(malformed).isNull();
        }
    }

    @Test
    @DisplayName("属性未写入时按原始请求路径现算并缓存（过滤器尚未执行的调用方）")
    void shouldComputeAndCache_whenAttributeMissing() {
        MockServerWebExchange exchange = exchange("/api/access/user/list;x=1", null);

        String first = PathNormalizationFilter.normalizedPath(exchange);
        String second = PathNormalizationFilter.normalizedPath(exchange);

        assertThat(first).isEqualTo("/api/access/user/list");
        assertThat(second).isEqualTo("/api/access/user/list");
        assertThat(normalizedPathOf(exchange))
            .isEqualTo("/api/access/user/list");
    }

    @Test
    @DisplayName("过滤器顺序 -88：晚于请求 ID 生成(-100)与请求头清洗(-90)，早于会话(-85)/白名单(-80)/透传(-79)与认证、签名各过滤器")
    void orderPrecedesEveryPathConsumer() {
        cn.ac.fage.accessmesh.gateway.config.GatewayProperties properties =
            new cn.ac.fage.accessmesh.gateway.config.GatewayProperties();
        int order = filter.getOrder();

        assertThat(order).isEqualTo(-88);
        assertThat(order).isGreaterThan(-100).isGreaterThan(new HeaderCleanFilter(properties).getOrder());
        assertThat(order).isLessThan(-85);
        assertThat(order).isLessThan(new WhitelistFilter(properties).getOrder());
        assertThat(order).isLessThan(new OAuth2PassthroughFilter(properties).getOrder());
        assertThat(order).isLessThan(-75).isLessThan(-70).isLessThan(-65).isLessThan(-60).isLessThan(-35);
    }
}
