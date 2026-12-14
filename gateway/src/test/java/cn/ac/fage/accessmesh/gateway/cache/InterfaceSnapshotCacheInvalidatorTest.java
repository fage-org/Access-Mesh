package cn.ac.fage.accessmesh.gateway.cache;

import cn.ac.fage.accessmesh.common.cache.CacheProperties;
import cn.ac.fage.accessmesh.common.cache.CacheService;
import cn.ac.fage.accessmesh.common.cache.DefaultCacheService;
import cn.ac.fage.accessmesh.common.cache.impl.CaffeineLocalCacheStore;
import cn.ac.fage.accessmesh.gateway.cache.InterfaceSnapshotCacheKeys.MarkerKey;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionRoutesResp;
import cn.ac.fage.accessmesh.perm.common.event.PermInvalidateEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.Disposable;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 准入两层缓存的失效粒度（T-PERM-006 / T-ACCESS-008 / T-ACCESS-181）。
 * <p>
 * T-ACCESS-008 用户决策按两层展开：仅 userIds → 只清这些用户的候选；仅 serviceCodes → 清该服务的路由表
 * 与该服务下全部用户的候选；含 roleIds（或 userIds 与 serviceCodes 并存）→ 候选层按租户整体清理。
 * 路由表与主体无关，用户/角色维度的失效不动它。
 * </p>
 */
class InterfaceSnapshotCacheInvalidatorTest {

    private static final Long TENANT_ID = 1L;
    private static final Long OTHER_TENANT_ID = 2L;
    private static final String SUBJECT_TYPE_CODE = "USER";
    private static final String EXAMPLE = "example-service";
    private static final String ORDER = "order-service";

    private CacheService cacheService;
    private InvalidationMarker marker;
    private InterfaceSnapshotLoadRegistry<MarkerKey, AdmissionRoutesSnapshot> routesRegistry;
    private InterfaceSnapshotLoadRegistry<MarkerKey, InterfaceAdmissionCandidatesResp> candidatesRegistry;
    private InterfaceSnapshotCacheInvalidator invalidator;

    @BeforeEach
    void setUp() {
        marker = new InvalidationMarker();
        routesRegistry = new InterfaceSnapshotLoadRegistry<>();
        candidatesRegistry = new InterfaceSnapshotLoadRegistry<>();
        cacheService = new DefaultCacheService(null,
            new CaffeineLocalCacheStore(JsonMapper.builder().configureForJackson2().build(), null, new CacheProperties()),
            new CacheProperties());
        invalidator = new InterfaceSnapshotCacheInvalidator(cacheService, marker, routesRegistry, candidatesRegistry,
            new CacheProperties());
    }

    private MarkerKey candidatesKey(Long tenantId, Long userId, String serviceCode) {
        return InterfaceSnapshotCacheKeys.candidatesKey(tenantId, SUBJECT_TYPE_CODE, userId, serviceCode);
    }

    private void putCandidates(Long tenantId, Long userId, String serviceCode) {
        cacheService.put(GatewayCacheCatalog.INTERFACE_ADMISSION_CANDIDATES, tenantId,
            candidatesKey(tenantId, userId, serviceCode).identifier(), candidates(serviceCode));
        invalidator.track(candidatesKey(tenantId, userId, serviceCode));
    }

    private void putRoutes(Long tenantId, String serviceCode) {
        cacheService.put(GatewayCacheCatalog.INTERFACE_ADMISSION_ROUTES, tenantId, serviceCode, routes(serviceCode));
    }

    private InterfaceAdmissionCandidatesResp candidates(String serviceCode) {
        LocalDateTime now = LocalDateTime.now();
        return new InterfaceAdmissionCandidatesResp(InterfaceAdmissionCandidatesResp.CURRENT_SCHEMA_VERSION, 1L,
            new InterfaceAdmissionCandidatesResp.Subject(SUBJECT_TYPE_CODE, "1"), serviceCode, now, now.plusSeconds(60),
            List.of(), "OPERATION_ADMISSION", true, "UTC");
    }

    private AdmissionRoutesSnapshot routes(String serviceCode) {
        LocalDateTime now = LocalDateTime.now();
        return AdmissionRoutesSnapshot.compile(new InterfaceAdmissionRoutesResp(
            InterfaceAdmissionRoutesResp.CURRENT_SCHEMA_VERSION, 1L, serviceCode, now, now.plusSeconds(60), 0L,
            List.of(), "OPERATION_ADMISSION"));
    }

    private InterfaceAdmissionCandidatesResp cachedCandidates(Long tenantId, Long userId, String serviceCode) {
        return cacheService.get(GatewayCacheCatalog.INTERFACE_ADMISSION_CANDIDATES, tenantId,
            candidatesKey(tenantId, userId, serviceCode).identifier());
    }

    private AdmissionRoutesSnapshot cachedRoutes(Long tenantId, String serviceCode) {
        return cacheService.get(GatewayCacheCatalog.INTERFACE_ADMISSION_ROUTES, tenantId, serviceCode);
    }

    @Test
    void evictByUserIds_shouldEvictOnlyThatUsersCandidatesAndLeaveRoutesAlone() {
        putRoutes(TENANT_ID, EXAMPLE);
        putCandidates(TENANT_ID, 10L, EXAMPLE);
        putCandidates(TENANT_ID, 10L, ORDER);
        putCandidates(TENANT_ID, 20L, EXAMPLE);
        putCandidates(OTHER_TENANT_ID, 10L, EXAMPLE);

        long evicted = invalidator.evict(new PermInvalidateEvent(TENANT_ID, Set.of(), Set.of(10L), Set.of()));

        assertThat(evicted).isEqualTo(2);
        assertThat(cachedCandidates(TENANT_ID, 10L, EXAMPLE)).isNull();
        assertThat(cachedCandidates(TENANT_ID, 10L, ORDER)).isNull();
        // 同租户其他用户不受影响
        assertThat(cachedCandidates(TENANT_ID, 20L, EXAMPLE)).isNotNull();
        // 其他租户同用户不受影响
        assertThat(cachedCandidates(OTHER_TENANT_ID, 10L, EXAMPLE)).isNotNull();
        // 路由表与主体无关：用户级失效不动它
        assertThat(cachedRoutes(TENANT_ID, EXAMPLE)).isNotNull();
        // 被清理的键标记失效（防旧回源复活）
        assertThat(marker.contains(candidatesKey(TENANT_ID, 10L, EXAMPLE))).isTrue();
    }

    /**
     * 协同失效（2026-12-12 定案）：服务映射变更后，该服务的路由表与该服务下全部用户的候选一起清——
     * 候选缓存若不联动驱逐，已有用户会在 TTL 内漏掉新路由带来的操作而误拒。
     */
    @Test
    void evictByServiceCodes_shouldEvictThatServicesRoutesAndAllItsUsersCandidates() {
        putRoutes(TENANT_ID, EXAMPLE);
        putRoutes(TENANT_ID, ORDER);
        putCandidates(TENANT_ID, 10L, EXAMPLE);
        putCandidates(TENANT_ID, 20L, EXAMPLE);
        putCandidates(TENANT_ID, 10L, ORDER);
        putRoutes(OTHER_TENANT_ID, EXAMPLE);
        putCandidates(OTHER_TENANT_ID, 10L, EXAMPLE);

        long evicted = invalidator.evict(new PermInvalidateEvent(TENANT_ID, Set.of(), Set.of(), Set.of(EXAMPLE)));

        assertThat(evicted).isEqualTo(2);
        assertThat(cachedRoutes(TENANT_ID, EXAMPLE)).isNull();
        assertThat(cachedCandidates(TENANT_ID, 10L, EXAMPLE)).isNull();
        assertThat(cachedCandidates(TENANT_ID, 20L, EXAMPLE)).isNull();
        // 其他服务、其他租户两层都不受影响
        assertThat(cachedRoutes(TENANT_ID, ORDER)).isNotNull();
        assertThat(cachedCandidates(TENANT_ID, 10L, ORDER)).isNotNull();
        assertThat(cachedRoutes(OTHER_TENANT_ID, EXAMPLE)).isNotNull();
        assertThat(cachedCandidates(OTHER_TENANT_ID, 10L, EXAMPLE)).isNotNull();
        // 两层被清的键都已标记，在途回源随之作废
        assertThat(marker.contains(InterfaceSnapshotCacheKeys.routesKey(TENANT_ID, EXAMPLE))).isTrue();
        assertThat(marker.contains(candidatesKey(TENANT_ID, 10L, EXAMPLE))).isTrue();
        assertThat(marker.contains(InterfaceSnapshotCacheKeys.routesKey(TENANT_ID, ORDER))).isFalse();
        assertThat(marker.contains(candidatesKey(TENANT_ID, 10L, ORDER))).isFalse();
    }

    /** 首次回源尚未写入缓存、还没登记跟踪索引：服务级失效必须把在途的键一并标记。 */
    @Test
    void evictByServiceCodes_marksInFlightCandidateLoadsThatAreNotTrackedYet() {
        Disposable inFlight = candidatesRegistry.load(candidatesKey(TENANT_ID, 10L, EXAMPLE), Mono::never)
            .subscribe();
        Disposable inFlightOtherService = candidatesRegistry.load(candidatesKey(TENANT_ID, 10L, ORDER), Mono::never)
            .subscribe();

        long evicted = invalidator.evict(new PermInvalidateEvent(TENANT_ID, Set.of(), Set.of(), Set.of(EXAMPLE)));

        assertThat(evicted).isEqualTo(1);
        assertThat(marker.contains(candidatesKey(TENANT_ID, 10L, EXAMPLE))).isTrue();
        assertThat(marker.contains(candidatesKey(TENANT_ID, 10L, ORDER))).isFalse();
        inFlight.dispose();
        inFlightOtherService.dispose();
    }

    @Test
    void evictByRoleIdsOnly_shouldEvictCandidatesTenantWideAndLeaveRoutesAlone() {
        putRoutes(TENANT_ID, EXAMPLE);
        putCandidates(TENANT_ID, 10L, EXAMPLE);
        putCandidates(TENANT_ID, 20L, EXAMPLE);

        long evicted = invalidator.evict(new PermInvalidateEvent(TENANT_ID, Set.of(5L), Set.of(), Set.of()));

        assertThat(evicted).isEqualTo(-1L);
        assertThat(cachedCandidates(TENANT_ID, 10L, EXAMPLE)).isNull();
        assertThat(cachedCandidates(TENANT_ID, 20L, EXAMPLE)).isNull();
        assertThat(cachedRoutes(TENANT_ID, EXAMPLE)).as("角色变更不影响路由表").isNotNull();
    }

    /** 服务维度与用户/角色维度并存：候选层按租户整体清理（安全超集），路由表仍只清这些服务。 */
    @Test
    void evictByServiceCodesWithUserOrRoleDimensions_evictsRoutesByServiceAndCandidatesTenantWide() {
        putRoutes(TENANT_ID, EXAMPLE);
        putRoutes(TENANT_ID, ORDER);
        putCandidates(TENANT_ID, 10L, EXAMPLE);
        putCandidates(TENANT_ID, 30L, ORDER);

        assertThat(invalidator.evict(new PermInvalidateEvent(TENANT_ID, Set.of(), Set.of(10L), Set.of(EXAMPLE))))
            .isEqualTo(-1L);
        assertThat(cachedCandidates(TENANT_ID, 30L, ORDER)).isNull();

        putRoutes(TENANT_ID, ORDER);
        putCandidates(TENANT_ID, 30L, ORDER);
        assertThat(invalidator.evict(new PermInvalidateEvent(TENANT_ID, Set.of(5L), Set.of(), Set.of(EXAMPLE))))
            .isEqualTo(-1L);

        assertThat(cachedRoutes(TENANT_ID, EXAMPLE)).isNull();
        assertThat(cachedRoutes(TENANT_ID, ORDER)).isNotNull();
        assertThat(cachedCandidates(TENANT_ID, 30L, ORDER)).isNull();
    }

    /** T-ACCESS-175：互斥规则变更的租户级事件三个集合皆空，仍须整租户清理（不得按空载荷 no-op）。 */
    @Test
    void evictTenantWide_shouldEvictBothLayersOfTheTenantEvenWhenPayloadSetsAreEmpty() {
        putRoutes(TENANT_ID, EXAMPLE);
        putCandidates(TENANT_ID, 10L, EXAMPLE);
        putCandidates(TENANT_ID, 20L, ORDER);
        putRoutes(OTHER_TENANT_ID, EXAMPLE);
        putCandidates(OTHER_TENANT_ID, 10L, EXAMPLE);

        long evicted = invalidator.evict(new PermInvalidateEvent(TENANT_ID, Set.of(), Set.of(), Set.of(), true));

        assertThat(evicted).isEqualTo(-1L);
        assertThat(cachedRoutes(TENANT_ID, EXAMPLE)).isNull();
        assertThat(cachedCandidates(TENANT_ID, 10L, EXAMPLE)).isNull();
        assertThat(cachedCandidates(TENANT_ID, 20L, ORDER)).isNull();
        // 其他租户两层都不受影响
        assertThat(cachedRoutes(OTHER_TENANT_ID, EXAMPLE)).isNotNull();
        assertThat(cachedCandidates(OTHER_TENANT_ID, 10L, EXAMPLE)).isNotNull();
    }

    /** T-ACCESS-175：tenantWide 优先于集合载荷——即便带了 userIds 也整租户清理，不退化为用户级精确清理。 */
    @Test
    void evictTenantWide_shouldTakePrecedenceOverUserLevelPayload() {
        putCandidates(TENANT_ID, 10L, EXAMPLE);
        putCandidates(TENANT_ID, 20L, EXAMPLE);

        long evicted = invalidator.evict(new PermInvalidateEvent(TENANT_ID, Set.of(), Set.of(10L), Set.of(), true));

        assertThat(evicted).isEqualTo(-1L);
        assertThat(cachedCandidates(TENANT_ID, 10L, EXAMPLE)).isNull();
        assertThat(cachedCandidates(TENANT_ID, 20L, EXAMPLE)).isNull();
    }

    /**
     * 回归锁（旧实现下失败）：租户级清理原先递增全局 epoch 并清空全部租户的失效标记——
     * 另一租户「已标记、清理尚未完成」的候选键会丢掉失效位，其旧缓存条目重新被放行。
     */
    @Test
    void tenantWideClearOfOneTenantKeepsTheOtherTenantsInvalidationMarks() {
        putCandidates(OTHER_TENANT_ID, 10L, EXAMPLE);
        invalidator.evict(new PermInvalidateEvent(OTHER_TENANT_ID, Set.of(), Set.of(10L), Set.of()));
        // 模拟「已标记但缓存条目尚未清掉」：重新放回一条旧候选，失效位仍须挡住它
        putCandidates(OTHER_TENANT_ID, 10L, EXAMPLE);
        assertThat(marker.contains(candidatesKey(OTHER_TENANT_ID, 10L, EXAMPLE))).isTrue();

        invalidator.evict(new PermInvalidateEvent(TENANT_ID, Set.of(), Set.of(), Set.of(), true));

        assertThat(marker.contains(candidatesKey(OTHER_TENANT_ID, 10L, EXAMPLE)))
            .as("租户 1 的清理不得抹掉租户 2 的失效位").isTrue();
    }

    @Test
    void evictWithEmptyPayload_shouldNoop() {
        putRoutes(TENANT_ID, EXAMPLE);
        putCandidates(TENANT_ID, 10L, EXAMPLE);

        long evicted = invalidator.evict(new PermInvalidateEvent(TENANT_ID, Set.of(), Set.of(), Set.of()));

        assertThat(evicted).isZero();
        assertThat(cachedRoutes(TENANT_ID, EXAMPLE)).isNotNull();
        assertThat(cachedCandidates(TENANT_ID, 10L, EXAMPLE)).isNotNull();
    }

    @Test
    void clearAll_shouldEvictAllTenantsAndBothLayers() {
        putRoutes(TENANT_ID, EXAMPLE);
        putCandidates(TENANT_ID, 10L, EXAMPLE);
        putRoutes(OTHER_TENANT_ID, ORDER);
        putCandidates(OTHER_TENANT_ID, 20L, ORDER);

        invalidator.clearAll();

        assertThat(cachedRoutes(TENANT_ID, EXAMPLE)).isNull();
        assertThat(cachedCandidates(TENANT_ID, 10L, EXAMPLE)).isNull();
        assertThat(cachedRoutes(OTHER_TENANT_ID, ORDER)).isNull();
        assertThat(cachedCandidates(OTHER_TENANT_ID, 20L, ORDER)).isNull();
    }

    /**
     * 复评 P2-1 回归：索引条目丢失（容量压力下索引先于主缓存淘汰）的租户，
     * clearAll 仍必须清空——catalog 级跨租户 evictAll 不依赖跟踪索引推导租户。
     */
    @Test
    void clearAll_shouldEvictEntriesMissingFromTrackingIndex() {
        // 快照直接写入缓存但不登记跟踪索引（模拟索引条目已丢失）
        cacheService.put(GatewayCacheCatalog.INTERFACE_ADMISSION_CANDIDATES, TENANT_ID,
            candidatesKey(TENANT_ID, 10L, EXAMPLE).identifier(), candidates(EXAMPLE));

        invalidator.clearAll();

        assertThat(cachedCandidates(TENANT_ID, 10L, EXAMPLE)).isNull();
    }
}
