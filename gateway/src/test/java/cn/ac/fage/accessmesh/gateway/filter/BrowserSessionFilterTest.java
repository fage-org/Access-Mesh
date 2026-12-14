package cn.ac.fage.accessmesh.gateway.filter;

import cn.ac.fage.accessmesh.common.security.BrowserSessionPolicy;
import cn.dev33.satoken.SaManager;
import cn.dev33.satoken.config.SaTokenConfig;
import cn.dev33.satoken.dao.SaTokenDao;
import cn.dev33.satoken.dao.SaTokenDaoDefaultImpl;
import cn.dev33.satoken.stp.StpLogic;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpCookie;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;
import tools.jackson.databind.ObjectMapper;
import java.util.concurrent.atomic.AtomicReference;
import static org.assertj.core.api.Assertions.*;

class BrowserSessionFilterTest {
    private SaTokenConfig oldConfig;
    private SaTokenDao oldDao;
    private StpLogic oldLogic;
    private SaTokenDaoDefaultImpl dao;
    private final String marker = "a".repeat(43);
    private String token;
    private BrowserSessionFilter filter;
    @BeforeEach void setup() {
        oldConfig = SaManager.getConfig(); oldDao = SaManager.getSaTokenDao(); oldLogic = SaManager.stpLogicMap.get("login");
        SaManager.setConfig(new SaTokenConfig().setIsShare(false).setIsPrint(false));
        dao = new SaTokenDaoDefaultImpl(); SaManager.setSaTokenDao(dao);
        StpLogic logic = new StpLogic("login"); token = logic.createLoginSession(1L);
        logic.getTokenSessionByToken(token).set(BrowserSessionPolicy.SESSION_ATTRIBUTE, marker);
        filter = new BrowserSessionFilter("https://admin.example.test", new ObjectMapper());
    }
    @AfterEach void cleanup() {
        dao.destroy(); SaManager.setConfig(oldConfig); SaManager.setSaTokenDao(oldDao);
        SaManager.removeStpLogic("login"); if (oldLogic != null) SaManager.putStpLogic(oldLogic);
    }
    @Test void adaptsOnlyTheSelectedRealmAndStripsAllBrowserCredentialsFromDownstreamCookies() {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.post("/api/example/hello")
            .header("Origin", "https://admin.example.test").header(BrowserSessionPolicy.REQUEST_HEADER, "1")
            .header(BrowserSessionPolicy.SESSION_HEADER, marker)
            .cookie(new HttpCookie("__Host-am-tenant", token), new HttpCookie("__Host-am-platform", "private-platform-token")));
        AtomicReference<String> forwarded = new AtomicReference<>();
        filter.filter(exchange, next -> {
            forwarded.set(next.getRequest().getHeaders().getFirst("Authorization"));
            assertThat(next.getRequest().getHeaders().getFirst("Cookie")).isNull();
            assertThat(next.getRequest().getHeaders().getFirst(BrowserSessionPolicy.SESSION_HEADER)).isNull();
            return Mono.empty();
        }).block();
        assertThat(forwarded.get()).isEqualTo("Bearer " + token);
    }
    @Test void aNewCookieCannotBeUsedByAnOldPageMarker() {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.post("/api/access/user/page")
            .header("Origin", "https://admin.example.test").header(BrowserSessionPolicy.REQUEST_HEADER, "1")
            .header(BrowserSessionPolicy.SESSION_HEADER, "b".repeat(43)).cookie(new HttpCookie("__Host-am-tenant", token)));
        filter.filter(exchange, next -> { throw new AssertionError("must not forward"); }).block();
        assertThat(exchange.getResponse().getStatusCode().value()).isEqualTo(409);
        assertThat(exchange.getResponse().getBodyAsString().block()).contains("90002");
        assertThat(exchange.getResponse().getHeaders().getFirst("Set-Cookie")).isNull();
    }
    @Test void aToolBearerCanCoexistWithTheOtherRealmCookieButNotItsOwnRealm() {
        var platformOnly = MockServerWebExchange.from(MockServerHttpRequest.post("/api/example/hello")
            .header("Authorization", "Bearer tool-token").cookie(new HttpCookie("__Host-am-platform", "private")));
        AtomicReference<String> forwarded = new AtomicReference<>();
        filter.filter(platformOnly, next -> { forwarded.set(next.getRequest().getHeaders().getFirst("Authorization")); return Mono.empty(); }).block();
        assertThat(forwarded.get()).isEqualTo("Bearer tool-token");
        var mixed = MockServerWebExchange.from(MockServerHttpRequest.post("/api/example/hello")
            .header("Authorization", "Bearer " + token).cookie(new HttpCookie("__Host-am-tenant", token)));
        filter.filter(mixed, next -> { throw new AssertionError("must reject mixed credentials"); }).block();
        assertThat(mixed.getResponse().getStatusCode().value()).isEqualTo(400);
    }

    @ParameterizedTest(name = "不带浏览器 Cookie 的请求：{0}")
    @ValueSource(strings = {"bearer", "m2m", "oauth2", "anonymous", "first-login"})
    void requestsWithoutBrowserCookieStayOnTheCallingThread(String kind) {
        // T-ACCESS-181：会话绑定校验要同步读 Redis，只有携带浏览器 Cookie 的请求才会走到它；
        // 其余流量（首次登录不带 Cookie，同样不读会话）在本过滤器内不切线程
        //（Bearer 流量在 AuthTokenFilter 内的阻塞校验不在本卡范围）
        Thread caller = Thread.currentThread();
        AtomicReference<Thread> chained = new AtomicReference<>();
        filter.filter(request(kind), next -> { chained.set(Thread.currentThread()); return Mono.empty(); }).block();
        assertThat(chained.get()).as(kind).isSameAs(caller);
    }
    @Test void browserCookieRequestsRunSessionValidationOffTheCallingThread() {
        Thread caller = Thread.currentThread();
        AtomicReference<Thread> chained = new AtomicReference<>();
        filter.filter(request("cookie"), next -> { chained.set(Thread.currentThread()); return Mono.empty(); }).block();
        assertThat(chained.get()).isNotSameAs(caller);
        assertThat(chained.get().getName()).startsWith("boundedElastic");
    }
    @ParameterizedTest(name = "登录入口的路径写法变体：{0}")
    @ValueSource(strings = {"/api/access/auth/browser-login;x=1", "/api/access/auth/browser-login/",
        "/api/access/auth//browser-login"})
    void entryClassificationUsesTheNormalizedPath(String path) {
        // 入口分类按共享规范化路径：变体写法仍是登录入口，缺 Origin/Referer 一律 403，
        // 不因写法不同被当成普通业务请求转给下游
        // 经 URI 构造请求：字符串模板形态会按需再编码，测不到原始请求路径里的转义写法
        var exchange = MockServerWebExchange.from(MockServerHttpRequest
            .method(org.springframework.http.HttpMethod.POST, java.net.URI.create(path))
            .header(BrowserSessionPolicy.REQUEST_HEADER, "1"));
        filter.filter(exchange, next -> { throw new AssertionError("must reject before forwarding"); }).block();
        assertThat(exchange.getResponse().getStatusCode().value()).as(path).isEqualTo(403);
    }
    @Test void realmOfPlatformEndpointsSurvivesMatrixParameters() {
        // 平台管理端点带矩阵参数：旧读法把它归到租户域，找不到租户 Cookie 即按会话不一致拒绝；
        // 规范化后仍归平台域，按平台 Cookie 完成绑定校验并转成下游的 Bearer 协议
        StpLogic oldPlatform = SaManager.stpLogicMap.get("platform-operator");
        StpLogic platform = new StpLogic("platform-operator");
        String platformToken = platform.createLoginSession(1L);
        platform.getTokenSessionByToken(platformToken).set(BrowserSessionPolicy.SESSION_ATTRIBUTE, marker);
        try {
            var exchange = MockServerWebExchange.from(MockServerHttpRequest.post("/api/access/platform-account/page;x=1")
                .header("Origin", "https://admin.example.test").header(BrowserSessionPolicy.REQUEST_HEADER, "1")
                .header(BrowserSessionPolicy.SESSION_HEADER, marker)
                .cookie(new HttpCookie("__Host-am-platform", platformToken)));
            AtomicReference<String> forwarded = new AtomicReference<>();
            filter.filter(exchange, next -> { forwarded.set(next.getRequest().getHeaders().getFirst("Authorization")); return Mono.empty(); }).block();
            assertThat(forwarded.get()).isEqualTo("Bearer " + platformToken);
        } finally {
            SaManager.removeStpLogic("platform-operator"); if (oldPlatform != null) SaManager.putStpLogic(oldPlatform);
        }
    }
    private MockServerWebExchange request(String kind) {
        var request = MockServerHttpRequest.post("/api/example/hello");
        MockServerWebExchange exchange;
        switch (kind) {
            case "bearer" -> exchange = MockServerWebExchange.from(request.header("Authorization", "Bearer tool-token"));
            case "m2m" -> exchange = MockServerWebExchange.from(request.header("X-Credential-Id", "sc-a")
                .header("X-Credential-Secret", "sk-b"));
            case "oauth2" -> exchange = MockServerWebExchange.from(MockServerHttpRequest.post("/api/access/auth/oauth2/token"));
            case "first-login" -> {
                // 首次登录不带 Cookie：入口识别后直接转给 access-service 路由，不读会话
                exchange = MockServerWebExchange.from(MockServerHttpRequest.post("/api/access/auth/browser-login")
                    .header("Origin", "https://admin.example.test").header(BrowserSessionPolicy.REQUEST_HEADER, "1"));
                exchange.getAttributes().put(org.springframework.cloud.gateway.support.ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR,
                    org.springframework.cloud.gateway.route.Route.async().id("access-service")
                        .uri(java.net.URI.create("lb://access-service")).predicate(e -> true).build());
            }
            case "cookie" -> exchange = MockServerWebExchange.from(request.header("Origin", "https://admin.example.test")
                .header(BrowserSessionPolicy.REQUEST_HEADER, "1").header(BrowserSessionPolicy.SESSION_HEADER, marker)
                .cookie(new HttpCookie("__Host-am-tenant", token)));
            default -> exchange = MockServerWebExchange.from(request);
        }
        return exchange;
    }
}
