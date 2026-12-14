package cn.ac.fage.accessmesh.gateway.filter;

import cn.ac.fage.accessmesh.common.security.PlatformEndpoints;
import cn.ac.fage.accessmesh.common.security.TenantGateProtocol;
import cn.ac.fage.accessmesh.common.security.TenantGateState;
import cn.ac.fage.accessmesh.common.security.TenantSessionStamp;
import cn.ac.fage.accessmesh.gateway.config.GatewayProperties;
import cn.ac.fage.accessmesh.gateway.service.TenantGateResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.ReactiveValueOperations;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 租户即时门禁（T-ACCESS-167）：正常流量单键 GET，键缺失或预阻断时回源，任何不确定一律拒绝。 */
@SuppressWarnings("unchecked")
class TenantGateFilterTest {
    private static final long TENANT = 2L;
    private static final String KEY = TenantGateProtocol.key(TENANT);

    private final ReactiveStringRedisTemplate redis = mock(ReactiveStringRedisTemplate.class);
    private final ReactiveValueOperations<String, String> values = mock(ReactiveValueOperations.class);
    private final TenantGateResolver resolver = mock(TenantGateResolver.class);
    private final TenantGateFilter filter =
        new TenantGateFilter(redis, resolver, JsonMapper.builder().configureForJackson2().build());

    @BeforeEach
    void stubReads() {
        when(redis.opsForValue()).thenReturn(values);
    }

    @ParameterizedTest
    @CsvSource({"ENABLED|7|3,7,6,6,false,200", "DISABLED|8|4,7,6,6,false,403",
        "ENABLED|8|3,7,6,6,false,401", "ENABLED|7|3,7,6,7,false,401", "ENABLED|7|3,7,6,6,true,403"})
    void checksLiveGateBeforePermissionChain(String wire, long epoch, long stampVersion, long currentVersion,
                                             boolean forced, int status) {
        when(values.get(KEY)).thenReturn(Mono.just(wire));
        var exchange = exchange("/api/access/user/page", epoch, stampVersion, currentVersion, forced);
        assertThat(passed(exchange)).isEqualTo(status == 200);
        if (status != 200) assertThat(exchange.getResponse().getStatusCode().value()).isEqualTo(status);
        verify(resolver, never()).resolve(anyLong());
    }

    @ParameterizedTest
    @ValueSource(strings = {"ENABLED|7|3", "DISABLED|8|4"})
    void missingKeyIsResolvedFromDatabaseAndCacheFillIsLeftToAccessService(String fact) {
        // 键过期是短 TTL 下的常态：普通单键 GET 得不到记录时经 access-service 回源，直接用返回的事实判定
        when(values.get(KEY)).thenReturn(Mono.empty());
        when(resolver.resolve(TENANT)).thenReturn(Mono.just(TenantGateState.fromWire(fact)));
        var exchange = exchange("/api/access/user/page", 7, 6, 6, false);
        assertThat(passed(exchange)).isEqualTo("ENABLED|7|3".equals(fact));
        if (!"ENABLED|7|3".equals(fact)) assertThat(exchange.getResponse().getStatusCode().value()).isEqualTo(403);
        verify(resolver).resolve(TENANT);
    }

    @ParameterizedTest
    @ValueSource(strings = {"BLOCKED|7|3", "ENABLED|7", "garbage", "UNAVAILABLE|0|0"})
    void blockedOrMalformedRecordIsResolvedNotTrusted(String wire) {
        // 预阻断记录与格式非法的旧值都不是可放行状态，也不是拒绝依据：回源取数据库事实
        when(values.get(KEY)).thenReturn(Mono.just(wire));
        when(resolver.resolve(TENANT)).thenReturn(Mono.just(TenantGateState.fromWire("ENABLED|7|3")));
        assertThat(passed(exchange("/api/access/user/page", 7, 6, 6, false))).isTrue();
        verify(resolver).resolve(TENANT);
    }

    @Test
    void resolveFailureOrTimeoutCannotFallThroughToCachedPermissions() {
        when(values.get(KEY)).thenReturn(Mono.empty());
        when(resolver.resolve(TENANT)).thenReturn(Mono.error(new IllegalStateException("timeout")));
        var exchange = exchange("/api/access/user/page", 7, 6, 6, false);
        assertThat(passed(exchange)).isFalse();
        assertThat(exchange.getResponse().getStatusCode().value()).isEqualTo(503);
    }

    @Test
    void emptyResolveResultIsRejected() {
        when(values.get(KEY)).thenReturn(Mono.empty());
        when(resolver.resolve(TENANT)).thenReturn(Mono.empty());
        var exchange = exchange("/api/access/user/page", 7, 6, 6, false);
        assertThat(passed(exchange)).isFalse();
        assertThat(exchange.getResponse().getStatusCode().value()).isEqualTo(503);
    }

    @Test
    void wrongTypeKeyInRedisIsResolvedAndNotTreatedAsOutage() {
        when(values.get(KEY)).thenReturn(Mono.error(
            new IllegalStateException("WRONGTYPE Operation against a key holding the wrong kind of value")));
        when(resolver.resolve(TENANT)).thenReturn(Mono.just(TenantGateState.fromWire("ENABLED|7|3")));
        assertThat(passed(exchange("/api/access/user/page", 7, 6, 6, false))).isTrue();
        verify(resolver).resolve(TENANT);
    }

    @Test
    void redisFailureRejectsWithoutResolving() {
        // Redis 不可用时会话本身已无法校验：不回源，直接 fail-closed
        when(values.get(KEY)).thenReturn(Mono.error(new IllegalStateException("unavailable")));
        var exchange = exchange("/api/access/user/page", 7, 6, 6, false);
        assertThat(passed(exchange)).isFalse();
        assertThat(exchange.getResponse().getStatusCode().value()).isEqualTo(503);
        verify(resolver, never()).resolve(anyLong());
    }

    @Test
    void missingStampOrCurrentCredentialVersionIsUnauthenticated() {
        when(values.get(KEY)).thenReturn(Mono.just("ENABLED|7|3"));
        var noStamp = exchange("/api/access/user/page", 7, 6, 6, false);
        noStamp.getAttributes().remove(AuthTokenFilter.STAMP_ATTR);
        assertThat(passed(noStamp)).isFalse();
        assertThat(noStamp.getResponse().getStatusCode().value()).isEqualTo(401);
        var noVersion = exchange("/api/access/user/page", 7, 6, 6, false);
        noVersion.getAttributes().remove(AuthTokenFilter.CREDENTIAL_VERSION_ATTR);
        assertThat(passed(noVersion)).isFalse();
        assertThat(noVersion.getResponse().getStatusCode().value()).isEqualTo(401);
        verify(resolver, never()).resolve(anyLong());
    }

    @Test
    void forcedUserCanReachPasswordChangeButStillNeedsLiveTenant() {
        when(values.get(KEY)).thenReturn(Mono.just("ENABLED|7|3"), Mono.just("DISABLED|8|4"));
        assertThat(passed(exchange("/api/access/user/reset-password", 7, 6, 6, true))).isTrue();
        var disabled = exchange("/api/access/user/reset-password", 7, 6, 6, true);
        assertThat(passed(disabled)).isFalse();
        assertThat(disabled.getResponse().getStatusCode().value()).isEqualTo(403);
    }

    @ParameterizedTest(name = "改密入口的路径写法变体：{0}")
    @ValueSource(strings = {"/api/access/user/reset-password;x=1", "/api/access/user/reset-password/",
        "/api/access/user//reset-password", "/api/access/user/%72eset-password",
        "/api/access/user/reset%2Dpassword"})
    void forcedUserReachesPasswordChangeWrittenAsPathVariant(String path) {
        // T-ACCESS-181：强制改密期的放行清单按共享规范化路径匹配——下游按同一规范化路径把请求
        // 路由到改密入口，网关不得因为这些写法把用户挡在改密之外（非保留字符的编码与原字符等价）
        when(values.get(KEY)).thenReturn(Mono.just("ENABLED|7|3"));
        assertThat(passed(exchange(path, 7, 6, 6, true))).as(path).isTrue();
    }

    @ParameterizedTest(name = "不是改密入口的写法：{0}")
    @ValueSource(strings = {"/api/access/user/reset-password/extra", "/api/access/user/reset%5Fpassword",
        "/api/access/user/reset-password-other"})
    void forcedUserCannotReachOtherEndpointsWrittenToResemblePasswordChange(String path) {
        // 相邻路径与形似写法（%5F 是下划线）规范化后都不是改密入口
        when(values.get(KEY)).thenReturn(Mono.just("ENABLED|7|3"));
        var rejected = exchange(path, 7, 6, 6, true);
        assertThat(passed(rejected)).as(path).isFalse();
        assertThat(rejected.getResponse().getStatusCode().value()).isEqualTo(403);
    }

    @Test
    void exactPlatformPathsUseIndependentBackendAuthentication() {
        var whitelist = new WhitelistFilter(new GatewayProperties());
        for (String path : PlatformEndpoints.paths()) {
            var exchange = MockServerWebExchange.from(MockServerHttpRequest.post(path));
            var chained = new AtomicBoolean();
            whitelist.filter(exchange, e -> filter.filter(e, next -> {
                chained.set(true);
                return Mono.empty();
            })).block();
            assertThat(chained.get()).as(path).isTrue();
        }
        var unknown = MockServerWebExchange.from(MockServerHttpRequest.post("/api/access/tenant/unknown"));
        whitelist.filter(unknown, e -> Mono.empty()).block();
        assertThat((Object) unknown.getAttribute("skipAuth")).isNull();
        verify(resolver, never()).resolve(anyLong());
    }

    /** 驱动过滤器并返回是否进入后续链；拒绝时响应已写出。 */
    private boolean passed(MockServerWebExchange exchange) {
        var chained = new AtomicBoolean();
        filter.filter(exchange, e -> {
            chained.set(true);
            return Mono.empty();
        }).block();
        return chained.get();
    }

    private MockServerWebExchange exchange(String path, long epoch, long stampVersion, long currentVersion,
                                           boolean forced) {
        // 经 URI 构造请求：字符串模板形态会按需再编码，测不到原始请求路径里的转义写法
        var exchange = MockServerWebExchange.from(
            MockServerHttpRequest.method(org.springframework.http.HttpMethod.POST, java.net.URI.create(path)));
        exchange.getAttributes().put("tenantId", TENANT);
        exchange.getAttributes().put(AuthTokenFilter.STAMP_ATTR, new TenantSessionStamp(epoch, stampVersion, forced));
        exchange.getAttributes().put(AuthTokenFilter.CREDENTIAL_VERSION_ATTR, currentVersion);
        return exchange;
    }
}
