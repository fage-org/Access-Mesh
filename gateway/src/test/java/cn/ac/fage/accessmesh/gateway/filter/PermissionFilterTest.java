package cn.ac.fage.accessmesh.gateway.filter;

import cn.ac.fage.accessmesh.common.model.R;
import cn.ac.fage.accessmesh.gateway.cache.AdmissionRoutesSnapshot;
import cn.ac.fage.accessmesh.gateway.cache.GatewayCacheCatalog;
import cn.ac.fage.accessmesh.gateway.cache.InterfaceSnapshotCacheKeys.MarkerKey;
import cn.ac.fage.accessmesh.gateway.support.PermissionFilterTestSupport.Fixture;
import cn.ac.fage.accessmesh.perm.common.dto.resp.AdmissionRequirement;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp.OperationCandidateEntry;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionRoutesResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionRoutesResp.RouteEntry;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionResp;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp.OperationCandidateEntry.CONDITION_INLINE;
import static cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp.OperationCandidateEntry.CONDITION_MANAGED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * PermissionFilter 组合路径回归测试（T-PERM-008 / T-ACCESS-008 / T-ACCESS-059 / T-ACCESS-181 两层准入链）
 * <p>
 * 覆盖高风险组合路径：两层各自回源写缓存与清除失效位、路由表按服务共享、token 失效丢弃、重试一次、
 * 二次失效 fail-closed、缓存命中但被标记→驱逐+回源、5 秒全链路硬截止（两层共享、超时不写缓存、
 * 在途上游随截止取消）、负缓存形态、本地条件求值，以及路径写法变体下的路由匹配。
 * </p>
 */
class PermissionFilterTest {

    /** 出问题的那一层（两层行为对称，用同一个参数化覆盖）。 */
    enum Layer {
        ROUTES, CANDIDATES
    }

    private Fixture fx;

    @BeforeEach
    void setUp() {
        fx = new Fixture();
    }

    private PermissionFilter filter() {
        return fx.filter(Duration.ofSeconds(5));
    }

    /** 两层远端都返回默认快照（路由 GET /api/test → EXAMPLE:VIEW；候选为给定分支）。 */
    private void stubRemoteLayers(OperationCandidateEntry... entries) {
        when(fx.permissionClient.interfaceAdmissionRoutes(anyString(), anyLong()))
            .thenReturn(Mono.just(R.ok(fx.defaultRoutes())));
        stubRemoteCandidates(entries);
    }

    private void stubRemoteCandidates(OperationCandidateEntry... entries) {
        when(fx.permissionClient.interfaceAdmissionCandidates(anyString(), anyLong(), anyString(), anyLong()))
            .thenReturn(Mono.just(R.ok(fx.candidatesResp(entries))));
    }

    private MarkerKey key(Layer layer) {
        return layer == Layer.ROUTES ? fx.routesKey() : fx.candidatesKey();
    }

    private void mark(Layer layer) {
        fx.marker.mark(key(layer));
    }

    /** 预置一层已过期的缓存（缓存 TTL 未到——起点差＝回源延迟的真实窗口形态）。 */
    private void cacheExpired(Layer layer) {
        LocalDateTime past = LocalDateTime.now().minusSeconds(60);
        if (layer == Layer.ROUTES) {
            fx.cacheService.put(GatewayCacheCatalog.INTERFACE_ADMISSION_ROUTES, Fixture.TENANT_ID,
                Fixture.SERVICE_CODE, AdmissionRoutesSnapshot.compile(new InterfaceAdmissionRoutesResp(
                    InterfaceAdmissionRoutesResp.CURRENT_SCHEMA_VERSION, Fixture.TENANT_ID, Fixture.SERVICE_CODE,
                    past.minusSeconds(60), past, 0L, List.of(new RouteEntry("GET", "/api/test", Fixture.EXAMPLE_VIEW)),
                    "OPERATION_ADMISSION")));
        } else {
            fx.cacheService.put(GatewayCacheCatalog.INTERFACE_ADMISSION_CANDIDATES, Fixture.TENANT_ID,
                fx.candidatesKey().identifier(), new InterfaceAdmissionCandidatesResp(
                    InterfaceAdmissionCandidatesResp.CURRENT_SCHEMA_VERSION, Fixture.TENANT_ID,
                    new InterfaceAdmissionCandidatesResp.Subject(Fixture.SUBJECT_TYPE_CODE, "10"), Fixture.SERVICE_CODE,
                    past.minusSeconds(60), past, List.of(), "OPERATION_ADMISSION", true, "UTC"));
        }
    }

    private Object cached(Layer layer) {
        return layer == Layer.ROUTES ? fx.cachedRoutes() : fx.cachedCandidates();
    }

    private void assertCached(Layer layer, boolean expected) {
        assertThat(cached(layer) != null).as("%s 层缓存%s", layer, expected ? "应存在" : "不应存在").isEqualTo(expected);
    }

    /** 缓存一份两层：路由表取给定条目，候选只有给定的一条条件分支（EXAMPLE:VIEW）。 */
    private void cacheLayersWithRoutes(List<RouteEntry> routes, OperationCandidateEntry... entries) {
        fx.cacheService.put(GatewayCacheCatalog.INTERFACE_ADMISSION_ROUTES, Fixture.TENANT_ID, Fixture.SERVICE_CODE,
            AdmissionRoutesSnapshot.compile(fx.routesResp(routes.toArray(RouteEntry[]::new))));
        fx.cacheService.put(GatewayCacheCatalog.INTERFACE_ADMISSION_CANDIDATES, Fixture.TENANT_ID,
            fx.candidatesKey().identifier(), fx.candidatesResp(entries));
    }

    private OperationCandidateEntry candidate(String conditionKind, Long conditionId, String expression) {
        return new OperationCandidateEntry("EXAMPLE", "VIEW", conditionId, expression != null, "INSTANCE",
            conditionKind, expression);
    }

    /**
     * 准入拒绝（403）的证据记网关本地结构化 WARN（T-ACCESS-164）：不再同步调用下游写审计，
     * 日志行与响应体 requestId 同值，字段逐一可检索。
     */
    @Test
    void deniedRequestIsLoggedLocallyWithoutCallingDownstreamAndReturns403() {
        fx.cacheLayers();
        ServerWebExchange exchange = fx.exchange("/api/test");
        exchange.getAttributes().put("requestId", "t085-denied");
        Logger logger = (Logger) org.apache.logging.log4j.LogManager.getLogger(PermissionFilter.class);
        LineAppender appender = new LineAppender();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(org.apache.logging.log4j.Level.WARN);
        try {
            assertThat(fx.statusAfter(filter(), exchange)).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(appender.lines).singleElement().asString().isEqualTo(
                "GATEWAY_DENY requestId=t085-denied, tenantId=1, userId=10, serviceCode=example-service, "
                    + "method=GET, path=/api/test, reason=无接口访问权限, clientIp=null");
        } finally {
            logger.removeAppender(appender);
            logger.setLevel(null);
            appender.stop();
        }
        verifyNoInteractions(fx.permissionClient);
        verify(fx.chain, never()).filter(any());
    }

    @ParameterizedTest(name = "authenticated-only 路径写法：{0}")
    @ValueSource(strings = {"/api/access/permission-condition/check-expression",
        "/api/access/permission-condition/check-expression;x=1", "/api/access/permission-condition/check-expression/"})
    void authenticatedOnlyPath_allowsAuthenticatedUserWithoutFetchingSnapshots_butDeniesUnauthenticated(String path) {
        PermissionFilter filter = filter();

        // 已登录租户主体：无需拉取快照或持有 CONDITION:VIEW，直接放行下游（清单按规范化路径匹配）
        ServerWebExchange authenticated = fx.exchange(path, Fixture.TENANT_ID, Fixture.USER_ID, "access-service");
        assertThat(fx.statusAfter(filter, authenticated)).as(path).isNull();
        verifyNoInteractions(fx.permissionClient);
        verify(fx.chain).filter(authenticated);

        // 未携带主体登录属性（绕过 AuthTokenFilter 时）：仍拒绝放行
        ServerWebExchange unauthenticated = fx.exchange(path, null, null, "access-service");
        assertThat(fx.statusAfter(filter, unauthenticated)).isEqualTo(HttpStatus.FORBIDDEN);
        verifyNoInteractions(fx.permissionClient);
    }

    /** 最小日志行收集 appender（log4j-core 主 jar 无 ListAppender，测试内自实现）。 */
    private static final class LineAppender extends AbstractAppender {
        private final List<String> lines = new java.util.ArrayList<>();

        LineAppender() {
            super("gateway-deny-capture", null, null, true, org.apache.logging.log4j.core.config.Property.EMPTY_ARRAY);
        }

        @Override
        public void append(org.apache.logging.log4j.core.LogEvent event) {
            lines.add(event.getMessage().getFormattedMessage());
        }
    }

    // ─── 路径 1：回源成功 → 两层各自写缓存 + 清除失效位 ───

    @Nested
    class LoadSuccessWritesCache {

        @Test
        void shouldWriteBothLayersAndClearMarks_whenLoadSucceedsAndTokensAreCurrent() {
            stubRemoteLayers(fx.unconditional("VIEW"));

            assertThat(fx.statusAfter(filter(), fx.exchange("/api/test"))).as("放行，不写错误状态").isNull();

            assertCached(Layer.ROUTES, true);
            assertCached(Layer.CANDIDATES, true);
            assertThat(fx.marker.contains(fx.routesKey())).isFalse();
            assertThat(fx.marker.contains(fx.candidatesKey())).isFalse();
            verify(fx.permissionClient).interfaceAdmissionRoutes(Fixture.SERVICE_CODE, Fixture.TENANT_ID);
            verify(fx.permissionClient).interfaceAdmissionCandidates(Fixture.SUBJECT_TYPE_CODE, Fixture.USER_ID,
                Fixture.SERVICE_CODE, Fixture.TENANT_ID);
        }

        @Test
        void secondRequestIsServedFromBothLayersWithoutRefetching() {
            stubRemoteLayers(fx.unconditional("VIEW"));

            fx.statusAfter(filter(), fx.exchange("/api/test"));
            fx.statusAfter(filter(), fx.exchange("/api/test"));

            verify(fx.permissionClient).interfaceAdmissionRoutes(anyString(), anyLong());
            verify(fx.permissionClient).interfaceAdmissionCandidates(anyString(), anyLong(), anyString(), anyLong());
        }

        /** 路由表与主体无关：同服务的另一个用户复用已缓存的路由表，只回源自己的候选。 */
        @Test
        void routesAreSharedAcrossUsersOfTheSameService() {
            when(fx.permissionClient.interfaceAdmissionRoutes(anyString(), anyLong()))
                .thenReturn(Mono.just(R.ok(fx.defaultRoutes())));
            // 候选必须回显请求的主体：按请求里的用户标识下发
            when(fx.permissionClient.interfaceAdmissionCandidates(anyString(), anyLong(), anyString(), anyLong()))
                .thenAnswer(invocation -> Mono.just(R.ok(fx.candidatesResp(
                    String.valueOf((Long) invocation.getArgument(1)), fx.unconditional("VIEW")))));

            fx.statusAfter(filter(), fx.exchange("/api/test", Fixture.TENANT_ID, 10L, Fixture.SERVICE_CODE));
            fx.statusAfter(filter(), fx.exchange("/api/test", Fixture.TENANT_ID, 20L, Fixture.SERVICE_CODE));

            verify(fx.permissionClient).interfaceAdmissionRoutes(anyString(), anyLong());
            verify(fx.permissionClient).interfaceAdmissionCandidates("USER", 10L, Fixture.SERVICE_CODE,
                Fixture.TENANT_ID);
            verify(fx.permissionClient).interfaceAdmissionCandidates("USER", 20L, Fixture.SERVICE_CODE,
                Fixture.TENANT_ID);
            verify(fx.chain, times(2)).filter(any());
        }

        /** 两层各自去重：同服务两个用户并发首载，在途的路由表回源只有一次，候选各回源一次。 */
        @Test
        void inFlightLoadsAreDeduplicatedPerLayer() throws Exception {
            // 路由表回源挂起到两个请求都进入加载流程之后
            Sinks.One<Void> release = Sinks.one();
            AtomicInteger routesLoads = new AtomicInteger();
            AtomicInteger candidatesLoads = new AtomicInteger();
            when(fx.permissionClient.interfaceAdmissionRoutes(anyString(), anyLong())).thenReturn(Mono.defer(() -> {
                routesLoads.incrementAndGet();
                return Mono.just(R.ok(fx.defaultRoutes())).delayUntil(value -> release.asMono());
            }));
            when(fx.permissionClient.interfaceAdmissionCandidates(anyString(), anyLong(), anyString(), anyLong()))
                .thenAnswer(invocation -> {
                    candidatesLoads.incrementAndGet();
                    return Mono.just(R.ok(fx.candidatesResp(
                        String.valueOf((Long) invocation.getArgument(1)), fx.unconditional("VIEW"))));
                });
            CountDownLatch finished = new CountDownLatch(2);
            List<Throwable> errors = new CopyOnWriteArrayList<>();
            PermissionFilter filter = filter();

            filter.filter(fx.exchange("/api/test", Fixture.TENANT_ID, 10L, Fixture.SERVICE_CODE), fx.chain)
                .subscribe(__ -> { }, errors::add, finished::countDown);
            filter.filter(fx.exchange("/api/test", Fixture.TENANT_ID, 20L, Fixture.SERVICE_CODE), fx.chain)
                .subscribe(__ -> { }, errors::add, finished::countDown);

            // 两个请求都在途：路由表回源共享一次，候选按用户各一次
            assertThat(routesLoads.get()).isEqualTo(1);
            assertThat(candidatesLoads.get()).isEqualTo(2);

            release.tryEmitValue(null);

            assertThat(finished.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(errors).isEmpty();
            verify(fx.chain, times(2)).filter(any());
        }

        @ParameterizedTest
        @EnumSource(Layer.class)
        void onlyTheMissingLayerIsRefetched(Layer cachedLayer) {
            stubRemoteLayers(fx.unconditional("VIEW"));
            if (cachedLayer == Layer.ROUTES) {
                fx.cacheService.put(GatewayCacheCatalog.INTERFACE_ADMISSION_ROUTES, Fixture.TENANT_ID,
                    Fixture.SERVICE_CODE, AdmissionRoutesSnapshot.compile(fx.defaultRoutes()));
            } else {
                fx.cacheService.put(GatewayCacheCatalog.INTERFACE_ADMISSION_CANDIDATES, Fixture.TENANT_ID,
                    fx.candidatesKey().identifier(), fx.candidatesResp(fx.unconditional("VIEW")));
            }

            assertThat(fx.statusAfter(filter(), fx.exchange("/api/test"))).isNull();

            verify(fx.permissionClient, times(cachedLayer == Layer.ROUTES ? 0 : 1))
                .interfaceAdmissionRoutes(anyString(), anyLong());
            verify(fx.permissionClient, times(cachedLayer == Layer.CANDIDATES ? 0 : 1))
                .interfaceAdmissionCandidates(anyString(), anyLong(), anyString(), anyLong());
        }
    }

    // ─── 路径 2：token 失效 → 丢弃结果 ───

    @Nested
    class TokenInvalidatedDiscardsResult {

        /** 回源期间该层被标记失效（重试后再次被标记）→ 固定 fail-closed 503，该层不写缓存。 */
        @ParameterizedTest
        @EnumSource(Layer.class)
        void shouldReturn503_whenTheTokenKeepsBeingInvalidatedMidFlight(Layer layer) {
            if (layer == Layer.ROUTES) {
                when(fx.permissionClient.interfaceAdmissionRoutes(anyString(), anyLong())).thenAnswer(invocation -> {
                    mark(Layer.ROUTES);
                    return Mono.just(R.ok(fx.defaultRoutes()));
                });
                stubRemoteCandidates(fx.unconditional("VIEW"));
            } else {
                when(fx.permissionClient.interfaceAdmissionRoutes(anyString(), anyLong()))
                    .thenReturn(Mono.just(R.ok(fx.defaultRoutes())));
                when(fx.permissionClient.interfaceAdmissionCandidates(anyString(), anyLong(), anyString(), anyLong()))
                    .thenAnswer(invocation -> {
                        mark(Layer.CANDIDATES);
                        return Mono.just(R.ok(fx.candidatesResp(fx.unconditional("VIEW"))));
                    });
            }

            assertThat(fx.statusAfter(filter(), fx.exchange("/api/test"))).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertCached(layer, false);
            // 失效竞争只重试一次：重试后再次被标记即固定 fail-closed，远端恰好调用 2 次，不无限回源
            if (layer == Layer.ROUTES) {
                verify(fx.permissionClient, times(2)).interfaceAdmissionRoutes(anyString(), anyLong());
            } else {
                verify(fx.permissionClient, times(2))
                    .interfaceAdmissionCandidates(anyString(), anyLong(), anyString(), anyLong());
            }
        }
    }

    // ─── 路径 3：首次 token 失效 → 重试 → 新 token → 成功 ───

    @Nested
    class RetryOnStaleToken {

        @ParameterizedTest
        @EnumSource(Layer.class)
        void shouldRetryOnlyTheInvalidatedLayerAndSucceed(Layer layer) {
            AtomicInteger invalidatedCalls = new AtomicInteger();
            if (layer == Layer.ROUTES) {
                when(fx.permissionClient.interfaceAdmissionRoutes(anyString(), anyLong())).thenAnswer(invocation -> {
                    if (invalidatedCalls.incrementAndGet() == 1) {
                        mark(Layer.ROUTES);
                    }
                    return Mono.just(R.ok(fx.defaultRoutes()));
                });
                stubRemoteCandidates(fx.unconditional("VIEW"));
            } else {
                when(fx.permissionClient.interfaceAdmissionRoutes(anyString(), anyLong()))
                    .thenReturn(Mono.just(R.ok(fx.defaultRoutes())));
                when(fx.permissionClient.interfaceAdmissionCandidates(anyString(), anyLong(), anyString(), anyLong()))
                    .thenAnswer(invocation -> {
                        if (invalidatedCalls.incrementAndGet() == 1) {
                            mark(Layer.CANDIDATES);
                        }
                        return Mono.just(R.ok(fx.candidatesResp(fx.unconditional("VIEW"))));
                    });
            }

            assertThat(fx.statusAfter(filter(), fx.exchange("/api/test"))).isNull();

            assertCached(Layer.ROUTES, true);
            assertCached(Layer.CANDIDATES, true);
            assertThat(invalidatedCalls.get()).isEqualTo(2);
            verify(fx.permissionClient, times(layer == Layer.ROUTES ? 2 : 1))
                .interfaceAdmissionRoutes(anyString(), anyLong());
            verify(fx.permissionClient, times(layer == Layer.CANDIDATES ? 2 : 1))
                .interfaceAdmissionCandidates(anyString(), anyLong(), anyString(), anyLong());
        }
    }

    // ─── 路径 5：缓存命中但被标记失效 → 驱逐该层 → 回源 ───

    @Nested
    class CacheHitButMarkedInvalid {

        @ParameterizedTest
        @EnumSource(Layer.class)
        void shouldEvictTheMarkedLayerAndReloadIt_keepingTheOtherLayer(Layer layer) {
            fx.cacheLayers(fx.unconditional("VIEW"));
            if (layer == Layer.ROUTES) {
                // 回源的新路由表多一条路由：缓存里出现它即证明被标记的层确实重载了
                when(fx.permissionClient.interfaceAdmissionRoutes(anyString(), anyLong()))
                    .thenReturn(Mono.just(R.ok(fx.routesResp(new RouteEntry("GET", "/api/test", Fixture.EXAMPLE_VIEW),
                        new RouteEntry("POST", "/api/other", Fixture.EXAMPLE_VIEW)))));
            } else {
                // 回源的新候选多一条分支
                stubRemoteCandidates(fx.unconditional("VIEW"), fx.unconditional("EXPORT"));
            }
            mark(layer);

            assertThat(fx.statusAfter(filter(), fx.exchange("/api/test"))).isNull();

            // 被标记的层换成了回源的新快照；另一层未被重取
            if (layer == Layer.ROUTES) {
                assertThat(fx.cachedRoutes().table().size()).isEqualTo(2);
                verify(fx.permissionClient, never())
                    .interfaceAdmissionCandidates(anyString(), anyLong(), anyString(), anyLong());
            } else {
                assertThat(fx.cachedCandidates().operationCandidates())
                    .extracting(OperationCandidateEntry::operationCode).containsExactly("VIEW", "EXPORT");
                verify(fx.permissionClient, never()).interfaceAdmissionRoutes(anyString(), anyLong());
            }
            assertThat(fx.marker.contains(key(layer))).isFalse();
        }
    }

    // ─── 缓存内快照过期 → 按未命中回源重载（不硬 503） ───

    @Nested
    class ExpiredCachedLayerReloads {

        @ParameterizedTest
        @EnumSource(Layer.class)
        void shouldReloadTheExpiredLayerInsteadOfConfigFault(Layer layer) {
            cacheExpired(layer);
            stubRemoteLayers(fx.unconditional("VIEW"));

            assertThat(fx.statusAfter(filter(), fx.exchange("/api/test")))
                .as("过期缓存必须按 miss 重载放行，不得写 503/403").isNull();

            if (layer == Layer.ROUTES) {
                assertThat(fx.cachedRoutes().source().expiresAt()).isAfter(LocalDateTime.now());
            } else {
                assertThat(fx.cachedCandidates().expiresAt()).isAfter(LocalDateTime.now());
            }
        }
    }

    // ─── T-ACCESS-008：5 秒全链路硬截止（两层共享同一截止） ───

    @Nested
    class SnapshotLoadDeadline {

        @Test
        void shouldReturn503AndSkipCache_whenLoadExceedsDeadline() {
            // 截止 200ms，候选回源延迟 1s → 超时
            when(fx.permissionClient.interfaceAdmissionRoutes(anyString(), anyLong()))
                .thenReturn(Mono.just(R.ok(fx.defaultRoutes())));
            when(fx.permissionClient.interfaceAdmissionCandidates(anyString(), anyLong(), anyString(), anyLong()))
                .thenReturn(Mono.just(R.ok(fx.candidatesResp(fx.unconditional("VIEW")))).delayElement(Duration.ofSeconds(1)));

            assertThat(fx.statusAfter(fx.filter(Duration.ofMillis(200)), fx.exchange("/api/test")))
                .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            // 超时的结果不得写入 Gateway 缓存
            assertCached(Layer.CANDIDATES, false);
        }

        @Test
        void shouldShareDeadlineAcrossRetry_notResetByRetry() {
            // 截止 400ms；候选首次回源 token 失效（立即返回触发重试），重试回源延迟 1s →
            // 重试沿用首次截止（累计已超时），不得重新计时
            when(fx.permissionClient.interfaceAdmissionRoutes(anyString(), anyLong()))
                .thenReturn(Mono.just(R.ok(fx.defaultRoutes())));
            AtomicInteger calls = new AtomicInteger();
            when(fx.permissionClient.interfaceAdmissionCandidates(anyString(), anyLong(), anyString(), anyLong()))
                .thenAnswer(invocation -> {
                    if (calls.incrementAndGet() == 1) {
                        mark(Layer.CANDIDATES);
                        return Mono.just(R.ok(fx.candidatesResp(fx.unconditional("VIEW"))));
                    }
                    return Mono.just(R.ok(fx.candidatesResp(fx.unconditional("VIEW"))))
                        .delayElement(Duration.ofSeconds(1));
                });

            assertThat(fx.statusAfter(fx.filter(Duration.ofMillis(400)), fx.exchange("/api/test")))
                .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertCached(Layer.CANDIDATES, false);
            assertThat(calls).hasValue(2);
        }

        @Test
        void shouldCompleteWithinDeadline_whenLoadFast() {
            stubRemoteLayers(fx.unconditional("VIEW"));

            assertThat(fx.statusAfter(filter(), fx.exchange("/api/test"))).isNull();

            assertCached(Layer.ROUTES, true);
            assertCached(Layer.CANDIDATES, true);
        }

        /**
         * 一层迟迟不返回：整次判定在截止处 fail-closed，且在途的上游请求随截止被取消——
         * 否则它会继续跑到自己的超时，晚到的告警串到别的请求上（T-ACCESS-177 遗留）。
         */
        @Test
        void oneHangingLayerFailsClosedAtTheDeadlineAndCancelsItsUpstream() {
            AtomicInteger upstreamCancelled = new AtomicInteger();
            when(fx.permissionClient.interfaceAdmissionRoutes(anyString(), anyLong()))
                .thenReturn(Mono.just(R.ok(fx.defaultRoutes())));
            when(fx.permissionClient.interfaceAdmissionCandidates(anyString(), anyLong(), anyString(), anyLong()))
                .thenReturn(Mono.<R<InterfaceAdmissionCandidatesResp>>never()
                    .doOnCancel(upstreamCancelled::incrementAndGet));

            assertThat(fx.statusAfter(fx.filter(Duration.ofMillis(200)), fx.exchange("/api/test")))
                .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);

            assertThat(upstreamCancelled.get()).isEqualTo(1);
            assertThat(fx.candidatesRegistry.keys()).isEmpty();
            assertCached(Layer.CANDIDATES, false);
        }

        /** 两层并行回源：每层都要等对方开始后才返回，串行加载会让其中一层永远等不到对方而超截止。 */
        @Test
        void bothLayersAreLoadedConcurrently_underOneDeadline() {
            Sinks.One<Void> routesSubscribed = Sinks.one();
            Sinks.One<Void> candidatesSubscribed = Sinks.one();
            when(fx.permissionClient.interfaceAdmissionRoutes(anyString(), anyLong())).thenReturn(Mono.defer(() ->
                Mono.just(R.ok(fx.defaultRoutes()))
                    .doOnSubscribe(subscription -> routesSubscribed.tryEmitValue(null))
                    .delayUntil(value -> candidatesSubscribed.asMono())));
            when(fx.permissionClient.interfaceAdmissionCandidates(anyString(), anyLong(), anyString(), anyLong()))
                .thenReturn(Mono.defer(() -> Mono.just(R.ok(fx.candidatesResp(fx.unconditional("VIEW"))))
                    .doOnSubscribe(subscription -> candidatesSubscribed.tryEmitValue(null))
                    .delayUntil(value -> routesSubscribed.asMono())));

            assertThat(fx.statusAfter(filter(), fx.exchange("/api/test"))).isNull();

            assertCached(Layer.ROUTES, true);
            assertCached(Layer.CANDIDATES, true);
        }
    }

    // ─── T-ACCESS-060 N23：负缓存形态（空路由表可缓存 / 错误信封不缓存） ───

    @Nested
    class NegativeCacheForms {

        @Test
        void emptyRoutesAreCachedAndServedAsDenyWithoutRefetching() {
            // 空路由表（停用/未登记服务 routes=[]）＝唯一可缓存负形态（059 拍板）：首次回源后
            // TTL 内后续请求命中缓存不再回源，本地无注册匹配 DENY→403——防停用服务
            // 全量流量逐请求回源风暴
            when(fx.permissionClient.interfaceAdmissionRoutes(anyString(), anyLong()))
                .thenReturn(Mono.just(R.ok(fx.routesResp())));
            stubRemoteCandidates(fx.unconditional("VIEW"));

            assertThat(fx.statusAfter(filter(), fx.exchange("/api/test"))).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(fx.statusAfter(filter(), fx.exchange("/api/test"))).isEqualTo(HttpStatus.FORBIDDEN);

            verify(fx.permissionClient).interfaceAdmissionRoutes(anyString(), anyLong());
            verify(fx.permissionClient).interfaceAdmissionCandidates(anyString(), anyLong(), anyString(), anyLong());
            assertThat(fx.cachedRoutes().table().size()).isZero();
        }

        @ParameterizedTest
        @EnumSource(Layer.class)
        void errorEnvelopeOnEitherLayerIsNotCachedAndEveryRequestRefetches(Layer layer) {
            // 错误信封（data=null，如 20071 配置故障）不缓存（N23 拍板）：每请求回源并 503 fail-closed——
            // 持续 503 即哨兵，不加负缓存缓解
            if (layer == Layer.ROUTES) {
                when(fx.permissionClient.interfaceAdmissionRoutes(anyString(), anyLong())).thenReturn(Mono.just(R.ok(null)));
                stubRemoteCandidates(fx.unconditional("VIEW"));
            } else {
                when(fx.permissionClient.interfaceAdmissionRoutes(anyString(), anyLong()))
                    .thenReturn(Mono.just(R.ok(fx.defaultRoutes())));
                when(fx.permissionClient.interfaceAdmissionCandidates(anyString(), anyLong(), anyString(), anyLong()))
                    .thenReturn(Mono.just(R.ok(null)));
            }

            for (int i = 0; i < 2; i++) {
                assertThat(fx.statusAfter(filter(), fx.exchange("/api/test")))
                    .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            }

            assertCached(layer, false);
            if (layer == Layer.ROUTES) {
                verify(fx.permissionClient, times(2)).interfaceAdmissionRoutes(anyString(), anyLong());
            } else {
                verify(fx.permissionClient, times(2))
                    .interfaceAdmissionCandidates(anyString(), anyLong(), anyString(), anyLong());
            }
        }

        /** 服务端下发无法编译的路由表（不受支持的路径模式）→ 配置故障 503，不缓存。 */
        @Test
        void uncompilableRoutesAreConfigFaultAndNotCached() {
            when(fx.permissionClient.interfaceAdmissionRoutes(anyString(), anyLong())).thenReturn(Mono.just(R.ok(
                fx.routesResp(new RouteEntry("GET", "/api/**/sync", Fixture.EXAMPLE_VIEW)))));
            stubRemoteCandidates(fx.unconditional("VIEW"));

            assertThat(fx.statusAfter(filter(), fx.exchange("/api/test"))).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);

            assertCached(Layer.ROUTES, false);
            verify(fx.chain, never()).filter(any());
        }
    }

    // ─── T-ACCESS-176：可下发条件在网关本地求值（显式条件身份协议） ───

    @Nested
    class LocalConditionEvaluation {

        /** 缓存一层候选：GET /api/test 要求 EXAMPLE:VIEW，候选只有给定的一条条件分支。 */
        private void cacheCandidate(String conditionKind, Long conditionId, String expression) {
            fx.cacheLayers(candidate(conditionKind, conditionId, expression));
        }

        @Test
        void pushableConditionPassing_locallyAllows_withoutOnlineAdmission() {
            cacheCandidate(CONDITION_MANAGED, 5L, "cidrMatch(request.ip, ['10.0.0.0/8'])");
            ServerWebExchange exchange = fx.exchangeFromClient("10.1.2.3");

            assertThat(fx.statusAfter(filter(), exchange)).isNull();

            verify(fx.chain).filter(exchange);
            verifyNoInteractions(fx.permissionClient);
        }

        @Test
        void pushableConditionFailing_locallyDenies_withoutOnlineAdmission() {
            cacheCandidate(CONDITION_MANAGED, 5L, "cidrMatch(request.ip, ['10.0.0.0/8'])");

            assertThat(fx.statusAfter(filter(), fx.exchangeFromClient("192.168.1.1"))).isEqualTo(HttpStatus.FORBIDDEN);

            verify(fx.chain, never()).filter(any());
            verifyNoInteractions(fx.permissionClient);
        }

        @Test
        void inlineConditionWithNullConditionId_isNotTakenAsUnconditional() {
            // 回归锁：内联条件的 conditionId 为空，条件不满足时不得被当成无条件分支放行
            cacheCandidate(CONDITION_INLINE, null, "cidrMatch(request.ip, ['10.0.0.0/8'])");

            assertThat(fx.statusAfter(filter(), fx.exchangeFromClient("192.168.1.1"))).isEqualTo(HttpStatus.FORBIDDEN);
            verify(fx.chain, never()).filter(any());
            verifyNoInteractions(fx.permissionClient);
        }

        @Test
        void nonPushableCondition_fallsBackToOnlineAdmission() {
            cacheCandidate(CONDITION_INLINE, null, null);
            when(fx.permissionClient.interfaceAdmission(anyString(), anyLong(), anyString(), anyString(), anyString(),
                isNull(), anyLong()))
                .thenReturn(Mono.just(R.ok(InterfaceAdmissionResp.mayEnter(Fixture.EXAMPLE_VIEW))));
            ServerWebExchange exchange = fx.exchangeFromClient(null);

            assertThat(fx.statusAfter(filter(), exchange)).isNull();

            verify(fx.permissionClient).interfaceAdmission("USER", Fixture.USER_ID, Fixture.SERVICE_CODE, "GET",
                "/api/test", null, Fixture.TENANT_ID);
            verify(fx.chain).filter(exchange);
        }

        @Test
        void unknownConditionKind_isConfigFault503_withoutOnlineAdmission() {
            cacheCandidate("WHATEVER", null, null);

            assertThat(fx.statusAfter(filter(), fx.exchangeFromClient(null))).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);

            verify(fx.permissionClient, never())
                .interfaceAdmission(anyString(), anyLong(), anyString(), anyString(), anyString(), any(), anyLong());
            verify(fx.chain, never()).filter(any());
        }
    }

    // ─── T-ACCESS-181：路径写法变体下的路由匹配（输入是共享规范化路径） ───

    @Nested
    class NormalizedPathMatching {

        private final AdmissionRequirement exampleExport = new AdmissionRequirement("EXAMPLE", "EXPORT");

        @ParameterizedTest(name = "精确路由的写法变体：{0}")
        @ValueSource(strings = {"/api/test;x=1", "/api/test/", "//api//test", "/api/%74est"})
        void pathVariantsOfAnExactRouteAreDecidedLikeTheCanonicalPath(String path) {
            // 只有精确路由 GET /api/test：带矩阵参数、尾斜杠或重复斜杠的写法仍是这条路由，不得按未注册拒绝
            fx.cacheLayers(fx.unconditional("VIEW"));

            assertThat(fx.statusAfter(filter(), fx.exchange(path))).as(path).isNull();

            verifyNoInteractions(fx.permissionClient);
        }

        @ParameterizedTest(name = "路径写法：{0}")
        @ValueSource(strings = {"/api/test/export", "/api/test/export;x=1", "/api/test/export/"})
        void matrixParameterBypassOfAStricterExactRoute_isNotPossible(String path) {
            // 精确路由 /api/test/export 要求 EXPORT，通配 /api/test/** 要求 VIEW，用户只有 VIEW：
            // /api/test/export 同时命中两条、要求不同，是配置故障（503）。带矩阵参数或尾斜杠的写法
            // 规范化后是同一路径、同一匹配集合，必须同样 503——按原始路径匹配时变体只命中通配，
            // 会按较弱的 VIEW 放行
            cacheLayersWithRoutes(
                List.of(new RouteEntry("GET", "/api/test/export", exampleExport),
                    new RouteEntry("GET", "/api/test/**", Fixture.EXAMPLE_VIEW)),
                fx.unconditional("VIEW"));

            assertThat(fx.statusAfter(filter(), fx.exchange(path))).as(path)
                .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);

            verify(fx.chain, never()).filter(any());
            verifyNoInteractions(fx.permissionClient);
        }

        /**
         * 矩阵参数、重复斜杠之后的路径段是路径本身的一部分：变体写法与其规范化结果到达同一匹配集合，
         * 得到同一结论（这里既有只命中通配而放行的，也有命中精确路由而配置故障的）。
         */
        @ParameterizedTest(name = "{0} → {1}：{2}")
        @CsvSource({
            "/api/test/export;a=1/b, /api/test/export/b, ALLOW",
            "/api/test//export;x=1, /api/test/export, CONFIG_FAULT",
            "/api/test/other;x=1;y=2/, /api/test/other, ALLOW"
        })
        void variantAndItsCanonicalFormReachTheSameMatchSet(String variant, String canonical, String outcome) {
            cacheLayersWithRoutes(
                List.of(new RouteEntry("GET", "/api/test/export", exampleExport),
                    new RouteEntry("GET", "/api/test/**", Fixture.EXAMPLE_VIEW)),
                fx.unconditional("VIEW"));

            for (String path : List.of(canonical, variant)) {
                assertThat(fx.statusAfter(filter(), fx.exchange(path))).as(path)
                    .isEqualTo("ALLOW".equals(outcome) ? null : HttpStatus.SERVICE_UNAVAILABLE);
            }
        }

        @Test
        void encodedSeparatorIsNotPromotedToAPathSeparator() {
            // %2F 解码后是分隔符：按解码路径匹配会把 /api/test%2Fadmin 当成 /api/test
            fx.cacheLayers(fx.unconditional("VIEW"));

            assertThat(fx.statusAfter(filter(), fx.exchange("/api/test%2Fadmin"))).isEqualTo(HttpStatus.FORBIDDEN);

            verify(fx.chain, never()).filter(any());
            verifyNoInteractions(fx.permissionClient);
        }

        @Test
        void onlineFallbackReceivesTheNormalizedPath() {
            fx.cacheLayers(candidate(CONDITION_INLINE, null, null));
            when(fx.permissionClient.interfaceAdmission(anyString(), anyLong(), anyString(), anyString(), anyString(),
                isNull(), anyLong()))
                .thenReturn(Mono.just(R.ok(InterfaceAdmissionResp.mayEnter(Fixture.EXAMPLE_VIEW))));

            assertThat(fx.statusAfter(filter(), fx.exchange("/api/test;x=1"))).isNull();

            // 回源在线判定拿到的是同一个规范化路径，与网关本地匹配的对象一致
            verify(fx.permissionClient).interfaceAdmission("USER", Fixture.USER_ID, Fixture.SERVICE_CODE, "GET",
                "/api/test", null, Fixture.TENANT_ID);
        }
    }
}
