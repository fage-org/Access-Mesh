package cn.ac.fage.accessmesh.gateway.filter;

import tools.jackson.databind.json.JsonMapper;

import static cn.ac.fage.accessmesh.gateway.support.PermissionFilterTestSupport.routedExchange;
import static cn.ac.fage.accessmesh.gateway.support.PermissionFilterTestSupport.utcMatcher;

import cn.ac.fage.accessmesh.common.cache.CacheProperties;
import cn.ac.fage.accessmesh.common.cache.CacheService;
import cn.ac.fage.accessmesh.common.cache.DefaultCacheService;
import cn.ac.fage.accessmesh.common.cache.impl.CaffeineLocalCacheStore;
import cn.ac.fage.accessmesh.common.model.R;
import cn.ac.fage.accessmesh.gateway.cache.GatewayCacheCatalog;
import cn.ac.fage.accessmesh.gateway.cache.InvalidationMarker;
import cn.ac.fage.accessmesh.gateway.cache.InterfaceSnapshotCacheInvalidator;
import cn.ac.fage.accessmesh.gateway.cache.InterfaceSnapshotCacheKeys;
import cn.ac.fage.accessmesh.gateway.cache.InterfaceSnapshotLoadRegistry;
import cn.ac.fage.accessmesh.gateway.config.GatewayProperties;
import cn.ac.fage.accessmesh.gateway.service.PermissionClient;
import cn.ac.fage.accessmesh.perm.common.dto.resp.AdmissionRequirement;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionSnapshotResp;
import tools.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * PermissionFilter 组合路径回归测试（T-PERM-008 / T-ACCESS-008 / T-ACCESS-059 操作准入链）
 * <p>
 * 覆盖高风险组合路径：回源写缓存+unmark、token失效丢弃、重试一次、
 * 二次失效fail-closed、缓存命中但marker标记→驱逐+回源、
 * 5秒全链路硬截止（超时不写缓存+503、重试共享截止不重新计时）。
 * </p>
 */
class PermissionFilterTest {

    private static final Long TENANT_ID = 1L;
    private static final Long USER_ID = 10L;
    private static final String SUBJECT_TYPE_CODE = "USER";
    private static final String SERVICE_CODE = "example-service";

    private PermissionClient permissionClient;
    private CacheService cacheService;
    private InvalidationMarker marker;
    private InterfaceSnapshotLoadRegistry loadRegistry;
    private InterfaceSnapshotCacheInvalidator invalidator;
    private GatewayProperties gatewayProperties;
    private ObjectMapper objectMapper;
    private PermissionFilter filter;

    private GatewayFilterChain chain;

    @BeforeEach
    void setUp() {
        permissionClient = mock(PermissionClient.class);
        marker = new InvalidationMarker();
        loadRegistry = new InterfaceSnapshotLoadRegistry();
        objectMapper = JsonMapper.builder().configureForJackson2().build();
        cacheService = new DefaultCacheService(null,
            new CaffeineLocalCacheStore(objectMapper, null, new CacheProperties()),
            new CacheProperties());
        invalidator = new InterfaceSnapshotCacheInvalidator(cacheService, marker, loadRegistry,
            new cn.ac.fage.accessmesh.common.cache.CacheProperties());

        gatewayProperties = new GatewayProperties();
        gatewayProperties.getPermission().setSnapshotLoadDeadline(Duration.ofSeconds(5));

        filter = new PermissionFilter(permissionClient, utcMatcher(), cacheService, marker, loadRegistry,
            invalidator, gatewayProperties, objectMapper, new SimpleMeterRegistry());

        chain = mock(GatewayFilterChain.class);
        when(chain.filter(any())).thenReturn(Mono.empty());
    }

    /**
     * 构建测试用 exchange（使用 mock response 避免 ReadOnlyHttpHeaders 问题）。
     */
    private ServerWebExchange buildExchange() {
        Route route = Route.async()
            .id("example-service-route")
            .uri(URI.create("lb://example-service"))
            .metadata("serviceCode", SERVICE_CODE)
            .predicate(exchange -> true)
            .build();

        MockServerHttpRequest request = MockServerHttpRequest
            .method(HttpMethod.GET, URI.create("/api/test"))
            .build();

        return routedExchange(request, route, TENANT_ID, USER_ID, SUBJECT_TYPE_CODE);
    }

    private String cacheKey() {
        return InterfaceSnapshotCacheKeys.build(SUBJECT_TYPE_CODE, USER_ID, SERVICE_CODE);
    }

    private InterfaceAdmissionSnapshotResp cachedSnapshot() {
        return cacheService.get(GatewayCacheCatalog.INTERFACE_ADMISSION_SNAPSHOT, TENANT_ID, cacheKey());
    }

    /**
     * 生成 ALLOW 快照（T-ACCESS-059）：请求路由 GET /api/test 命中唯一要求 EXAMPLE:VIEW，
     * 候选含一条无条件 ALL 主授权分支 → 匹配器 MAY_ENTER 放行。
     */
    private InterfaceAdmissionSnapshotResp allowSnapshot() {
        AdmissionRequirement requirement = new AdmissionRequirement("EXAMPLE", "VIEW");
        java.time.LocalDateTime now = java.time.LocalDateTime.now();
        return new InterfaceAdmissionSnapshotResp(
            InterfaceAdmissionSnapshotResp.CURRENT_SCHEMA_VERSION, TENANT_ID,
            new InterfaceAdmissionSnapshotResp.Subject(SUBJECT_TYPE_CODE, String.valueOf(USER_ID)),
            SERVICE_CODE, now, now.plusSeconds(60), 0L,
            List.of(new InterfaceAdmissionSnapshotResp.RouteEntry("GET", "/api/test", requirement)),
            List.of(new InterfaceAdmissionSnapshotResp.OperationCandidateEntry(
                "EXAMPLE", "VIEW", null, true, "ALL", InterfaceAdmissionSnapshotResp.OperationCandidateEntry.CONDITION_UNCONDITIONAL, null)),
            "OPERATION_ADMISSION", true, "UTC");
    }

    /**
     * 准入拒绝（403）的证据记网关本地结构化 WARN（T-ACCESS-164）：不再同步调用下游写审计，
     * 日志行与响应体 requestId 同值，字段逐一可检索。
     */
    @Test
    void deniedRequestIsLoggedLocallyWithoutCallingDownstreamAndReturns403() throws InterruptedException {
        var now = java.time.LocalDateTime.now();
        var denied = new InterfaceAdmissionSnapshotResp(InterfaceAdmissionSnapshotResp.CURRENT_SCHEMA_VERSION,
            TENANT_ID, new InterfaceAdmissionSnapshotResp.Subject(SUBJECT_TYPE_CODE, USER_ID.toString()),
            SERVICE_CODE, now, now.plusSeconds(60), 0L, List.of(), List.of(), "OPERATION_ADMISSION", true, "UTC");
        cacheService.put(GatewayCacheCatalog.INTERFACE_ADMISSION_SNAPSHOT, TENANT_ID, cacheKey(), denied);
        var exchange = buildExchange();
        exchange.getAttributes().put("requestId", "t085-denied");
        var logger = (org.apache.logging.log4j.core.Logger) org.apache.logging.log4j.LogManager.getLogger(PermissionFilter.class);
        var appender = new LineAppender();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(org.apache.logging.log4j.Level.WARN);
        try {
            assertThat(awaitCapturedStatus(exchange, 5)).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(appender.lines).singleElement().asString().isEqualTo(
                "GATEWAY_DENY requestId=t085-denied, tenantId=1, userId=10, serviceCode=example-service, "
                    + "method=GET, path=/api/test, reason=无接口访问权限, clientIp=null");
        } finally {
            logger.removeAppender(appender);
            logger.setLevel(null);
            appender.stop();
        }
        verifyNoInteractions(permissionClient);
        org.mockito.Mockito.verify(chain, org.mockito.Mockito.never()).filter(any());
    }

    @Test
    void authenticatedOnlyPath_allowsAuthenticatedUserWithoutFetchingSnapshot_butDeniesUnauthenticated()
        throws InterruptedException {
        Route route = Route.async()
            .id("access-service")
            .uri(URI.create("lb://access-service"))
            .metadata("serviceCode", "access-service")
            .predicate(exchange -> true)
            .build();
        MockServerHttpRequest request = MockServerHttpRequest
            .method(HttpMethod.POST, URI.create("/api/access/permission-condition/check-expression"))
            .build();

        // 已登录租户主体：无需拉取快照或持有 CONDITION:VIEW，直接放行下游
        ServerWebExchange authenticated = routedExchange(request, route, TENANT_ID, USER_ID, SUBJECT_TYPE_CODE);
        assertThat(awaitFilterCompletion(authenticated, 5)).isTrue();
        verifyNoInteractions(permissionClient);
        org.mockito.Mockito.verify(chain).filter(authenticated);

        // 未携带主体登录属性（绕过 AuthTokenFilter 时）：仍拒绝放行
        ServerWebExchange unauthenticated = routedExchange(request, route, null, null, null);
        assertThat(awaitCapturedStatus(unauthenticated, 5)).isEqualTo(HttpStatus.FORBIDDEN);
        verifyNoInteractions(permissionClient);
    }

    /** 最小日志行收集 appender（log4j-core 主 jar 无 ListAppender，测试内自实现）。 */
    private static final class LineAppender extends org.apache.logging.log4j.core.appender.AbstractAppender {
        private final java.util.List<String> lines = new java.util.ArrayList<>();

        LineAppender() {
            super("gateway-deny-capture", null, null, true, org.apache.logging.log4j.core.config.Property.EMPTY_ARRAY);
        }

        @Override
        public void append(org.apache.logging.log4j.core.LogEvent event) {
            lines.add(event.getMessage().getFormattedMessage());
        }
    }

    private R<InterfaceAdmissionSnapshotResp> successResult(InterfaceAdmissionSnapshotResp snapshot) {
        return R.ok(snapshot);
    }

    /**
     * 订阅 filter Mono 并等待完成（最多 timeout 秒），返回是否成功完成（无异常）。
     */
    private boolean awaitFilterCompletion(ServerWebExchange exchange, long timeoutSeconds) throws InterruptedException {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicBoolean success = new AtomicBoolean(false);
        AtomicReference<Throwable> capturedError = new AtomicReference<>();
        filter.filter(exchange, chain)
            .subscribe(
                __ -> {},
                e -> { capturedError.set(e); success.set(false); latch.countDown(); },
                () -> { success.set(true); latch.countDown(); }
            );
        latch.await(timeoutSeconds, TimeUnit.SECONDS);
        if (!success.get() && capturedError.get() != null) {
            throw new AssertionError("Filter Mono errored: " + capturedError.get(), capturedError.get());
        }
        return success.get();
    }

    private HttpStatus awaitCapturedStatus(ServerWebExchange exchange, long timeoutSeconds)
        throws InterruptedException {
        AtomicReference<HttpStatus> capturedStatus = new AtomicReference<>();
        when(exchange.getResponse().setStatusCode(any())).thenAnswer(inv -> {
            capturedStatus.set(inv.getArgument(0));
            return true;
        });
        CountDownLatch latch = new CountDownLatch(1);
        filter.filter(exchange, chain).subscribe(__ -> {}, __ -> latch.countDown(), () -> latch.countDown());
        latch.await(timeoutSeconds, TimeUnit.SECONDS);
        return capturedStatus.get();
    }

    // ─── 路径 1：回源成功 → 写缓存 + unmark + track ───

    @Nested
    class LoadSuccessWritesCache {

        @Test
        void shouldWriteCacheAndUnmark_whenLoadSucceedsAndTokenCurrent()
            throws InterruptedException {
            String key = cacheKey();
            InterfaceAdmissionSnapshotResp snapshot = allowSnapshot();

            when(permissionClient.interfaceAdmissionSnapshot(anyString(), anyLong(), anyString(), anyLong()))
                .thenReturn(Mono.just(successResult(snapshot)));

            ServerWebExchange exchange = buildExchange();
            boolean completed = awaitFilterCompletion(exchange, 5);

            assertThat(completed).isTrue();
            // 快照缓存写入
            assertThat(cachedSnapshot()).isNotNull();
            // marker 已 unmark
            assertThat(marker.contains(TENANT_ID + ":" + key)).isFalse();
        }
    }

    // ─── 路径 2：Token 失效 → 丢弃结果（StaleLoadDiscardedException → 503） ───

    @Nested
    class TokenInvalidatedDiscardsResult {

        @Test
        void shouldReturn503_whenTokenInvalidatedMidFlight() throws InterruptedException {
            String key = cacheKey();
            InterfaceAdmissionSnapshotResp snapshot = allowSnapshot();

            // 在 permissionClient 回调中标记 key，确保在 beginLoad 之后、commitIfCurrent 之前
            when(permissionClient.interfaceAdmissionSnapshot(anyString(), anyLong(), anyString(), anyLong()))
                .thenAnswer(invocation -> {
                    marker.mark(TENANT_ID + ":" + key);
                    return Mono.just(successResult(snapshot));
                });

            ServerWebExchange exchange = buildExchange();
            HttpStatus status = awaitCapturedStatus(exchange, 5);

            // 期望 503（固定 fail-closed）
            assertThat(status).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            // 快照缓存不应被写入
            assertThat(cachedSnapshot()).isNull();
        }
    }

    // ─── 路径 3：首次 token 失效 → 重试 → 新 token → 成功 ───

    @Nested
    class RetryOnStaleToken {

        @Test
        void shouldRetryAndSucceed_whenFirstTokenStaleButSecondSucceeds() throws InterruptedException {
            String key = cacheKey();
            InterfaceAdmissionSnapshotResp snapshot = allowSnapshot();

            AtomicInteger callCount = new AtomicInteger();
            when(permissionClient.interfaceAdmissionSnapshot(anyString(), anyLong(), anyString(), anyLong()))
                .thenAnswer(invocation -> {
                    int call = callCount.incrementAndGet();
                    if (call == 1) {
                        marker.mark(TENANT_ID + ":" + key);
                        return Mono.just(successResult(snapshot));
                    }
                    return Mono.just(successResult(snapshot));
                });

            ServerWebExchange exchange = buildExchange();
            boolean completed = awaitFilterCompletion(exchange, 5);

            assertThat(completed).isTrue();
            assertThat(cachedSnapshot()).isNotNull();
            assertThat(callCount).hasValue(2);
        }
    }

    // ─── 路径 4：二次失效 → fail-closed 503 ───

    @Nested
    class DoubleStaleTokenFailsClose {

        @Test
        void shouldReturn503_whenBothRetriesHaveStaleToken() throws InterruptedException {
            String key = cacheKey();
            InterfaceAdmissionSnapshotResp snapshot = allowSnapshot();

            AtomicInteger callCount = new AtomicInteger();
            when(permissionClient.interfaceAdmissionSnapshot(anyString(), anyLong(), anyString(), anyLong()))
                .thenAnswer(invocation -> {
                    marker.mark(TENANT_ID + ":" + key);
                    callCount.incrementAndGet();
                    return Mono.just(successResult(snapshot));
                });

            ServerWebExchange exchange = buildExchange();

            HttpStatus status = awaitCapturedStatus(exchange, 5);

            assertThat(status).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(callCount).hasValue(2);
        }
    }

    // ─── 路径 5：缓存命中但 marker.contains → 驱逐缓存 → 回源 ───

    @Nested
    class CacheHitButMarkedInvalid {

        @Test
        void shouldEvictCacheAndReload_whenCachedButMarkedInvalid() throws InterruptedException {
            String key = cacheKey();
            InterfaceAdmissionSnapshotResp oldSnapshot = allowSnapshot();
            InterfaceAdmissionSnapshotResp newSnapshot = allowSnapshot();

            // 预填快照缓存 + 标记失效
            cacheService.put(GatewayCacheCatalog.INTERFACE_ADMISSION_SNAPSHOT, TENANT_ID, key, oldSnapshot);
            marker.mark(TENANT_ID + ":" + key);

            when(permissionClient.interfaceAdmissionSnapshot(anyString(), anyLong(), anyString(), anyLong()))
                .thenReturn(Mono.just(successResult(newSnapshot)));

            ServerWebExchange exchange = buildExchange();
            boolean completed = awaitFilterCompletion(exchange, 5);

            assertThat(completed).isTrue();
            // 旧缓存条目应被驱逐，新的回源结果写入
            assertThat(cachedSnapshot()).isNotNull();
        }
    }

    // ─── T-ACCESS-059：缓存内快照过期 → 按未命中回源重载（不硬 503） ───

    @Nested
    class ExpiredCachedSnapshotReloads {

        @Test
        void shouldReloadInsteadOfConfigFault_whenCachedSnapshotExpired() throws InterruptedException {
            String key = cacheKey();
            // 预填已过期快照（expiresAt 在过去；缓存 TTL 未到——起点差=回源延迟的真实窗口形态）
            java.time.LocalDateTime past = java.time.LocalDateTime.now().minusSeconds(60);
            InterfaceAdmissionSnapshotResp expired = new InterfaceAdmissionSnapshotResp(
                InterfaceAdmissionSnapshotResp.CURRENT_SCHEMA_VERSION, TENANT_ID,
                new InterfaceAdmissionSnapshotResp.Subject(SUBJECT_TYPE_CODE, String.valueOf(USER_ID)),
                SERVICE_CODE, past.minusSeconds(60), past, 0L, List.of(), List.of(),
                "OPERATION_ADMISSION", true, "UTC");
            cacheService.put(GatewayCacheCatalog.INTERFACE_ADMISSION_SNAPSHOT, TENANT_ID, key, expired);

            when(permissionClient.interfaceAdmissionSnapshot(anyString(), anyLong(), anyString(), anyLong()))
                .thenReturn(Mono.just(successResult(allowSnapshot())));

            ServerWebExchange exchange = buildExchange();
            HttpStatus status = awaitCapturedStatus(exchange, 5);

            // 回归锁（旧实现下失败）：过期缓存曾被直接判 CONFIG_FAULT 写 503；
            // 正确行为=按未命中回源重载 → 新快照 ALLOW 放行（未写任何错误状态）
            assertThat(status)
                .as("过期缓存必须按 miss 重载放行，不得写 503/403").isNull();
            assertThat(cachedSnapshot()).isNotNull()
                .extracting(InterfaceAdmissionSnapshotResp::expiresAt)
                .isNotNull();
        }
    }

    // ─── T-ACCESS-008：5 秒全链路硬截止 ───

    @Nested
    class SnapshotLoadDeadline {

        @Test
        void shouldReturn503AndSkipCache_whenLoadExceedsDeadline() throws InterruptedException {
            // 截止 200ms，回源延迟 1s → 超时
            gatewayProperties.getPermission().setSnapshotLoadDeadline(Duration.ofMillis(200));
            filter = new PermissionFilter(permissionClient, utcMatcher(), cacheService, marker, loadRegistry,
                invalidator, gatewayProperties, objectMapper, new SimpleMeterRegistry());

            when(permissionClient.interfaceAdmissionSnapshot(anyString(), anyLong(), anyString(), anyLong()))
                .thenReturn(Mono.just(successResult(allowSnapshot()))
                    .delayElement(Duration.ofSeconds(1)));

            ServerWebExchange exchange = buildExchange();
            HttpStatus status = awaitCapturedStatus(exchange, 5);

            assertThat(status).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            // 超时的结果不得写入 Gateway 缓存
            assertThat(cachedSnapshot()).isNull();
        }

        @Test
        void shouldShareDeadlineAcrossRetry_notResetByRetry() throws InterruptedException {
            // 截止 400ms；第一次回源 token 失效（立即返回触发重试），重试回源延迟 1s →
            // 重试沿用首次截止（累计已超时），不得重新计时
            gatewayProperties.getPermission().setSnapshotLoadDeadline(Duration.ofMillis(400));
            filter = new PermissionFilter(permissionClient, utcMatcher(), cacheService, marker, loadRegistry,
                invalidator, gatewayProperties, objectMapper, new SimpleMeterRegistry());

            String key = cacheKey();
            InterfaceAdmissionSnapshotResp snapshot = allowSnapshot();
            AtomicInteger callCount = new AtomicInteger();
            when(permissionClient.interfaceAdmissionSnapshot(anyString(), anyLong(), anyString(), anyLong()))
                .thenAnswer(invocation -> {
                    if (callCount.incrementAndGet() == 1) {
                        marker.mark(TENANT_ID + ":" + key);
                        return Mono.just(successResult(snapshot));
                    }
                    return Mono.just(successResult(snapshot))
                        .delayElement(Duration.ofSeconds(1));
                });

            ServerWebExchange exchange = buildExchange();
            HttpStatus status = awaitCapturedStatus(exchange, 5);

            assertThat(status).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            // 超时不写缓存
            assertThat(cachedSnapshot()).isNull();
            // 确实发生了重试（共享同一截止时刻传递）
            assertThat(callCount).hasValue(2);
        }

        @Test
        void shouldCompleteWithinDeadline_whenLoadFast() throws InterruptedException {
            when(permissionClient.interfaceAdmissionSnapshot(anyString(), anyLong(), anyString(), anyLong()))
                .thenReturn(Mono.just(successResult(allowSnapshot())));

            ServerWebExchange exchange = buildExchange();
            boolean completed = awaitFilterCompletion(exchange, 5);

            assertThat(completed).isTrue();
            assertThat(cachedSnapshot()).isNotNull();
        }
    }

    // ─── T-ACCESS-060 N23：负缓存形态（空快照可缓存 / 错误信封不缓存） ───

    @Nested
    class NegativeCacheForms {

        @Test
        void emptySnapshotShouldBeCachedAndServedAsDenyWithoutRefetch() throws InterruptedException {
            // 空快照（停用/未登记服务 routes=[]）＝唯一可缓存负形态（059 拍板）：首次回源后
            // TTL 内后续请求命中缓存不再回源，本地无注册匹配 DENY→403——防停用服务
            // 全量流量逐请求回源风暴
            java.time.LocalDateTime now = java.time.LocalDateTime.now();
            InterfaceAdmissionSnapshotResp empty = new InterfaceAdmissionSnapshotResp(
                InterfaceAdmissionSnapshotResp.CURRENT_SCHEMA_VERSION, TENANT_ID,
                new InterfaceAdmissionSnapshotResp.Subject(SUBJECT_TYPE_CODE, String.valueOf(USER_ID)),
                SERVICE_CODE, now, now.plusSeconds(60), 3L,
                List.of(), List.of(), "OPERATION_ADMISSION", true, "UTC");

            AtomicInteger fetches = new AtomicInteger();
            when(permissionClient.interfaceAdmissionSnapshot(anyString(), anyLong(), anyString(), anyLong()))
                .thenAnswer(inv -> {
                    fetches.incrementAndGet();
                    return Mono.just(successResult(empty));
                });

            ServerWebExchange first = buildExchange();
            assertThat(awaitCapturedStatus(first, 5)).isEqualTo(HttpStatus.FORBIDDEN);

            ServerWebExchange second = buildExchange();
            assertThat(awaitCapturedStatus(second, 5)).isEqualTo(HttpStatus.FORBIDDEN);

            assertThat(fetches).hasValue(1);          // 第二次命中缓存，未回源
            assertThat(cachedSnapshot()).isNotNull(); // 空快照已入缓存（负形态载体）
        }

        @Test
        void errorEnvelopeShouldNotBeCachedAndEveryRequestRefetches() throws InterruptedException {
            // 错误信封（data=null，如 LEGACY 模式 20071）不缓存（N23 拍板：维持现状）：
            // 部署错位窗口内每请求回源一次并 503 fail-closed——持续 503 即哨兵，不加负缓存缓解
            AtomicInteger fetches = new AtomicInteger();
            when(permissionClient.interfaceAdmissionSnapshot(anyString(), anyLong(), anyString(), anyLong()))
                .thenAnswer(inv -> {
                    fetches.incrementAndGet();
                    return Mono.just(R.ok(null));
                });

            for (int i = 0; i < 2; i++) {
                ServerWebExchange exchange = buildExchange();
                assertThat(awaitCapturedStatus(exchange, 5)).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            }

            assertThat(fetches).hasValue(2);   // 每请求各回源一次（无错误负缓存）
            assertThat(cachedSnapshot()).isNull(); // 错误结果未写缓存
        }
    }

    // ─── T-ACCESS-176：可下发条件在网关本地求值（显式条件身份协议） ───

    @Nested
    class LocalConditionEvaluation {

        private ServerWebExchange exchangeFrom(String clientIp) {
            Route route = Route.async()
                .id("example-service-route")
                .uri(URI.create("lb://example-service"))
                .metadata("serviceCode", SERVICE_CODE)
                .predicate(exchange -> true)
                .build();
            org.springframework.mock.http.server.reactive.MockServerHttpRequest.BaseBuilder<?> request =
                MockServerHttpRequest.method(HttpMethod.GET, URI.create("/api/test"));
            if (clientIp != null) {
                request = request.remoteAddress(new java.net.InetSocketAddress(clientIp, 40000));
            }
            return routedExchange(request.build(), route, TENANT_ID, USER_ID, SUBJECT_TYPE_CODE);
        }

        /** 缓存一份当前协议快照：GET /api/test 要求 EXAMPLE:VIEW，候选只有给定的一条条件分支。 */
        private void cacheCandidate(String conditionKind, Long conditionId, String expression) {
            java.time.LocalDateTime now = java.time.LocalDateTime.now();
            InterfaceAdmissionSnapshotResp.OperationCandidateEntry candidate =
                new InterfaceAdmissionSnapshotResp.OperationCandidateEntry(
                    "EXAMPLE", "VIEW", conditionId, expression != null, "INSTANCE", conditionKind,
                    expression);
            InterfaceAdmissionSnapshotResp snapshot = new InterfaceAdmissionSnapshotResp(
                InterfaceAdmissionSnapshotResp.CURRENT_SCHEMA_VERSION, TENANT_ID,
                new InterfaceAdmissionSnapshotResp.Subject(SUBJECT_TYPE_CODE, String.valueOf(USER_ID)),
                SERVICE_CODE, now, now.plusSeconds(60), 0L,
                List.of(new InterfaceAdmissionSnapshotResp.RouteEntry("GET", "/api/test",
                    new AdmissionRequirement("EXAMPLE", "VIEW"))),
                List.of(candidate),
                "OPERATION_ADMISSION", true, "UTC");
            cacheService.put(GatewayCacheCatalog.INTERFACE_ADMISSION_SNAPSHOT, TENANT_ID, cacheKey(), snapshot);
        }

        @Test
        void pushableConditionPassing_locallyAllows_withoutOnlineAdmission() throws InterruptedException {
            cacheCandidate(InterfaceAdmissionSnapshotResp.OperationCandidateEntry.CONDITION_MANAGED, 5L,
                "cidrMatch(request.ip, ['10.0.0.0/8'])");

            ServerWebExchange exchange = exchangeFrom("10.1.2.3");
            assertThat(awaitFilterCompletion(exchange, 5)).isTrue();

            org.mockito.Mockito.verify(chain).filter(exchange);
            verifyNoInteractions(permissionClient);
        }

        @Test
        void pushableConditionFailing_locallyDenies_withoutOnlineAdmission() throws InterruptedException {
            cacheCandidate(InterfaceAdmissionSnapshotResp.OperationCandidateEntry.CONDITION_MANAGED, 5L,
                "cidrMatch(request.ip, ['10.0.0.0/8'])");

            ServerWebExchange exchange = exchangeFrom("192.168.1.1");
            assertThat(awaitCapturedStatus(exchange, 5)).isEqualTo(HttpStatus.FORBIDDEN);

            org.mockito.Mockito.verify(chain, org.mockito.Mockito.never()).filter(org.mockito.ArgumentMatchers.any());
            verifyNoInteractions(permissionClient);
        }

        @Test
        void inlineConditionWithNullConditionId_isNotTakenAsUnconditional() throws InterruptedException {
            // 回归锁：内联条件的 conditionId 为空，条件不满足时不得被当成无条件分支放行
            cacheCandidate(InterfaceAdmissionSnapshotResp.OperationCandidateEntry.CONDITION_INLINE, null,
                "cidrMatch(request.ip, ['10.0.0.0/8'])");

            ServerWebExchange exchange = exchangeFrom("192.168.1.1");
            assertThat(awaitCapturedStatus(exchange, 5)).isEqualTo(HttpStatus.FORBIDDEN);
            org.mockito.Mockito.verify(chain, org.mockito.Mockito.never()).filter(org.mockito.ArgumentMatchers.any());
            verifyNoInteractions(permissionClient);
        }

        @Test
        void nonPushableCondition_fallsBackToOnlineAdmission() throws InterruptedException {
            cacheCandidate(InterfaceAdmissionSnapshotResp.OperationCandidateEntry.CONDITION_INLINE, null, null);
            AdmissionRequirement requirement = new AdmissionRequirement("EXAMPLE", "VIEW");
            when(permissionClient.interfaceAdmission(anyString(), anyLong(), anyString(), anyString(),
                    anyString(), org.mockito.ArgumentMatchers.isNull(), anyLong()))
                .thenReturn(Mono.just(R.ok(
                    cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionResp.mayEnter(requirement))));

            ServerWebExchange exchange = exchangeFrom(null);
            assertThat(awaitFilterCompletion(exchange, 5)).isTrue();

            org.mockito.Mockito.verify(permissionClient).interfaceAdmission("USER", USER_ID, SERVICE_CODE, "GET",
                "/api/test", null, TENANT_ID);
            org.mockito.Mockito.verify(chain).filter(exchange);
        }

        @Test
        void unknownConditionKind_isConfigFault503_withoutOnlineAdmission() throws InterruptedException {
            cacheCandidate("WHATEVER", null, null);

            ServerWebExchange exchange = exchangeFrom(null);
            assertThat(awaitCapturedStatus(exchange, 5)).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);

            org.mockito.Mockito.verify(permissionClient, org.mockito.Mockito.never())
                .interfaceAdmission(anyString(), anyLong(), anyString(), anyString(), anyString(), any(), anyLong());
            org.mockito.Mockito.verify(chain, org.mockito.Mockito.never()).filter(org.mockito.ArgumentMatchers.any());
        }
    }
}
