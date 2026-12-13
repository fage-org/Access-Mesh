package cn.ac.fage.accessmesh.gateway.filter;

import cn.ac.fage.accessmesh.gateway.config.GatewayProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpMethod;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 白名单匹配回归锁（T-ACCESS-180）。
 * <p>
 * 白名单按规范化路径匹配：同一资源的不同写法（矩阵参数、重复斜杠、当前目录段、尾斜杠、非保留字符转义）
 * 与规范路径结论一致——否则 {@code /api/access/auth/login;x=1} 这类写法会被网关当成受保护路径
 * 要求会话，或反过来让受保护路径的变体漏过判定。保留字符的转义不升格为分隔符：
 * {@code %2F} 不是 {@code /}，不得借它拼出白名单路径。
 * </p>
 */
class WhitelistFilterTest {

    static Stream<Arguments> whitelistedSpellings() {
        return Stream.of(
            Arguments.of("/api/access/auth/login"),
            Arguments.of("/api/access/auth/login;x=1"),
            Arguments.of("/api/access/auth//login"),
            Arguments.of("/api/access/auth/./login"),
            Arguments.of("/api/access/auth/login/"),
            Arguments.of("/api/access/auth/logi%6E"),
            Arguments.of("/api/access/user/reset-password;jsessionid=abc"),
            Arguments.of("/api/access/auth/oauth2/token"),
            Arguments.of("/api/access/auth/oauth2/token;tenant=1"),
            Arguments.of("/api/access/auth/oauth2//revoke"),
            // /api/access/auth/oauth2/** 整族在会话入口清单内
            Arguments.of("/api/access/auth/oauth2/authorize"),
            Arguments.of("/api/access/auth/oauth2/authorize;a=1"),
            Arguments.of("/api/access/platform-auth/login"),
            Arguments.of("/api/access/platform-auth/login;x=1"));
    }

    static Stream<Arguments> protectedSpellings() {
        return Stream.of(
            Arguments.of("/api/access/auth/check"),
            Arguments.of("/api/access/auth/check;x=1"),
            Arguments.of("/api/access/auth//check"),
            Arguments.of("/api/access/auth/check/"),
            Arguments.of("/api/access/auth/interface-admission"),
            Arguments.of("/api/access/auth/interface-admission;"),
            Arguments.of("/api/access/user/list"),
            Arguments.of("/api/access/user/list;x=1"),
            Arguments.of("/api/example/demo/hello;jsessionid=abc"),
            // 保留字符的转义不升格为分隔符：不是白名单路径
            Arguments.of("/api/access/auth%2Flogin"),
            Arguments.of("/api/access/auth/login%2F"),
            Arguments.of("/api/access/user/reset%2Fpassword"),
            // 非保留字符解码后成了别的路径：按解码后的真实路径判定
            Arguments.of("/api/access/auth/logi%6E2"),
            Arguments.of("/api/access/auth/logi%6Ex"),
            Arguments.of("/api/access/auth/%7Echeck"));
    }

    private final WhitelistFilter filter = new WhitelistFilter(new GatewayProperties());
    private final GatewayFilterChain chain = chainThatContinues();

    private static GatewayFilterChain chainThatContinues() {
        GatewayFilterChain chain = mock(GatewayFilterChain.class);
        when(chain.filter(any())).thenReturn(Mono.empty());
        return chain;
    }

    private Boolean skipAuthOf(String rawPath) {
        MockServerWebExchange exchange = MockServerWebExchange.from(
            MockServerHttpRequest.method(HttpMethod.POST, URI.create("http://localhost" + rawPath)).build());
        filter.filter(exchange, chain).block();
        return exchange.getAttribute("skipAuth");
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("whitelistedSpellings")
    @DisplayName("会话入口族与平台入口：规范路径及其各种写法都放行")
    void shouldSkipAuth_whenPathIsWhitelistedInAnySpelling(String rawPath) {
        assertThat(skipAuthOf(rawPath)).isEqualTo(Boolean.TRUE);
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("protectedSpellings")
    @DisplayName("受保护路径：规范路径及其各种写法都不放行")
    void shouldNotSkipAuth_whenPathIsProtectedInAnySpelling(String rawPath) {
        assertThat(skipAuthOf(rawPath)).isNull();
    }

    @Test
    @DisplayName("规范化结果写入 exchange 属性，供后续过滤器与签名域统一消费")
    void shouldExposeNormalizedPath_whenFilterRuns() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.method(HttpMethod.POST,
            URI.create("http://localhost/api/access//user/./list;x=1/?q=1")).build());

        filter.filter(exchange, chain).block();

        String normalized = exchange.getAttribute(PathNormalizationFilter.NORMALIZED_PATH_ATTRIBUTE);
        assertThat(normalized).isEqualTo("/api/access/user/list");
    }
}
