package cn.ac.fage.accessmesh.gateway.cache;

import cn.ac.fage.accessmesh.common.cache.CacheProperties;
import cn.ac.fage.accessmesh.common.cache.CacheService;
import cn.ac.fage.accessmesh.common.cache.DefaultCacheService;
import cn.ac.fage.accessmesh.common.cache.impl.CaffeineLocalCacheStore;
import cn.ac.fage.accessmesh.common.model.R;
import cn.ac.fage.accessmesh.gateway.config.GatewayProperties;
import cn.ac.fage.accessmesh.gateway.filter.PermissionFilter;
import cn.ac.fage.accessmesh.gateway.service.PermissionClient;
import cn.ac.fage.accessmesh.gateway.support.PermissionFilterTestSupport;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp.OperationCandidateEntry;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionRoutesResp;
import cn.ac.fage.accessmesh.perm.common.event.PermInvalidateEvent;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import tools.jackson.databind.json.JsonMapper;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import reactor.core.publisher.Mono;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static cn.ac.fage.accessmesh.gateway.support.PermissionFilterTestSupport.Fixture.SERVICE_CODE;
import static cn.ac.fage.accessmesh.gateway.support.PermissionFilterTestSupport.Fixture.SUBJECT_TYPE_CODE;
import static cn.ac.fage.accessmesh.gateway.support.PermissionFilterTestSupport.Fixture.TENANT_ID;
import static cn.ac.fage.accessmesh.gateway.support.PermissionFilterTestSupport.Fixture.USER_ID;
import static cn.ac.fage.accessmesh.gateway.support.PermissionFilterTestSupport.utcMatcher;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Gateway 主动失效与在途回源的代际竞态测试（T-ACCESS-008 复评 P1 修复回归，T-ACCESS-181 两层适配）。
 * <p>
 * 修复前行为：① 租户级失效先 evictAll 再递增 epoch——慢 evictAll 期间旧回源可通过代际校验写回旧快照
 * （复活窗口）；② 用户级失效只枚举跟踪索引——首次回源（尚未 track）的在途 key 不被标记，撤权后
 * 旧回源正常提交。修复后：失效先递增代际/标记（作废在途 token）再清缓存；候选纳入在途回源登记。
 * 旧回源提交被作废并重试拉取新数据。两层各自有代际：只动候选层的失效不作废在途的路由表回源。
 * </p>
 */
class GatewayInvalidationRaceTest {

    private PermissionClient permissionClient;
    private CacheService cacheService;
    private InvalidationMarker marker;
    private InterfaceSnapshotLoadRegistry<InterfaceSnapshotCacheKeys.MarkerKey, AdmissionRoutesSnapshot> routesRegistry;
    private InterfaceSnapshotLoadRegistry<InterfaceSnapshotCacheKeys.MarkerKey, InterfaceAdmissionCandidatesResp> candidatesRegistry;
    private InterfaceSnapshotCacheInvalidator invalidator;
    private GatewayFilterChain chain;
    private PermissionFilterTestSupport.Fixture exchangeFactory;

    @BeforeEach
    void setUp() {
        permissionClient = mock(PermissionClient.class);
        marker = new InvalidationMarker();
        routesRegistry = new InterfaceSnapshotLoadRegistry<>();
        candidatesRegistry = new InterfaceSnapshotLoadRegistry<>();
        ObjectMapper objectMapper = JsonMapper.builder().configureForJackson2().build();
        cacheService = Mockito.spy(new DefaultCacheService(null,
            new CaffeineLocalCacheStore(objectMapper, null, new CacheProperties()),
            new CacheProperties()));
        invalidator = new InterfaceSnapshotCacheInvalidator(cacheService, marker, routesRegistry, candidatesRegistry,
            new CacheProperties());
        exchangeFactory = new PermissionFilterTestSupport.Fixture();
        chain = mock(GatewayFilterChain.class);
        when(chain.filter(any())).thenReturn(Mono.empty());
    }

    private PermissionFilter createFilter() {
        GatewayProperties props = new GatewayProperties();
        props.getPermission().setSnapshotLoadDeadline(Duration.ofSeconds(5));
        return new PermissionFilter(permissionClient, utcMatcher(), cacheService, marker, routesRegistry,
            candidatesRegistry, invalidator, props,
            JsonMapper.builder().configureForJackson2().build(), new SimpleMeterRegistry());
    }

    /** 候选快照：唯一候选的操作码即批次标签，用来断言缓存里最终是哪一批。 */
    private static InterfaceAdmissionCandidatesResp candidates(String batch) {
        LocalDateTime now = LocalDateTime.now();
        return new InterfaceAdmissionCandidatesResp(InterfaceAdmissionCandidatesResp.CURRENT_SCHEMA_VERSION, TENANT_ID,
            new InterfaceAdmissionCandidatesResp.Subject(SUBJECT_TYPE_CODE, String.valueOf(USER_ID)), SERVICE_CODE,
            now, now.plusSeconds(60),
            List.of(new OperationCandidateEntry("EXAMPLE", batch, null, true, "ALL",
                OperationCandidateEntry.CONDITION_UNCONDITIONAL, null)),
            "OPERATION_ADMISSION", true, "UTC");
    }

    private static InterfaceAdmissionRoutesResp routes() {
        return new InterfaceAdmissionRoutesResp(
            InterfaceAdmissionRoutesResp.CURRENT_SCHEMA_VERSION, TENANT_ID,
            SERVICE_CODE, LocalDateTime.now(), LocalDateTime.now().plusSeconds(60), 0L,
            List.of(new InterfaceAdmissionRoutesResp.RouteEntry("GET",
                "/api/test", PermissionFilterTestSupport.Fixture.EXAMPLE_VIEW)), "OPERATION_ADMISSION");
    }

    private InterfaceSnapshotCacheKeys.MarkerKey candidatesKey() {
        return InterfaceSnapshotCacheKeys.candidatesKey(TENANT_ID, SUBJECT_TYPE_CODE, USER_ID, SERVICE_CODE);
    }

    private String cachedBatch() {
        InterfaceAdmissionCandidatesResp cached = cacheService.get(GatewayCacheCatalog.INTERFACE_ADMISSION_CANDIDATES,
            TENANT_ID, candidatesKey().identifier());
        return cached == null ? null : cached.operationCandidates().getFirst().operationCode();
    }

    /** 等待在独立线程里跑的那次请求结束（过滤器整体最多 5 秒）。 */
    private void awaitRequest(Future<?> request) throws Exception {
        request.get(5, TimeUnit.SECONDS);
    }

    /**
     * 场景①：租户级候选失效（仅 roleIds）期间 evictAll 阻塞模拟慢清理，旧回源到达——
     * 修复后先递增候选层代际，旧回源提交被作废，重试拉取新快照，旧快照不得写回缓存。
     */
    @Test
    void roleWideEvictDuringSlowEvictAll_shouldDiscardStaleCandidatesAndRefetch() throws Exception {
        // evictAll 等待重试开始：构造"清理进行中"窗口。旧回源提交闸门在窗口开启瞬间
        // （epoch 已递增、evictAll 即将执行）放行——确定性命中「失效期间到达」窗口；
        // 原 delayElement(150ms)+sleep(50) 固定余量在 -T 模块并行负载下会被主线程
        // 调度延迟击穿（T-ACCESS-031 场景③实证同族失败，用户拍板一并闸门化）
        CompletableFuture<Void> staleCommitGate = new CompletableFuture<>();
        CompletableFuture<Void> evictionFinished = new CompletableFuture<>();
        CountDownLatch retryStarted = new CountDownLatch(1);
        doAnswer(inv -> {
            // completeAsync：放行后的旧回源链在 FJ 池执行，不在被桩线程内联
            staleCommitGate.completeAsync(() -> null);
            try {
                assertThat(retryStarted.await(3, TimeUnit.SECONDS)).as("清理期间必须已丢弃旧提交并开始重试").isTrue();
                return inv.callRealMethod();
            } finally {
                evictionFinished.complete(null);
            }
        }).when(cacheService).evictAll(any(), any());

        when(permissionClient.interfaceAdmissionRoutes(anyString(), anyLong())).thenReturn(Mono.just(R.ok(routes())));
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch loadStarted = new CountDownLatch(1);
        when(permissionClient.interfaceAdmissionCandidates(anyString(), anyLong(), anyString(), anyLong()))
            .thenAnswer(inv -> {
                loadStarted.countDown();
                if (calls.incrementAndGet() == 1) {
                    // 旧回源：闸门放行后返回（失效已递增 epoch、慢 evictAll 期间到达）
                    return Mono.just(R.ok(candidates("STALE"))).delayUntil(v -> Mono.fromFuture(staleCommitGate));
                }
                // 重试拉取新快照：等待 evictAll 实际完成后提交，
                // 使最终缓存状态确定（新快照在清理结束后写入并保留）
                retryStarted.countDown();
                return Mono.just(R.ok(candidates("FRESH"))).delayUntil(v -> Mono.fromFuture(evictionFinished));
            });

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            PermissionFilter filter = createFilter();
            Future<?> request = executor.submit(() ->
                filter.filter(exchangeFactory.exchange("/api/test"), chain).block(Duration.ofSeconds(5)));

            assertThat(loadStarted.await(3, TimeUnit.SECONDS)).isTrue();
            // 租户级候选失效（仅 roleIds）：先递增候选层代际再执行慢 evictAll；
            // 闸门在 evictAll 进入时才放行，evict 必然先于旧回源提交——无时序余量
            invalidator.evict(new PermInvalidateEvent(TENANT_ID, Set.of(99L), Set.of(), Set.of()));

            awaitRequest(request);
        } finally {
            executor.shutdownNow();
        }

        // 旧快照被作废（重试发生）；新快照在清理完成后写入并保留
        assertThat(calls.get()).isEqualTo(2);
        assertThat(cachedBatch()).isEqualTo("FRESH");
        // 角色变更只作废候选层：路由表回源没有被无谓重试，也不被清理
        verify(permissionClient).interfaceAdmissionRoutes(anyString(), anyLong());
        assertThat(cacheService.get(GatewayCacheCatalog.INTERFACE_ADMISSION_ROUTES, TENANT_ID, SERVICE_CODE)).isNotNull();
    }

    /**
     * 场景②：订阅重连 clearAll 期间旧回源到达——同样先递增代际，旧快照不得写回。
     */
    @Test
    void clearAllDuringSlowEvictAll_shouldDiscardStaleCommitAndRefetch() throws Exception {
        // 与场景①同款：旧回源提交闸门在慢 evictAll 窗口开启瞬间放行（clearAll 先递增
        // epoch 再执行慢 evictAll），evict 必然先于旧回源提交——无时序余量
        // （T-ACCESS-031 用户拍板一并闸门化，替代 delayElement(150ms)+sleep(50)）。
        // 桩面修正：clearAll 走一参 evictAll(catalog) 全局清理（CacheService 一参/两参
        // 为不同重载），原桩在两参重载上从未生效——「慢 evictAll 窗口」此前是死桩代码，
        // 场景名义的清理期间竞态实际未发生过，本次闸门化按实际调用面拦截。
        // 两层适配：clearAll 逐层清 catalog，清理窗口在最后一层清完时才关闭——重试的新快照
        // 等窗口关闭后才提交，最终缓存状态确定。
        CompletableFuture<Void> staleCommitGate = new CompletableFuture<>();
        CompletableFuture<Void> evictionFinished = new CompletableFuture<>();
        CountDownLatch retryStarted = new CountDownLatch(1);
        AtomicInteger clearedCatalogs = new AtomicInteger();
        doAnswer(inv -> {
            staleCommitGate.completeAsync(() -> null);
            try {
                assertThat(retryStarted.await(3, TimeUnit.SECONDS)).as("清理期间必须已丢弃旧提交并开始重试").isTrue();
                return inv.callRealMethod();
            } finally {
                if (clearedCatalogs.incrementAndGet() == AdmissionLayer.values().length) {
                    evictionFinished.complete(null);
                }
            }
        }).when(cacheService).evictAll(any());

        when(permissionClient.interfaceAdmissionRoutes(anyString(), anyLong())).thenReturn(Mono.just(R.ok(routes())));
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch loadStarted = new CountDownLatch(1);
        when(permissionClient.interfaceAdmissionCandidates(anyString(), anyLong(), anyString(), anyLong()))
            .thenAnswer(inv -> {
                loadStarted.countDown();
                if (calls.incrementAndGet() == 1) {
                    return Mono.just(R.ok(candidates("STALE"))).delayUntil(v -> Mono.fromFuture(staleCommitGate));
                }
                retryStarted.countDown();
                return Mono.just(R.ok(candidates("FRESH"))).delayUntil(v -> Mono.fromFuture(evictionFinished));
            });

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            PermissionFilter filter = createFilter();
            Future<?> request = executor.submit(() ->
                filter.filter(exchangeFactory.exchange("/api/test"), chain).block(Duration.ofSeconds(5)));

            assertThat(loadStarted.await(3, TimeUnit.SECONDS)).isTrue();
            invalidator.clearAll();

            awaitRequest(request);
        } finally {
            executor.shutdownNow();
        }

        assertThat(calls.get()).isEqualTo(2);
        assertThat(cachedBatch()).isEqualTo("FRESH");
    }

    /**
     * 场景③（修复 P1-2）：候选层首次回源在途（尚未 track）收到仅含 userIds 的撤权事件——
     * 在途键从在途回源登记纳入候选并标记，旧回源提交被作废，重试拉取新快照；路由表回源不受牵连。
     */
    @Test
    void userLevelEvictDuringFirstLoad_shouldMarkInFlightCandidatesAndDiscardStaleCommit() throws Exception {
        // 首次回源提交闸门：撤权事件先发出、再放行 stale——「已开始（登记在途）、未提交」
        // 窗口被确定性命中。原 delayElement(150ms)+sleep(50) 的固定余量在机器负载下会被
        // 主线程调度延迟击穿（T-ACCESS-031 -T 模块并行日常形态下实证失败：evict 落到
        // stale 提交之后，无在途 key 可标、不触发重试）
        CompletableFuture<Void> staleCommitGate = new CompletableFuture<>();
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch loadStarted = new CountDownLatch(1);
        when(permissionClient.interfaceAdmissionRoutes(anyString(), anyLong())).thenReturn(Mono.just(R.ok(routes())));
        when(permissionClient.interfaceAdmissionCandidates(anyString(), anyLong(), anyString(), anyLong()))
            .thenAnswer(inv -> {
                loadStarted.countDown();
                if (calls.incrementAndGet() == 1) {
                    return Mono.just(R.ok(candidates("STALE"))).delayUntil(v -> Mono.fromFuture(staleCommitGate));
                }
                return Mono.just(R.ok(candidates("FRESH")));
            });

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            PermissionFilter filter = createFilter();
            Future<?> request = executor.submit(() ->
                filter.filter(exchangeFactory.exchange("/api/test"), chain).block(Duration.ofSeconds(5)));

            // 首次回源已开始（登记先于订阅上游），但尚未写缓存——跟踪索引侧的失效标记为空
            assertThat(loadStarted.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(marker.contains(candidatesKey())).isFalse();
            // 仅 userIds 的用户级撤权事件：先于 stale 提交发出（确定性在途未提交窗口）
            invalidator.evict(new PermInvalidateEvent(TENANT_ID, Set.of(), Set.of(USER_ID), Set.of()));
            assertThat(marker.contains(candidatesKey())).isTrue();
            staleCommitGate.complete(null);

            awaitRequest(request);
        } finally {
            executor.shutdownNow();
        }

        // 修复后：在途键被标记 → 旧回源作废 → 重试新快照入缓存
        assertThat(calls.get()).isEqualTo(2);
        assertThat(cachedBatch()).isEqualTo("FRESH");
        // 用户级失效不动路由表：路由表回源只发生一次、未被标记
        assertThat(marker.contains(InterfaceSnapshotCacheKeys.routesKey(TENANT_ID, SERVICE_CODE))).isFalse();
        verify(permissionClient).interfaceAdmissionRoutes(anyString(), anyLong());
    }

    /**
     * 场景④（T-ACCESS-181）：两层首次回源都在途时收到服务级失效（serviceCodes）——
     * 路由表与候选的在途键一并标记，两层的旧回源都作废并重试。
     */
    @Test
    void serviceLevelEvictDuringFirstLoad_shouldMarkBothInFlightLayersAndRefetch() throws Exception {
        CompletableFuture<Void> staleCommitGate = new CompletableFuture<>();
        AtomicInteger routeCalls = new AtomicInteger();
        AtomicInteger candidateCalls = new AtomicInteger();
        CountDownLatch bothStarted = new CountDownLatch(2);
        when(permissionClient.interfaceAdmissionRoutes(anyString(), anyLong())).thenAnswer(inv -> {
            bothStarted.countDown();
            if (routeCalls.incrementAndGet() == 1) {
                return Mono.just(R.ok(routes())).delayUntil(v -> Mono.fromFuture(staleCommitGate));
            }
            return Mono.just(R.ok(routes()));
        });
        when(permissionClient.interfaceAdmissionCandidates(anyString(), anyLong(), anyString(), anyLong()))
            .thenAnswer(inv -> {
                bothStarted.countDown();
                if (candidateCalls.incrementAndGet() == 1) {
                    return Mono.just(R.ok(candidates("STALE"))).delayUntil(v -> Mono.fromFuture(staleCommitGate));
                }
                return Mono.just(R.ok(candidates("FRESH")));
            });

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            PermissionFilter filter = createFilter();
            Future<?> request = executor.submit(() ->
                filter.filter(exchangeFactory.exchange("/api/test"), chain).block(Duration.ofSeconds(5)));

            assertThat(bothStarted.await(3, TimeUnit.SECONDS)).isTrue();
            invalidator.evict(new PermInvalidateEvent(TENANT_ID, Set.of(), Set.of(), Set.of(SERVICE_CODE)));
            assertThat(marker.contains(InterfaceSnapshotCacheKeys.routesKey(TENANT_ID, SERVICE_CODE))).isTrue();
            assertThat(marker.contains(candidatesKey())).isTrue();
            staleCommitGate.complete(null);

            awaitRequest(request);
        } finally {
            executor.shutdownNow();
        }

        assertThat(routeCalls.get()).isEqualTo(2);
        assertThat(candidateCalls.get()).isEqualTo(2);
        assertThat(cachedBatch()).isEqualTo("FRESH");
        assertThat(cacheService.get(GatewayCacheCatalog.INTERFACE_ADMISSION_ROUTES, TENANT_ID, SERVICE_CODE))
            .isNotNull();
    }
}
