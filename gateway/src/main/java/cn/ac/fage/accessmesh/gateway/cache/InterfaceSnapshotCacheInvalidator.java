package cn.ac.fage.accessmesh.gateway.cache;

import cn.ac.fage.accessmesh.common.cache.CacheProperties;
import cn.ac.fage.accessmesh.common.cache.CacheService;
import cn.ac.fage.accessmesh.gateway.cache.InterfaceSnapshotCacheKeys.MarkerKey;
import cn.ac.fage.accessmesh.gateway.cache.InterfaceSnapshotCacheKeys.ParsedKey;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp;
import cn.ac.fage.accessmesh.perm.common.event.PermInvalidateEvent;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Gateway 本地准入两层缓存的失效器（T-PERM-006 / T-ACCESS-008 / T-ACCESS-181）
 * <p>
 * 根据 access-service 广播的 {@link PermInvalidateEvent} 清理本地路由表缓存
 * {@code INTERFACE_ADMISSION_ROUTES} 与候选缓存 {@code INTERFACE_ADMISSION_CANDIDATES}
 * （统一 CacheService，L1_ONLY）。Redis pub/sub 只保证尽力送达，丢失时由 TTL 兜底（≤15s）。
 * <p>
 * 失效粒度（T-ACCESS-008 用户决策，T-ACCESS-181 按两层展开）：
 * </p>
 * <ul>
 *   <li>{@code tenantWide}：该租户两层整体清理</li>
 *   <li>仅 {@code userIds}：候选层按用户精确清理（跟踪索引 + 在途回源登记枚举该用户全部候选键），
 *       路由表与主体无关、不动</li>
 *   <li>仅 {@code serviceCodes}（服务配置/接口映射变更）：路由表逐服务清理，候选层按跟踪索引与
 *       在途回源登记清理该服务下全部用户的候选——新增路由后已有用户的候选缓存若不联动驱逐，
 *       会在 TTL 内漏掉新操作而误拒</li>
 *   <li>含 {@code roleIds}，或 {@code userIds} 与 {@code serviceCodes} 并存：候选层按租户整体清理
 *       （受影响用户集合在网关不可枚举，过度失效方向安全；回源惊群由逐键在途去重缓解）；
 *       带 {@code serviceCodes} 时路由表仍逐服务清理</li>
 *   <li>订阅重连：两层各自 catalog 级跨租户全清（不依赖租户枚举）</li>
 * </ul>
 * </p>
 * <p>
 * <b>失效与代际顺序</b>：每个维度都先递增代际/标记（作废全部在途 token），再清理缓存条目——
 * 保证失效前启动的旧回源无法在清理后重新写入（旧回源不得复活已撤销权限）。
 * </p>
 */
@Component
public class InterfaceSnapshotCacheInvalidator {

    private static final Logger log = LoggerFactory.getLogger(InterfaceSnapshotCacheInvalidator.class);

    private final CacheService cacheService;
    private final InvalidationMarker invalidationMarker;
    private final InterfaceSnapshotLoadRegistry<MarkerKey, AdmissionRoutesSnapshot> routesRegistry;
    private final InterfaceSnapshotLoadRegistry<MarkerKey, InterfaceAdmissionCandidatesResp> candidatesRegistry;

    /**
     * 候选层跟踪索引：候选键 → userId。
     * <p>
     * 仅用于失效事件枚举（用户级/服务级精确清理需要知道某用户或某服务有哪些候选键），不承载业务读。
     * TTL/容量跟随 {@code gw:interface-admission-candidates} 的有效配置（经 accessmesh.cache 覆盖后的
     * 最终值），与主缓存同步过期。索引缺失（定时器毫秒级偏差）的残留条目与广播丢失同等语义——
     * 由快照自身 ≤15s TTL 兜底，在 30s 安全预算内（复评 P2 用户决策：TTL 兜底，不降级租户级清理）。
     * PermissionFilter 回填成功后调用 {@link #track} 登记。
     * </p>
     */
    private final Cache<MarkerKey, Long> trackedCandidates;

    public InterfaceSnapshotCacheInvalidator(CacheService cacheService,
                                             InvalidationMarker invalidationMarker,
                                             InterfaceSnapshotLoadRegistry<MarkerKey, AdmissionRoutesSnapshot> routesRegistry,
                                             InterfaceSnapshotLoadRegistry<MarkerKey, InterfaceAdmissionCandidatesResp> candidatesRegistry,
                                             CacheProperties cacheProperties) {
        this.cacheService = cacheService;
        this.invalidationMarker = invalidationMarker;
        this.routesRegistry = routesRegistry;
        this.candidatesRegistry = candidatesRegistry;
        this.trackedCandidates = Caffeine.newBuilder()
            .maximumSize(cacheProperties.getEffectiveL1MaxSize(
                GatewayCacheCatalog.INTERFACE_ADMISSION_CANDIDATES.getCode(),
                GatewayCacheCatalog.INTERFACE_ADMISSION_CANDIDATES.getL1MaxSize()))
            .expireAfterWrite(cacheProperties.getEffectiveL1Ttl(
                GatewayCacheCatalog.INTERFACE_ADMISSION_CANDIDATES.getCode(),
                GatewayCacheCatalog.INTERFACE_ADMISSION_CANDIDATES.getL1Ttl()))
            .build();
    }

    /**
     * 登记一个已写入缓存的键（供用户级/服务级精确失效枚举）。路由表逐服务失效可直接由服务编码推出键，
     * 不需要跟踪索引；只有候选层登记。
     *
     * @param key 已写入的缓存键
     */
    public void track(MarkerKey key) {
        if (key == null || key.layer() != AdmissionLayer.CANDIDATES) {
            return;
        }
        ParsedKey parsed = InterfaceSnapshotCacheKeys.parse(key.identifier());
        if (parsed != null) {
            trackedCandidates.put(key, parsed.userId());
        }
    }

    /**
     * 按失效广播事件清理本地两层缓存。
     *
     * @param event 失效广播事件
     * @return 候选层实际清理的键数；候选层按租户整体清理时返回 -1（路由表层的清理不计入）
     */
    public long evict(PermInvalidateEvent event) {
        if (event == null || event.tenantId() == null) {
            return 0L;
        }
        long tenantId = event.tenantId();
        if (event.tenantWide()) {
            evictTenantWide(tenantId);
            return -1L;
        }
        Set<String> serviceCodes = normalizeStrings(event.serviceCodes());
        Set<Long> userIds = normalizeLongs(event.userIds());
        Set<Long> roleIds = normalizeLongs(event.roleIds());
        if (serviceCodes.isEmpty() && userIds.isEmpty() && roleIds.isEmpty()) {
            return 0L;
        }

        if (!serviceCodes.isEmpty()) {
            evictRoutes(tenantId, serviceCodes);
        }
        boolean candidatesTenantWide = !roleIds.isEmpty() || (!userIds.isEmpty() && !serviceCodes.isEmpty());
        if (candidatesTenantWide) {
            evictCandidatesTenantWide(tenantId);
        } else {
            boolean byUsers = !userIds.isEmpty();
            Set<MarkerKey> affected = new HashSet<>();
            for (MarkerKey key : candidateKeys(tenantId)) {
                ParsedKey parsed = InterfaceSnapshotCacheKeys.parse(key.identifier());
                if (parsed != null && (byUsers ? userIds.contains(parsed.userId())
                    : serviceCodes.contains(parsed.serviceCode()))) {
                    affected.add(key);
                }
            }
            // 先标记后清理：标记即递增键代际，在途回源提交被作废
            invalidationMarker.mark(affected);
            for (MarkerKey key : affected) {
                cacheService.evict(GatewayCacheCatalog.INTERFACE_ADMISSION_CANDIDATES, tenantId, key.identifier());
                trackedCandidates.invalidate(key);
            }
            invalidationMarker.cleanupIfOversized(liveKeys());
            log.debug("Evicted gateway admission candidates (tenantId={}, byUsers={}, size={}, evicted={})",
                tenantId, byUsers, byUsers ? userIds : serviceCodes, affected.size());
            return affected.size();
        }
        invalidationMarker.cleanupIfOversized(liveKeys());
        return -1L;
    }

    /** 路由表逐服务清理：先标记（作废该服务在途的路由表回源），再清条目。 */
    private void evictRoutes(long tenantId, Set<String> serviceCodes) {
        invalidationMarker.mark(serviceCodes.stream()
            .map(service -> InterfaceSnapshotCacheKeys.routesKey(tenantId, service))
            .collect(Collectors.toSet()));
        for (String service : serviceCodes) {
            cacheService.evict(GatewayCacheCatalog.INTERFACE_ADMISSION_ROUTES, tenantId, service);
        }
        log.debug("Evicted gateway admission routes (tenantId={}, services={})", tenantId, serviceCodes);
    }

    /** 候选层的键 = 跟踪索引（已写入缓存）∪ 在途回源登记（首次回源尚未 track，漏掉会使旧回源在失效后正常提交）。 */
    private Set<MarkerKey> candidateKeys(long tenantId) {
        Set<MarkerKey> keys = new HashSet<>();
        trackedCandidates.asMap().keySet().stream().filter(key -> key.tenantId() == tenantId).forEach(keys::add);
        candidatesRegistry.keys().stream().filter(key -> key.tenantId() == tenantId).forEach(keys::add);
        return keys;
    }

    /**
     * 候选层租户级清理：先递增该租户候选层代际（作废全部在途 token），再 evictAll——
     * 若先清缓存后递增，两步之间旧回源仍可通过代际校验把旧快照写回，且随后的递增不会清掉这条新写入
     * （旧回源复活窗口）。只动本租户的候选层：路由表层与其他租户不受影响。
     */
    private void evictCandidatesTenantWide(long tenantId) {
        invalidationMarker.bumpEpoch(tenantId, AdmissionLayer.CANDIDATES);
        cacheService.evictAll(GatewayCacheCatalog.INTERFACE_ADMISSION_CANDIDATES, tenantId);
        trackedCandidates.asMap().keySet().removeIf(key -> key.tenantId() == tenantId);
        log.debug("Evicted all gateway admission candidates for tenant={}", tenantId);
    }

    /** 租户级清理：两层各自先递增代际再清缓存（顺序理由同 {@link #evictCandidatesTenantWide}）。 */
    private void evictTenantWide(long tenantId) {
        for (AdmissionLayer layer : AdmissionLayer.values()) {
            invalidationMarker.bumpEpoch(tenantId, layer);
        }
        cacheService.evictAll(GatewayCacheCatalog.INTERFACE_ADMISSION_ROUTES, tenantId);
        cacheService.evictAll(GatewayCacheCatalog.INTERFACE_ADMISSION_CANDIDATES, tenantId);
        trackedCandidates.asMap().keySet().removeIf(key -> key.tenantId() == tenantId);
        log.debug("Evicted all gateway admission snapshots for tenant={}", tenantId);
    }

    /**
     * 订阅断线恢复时执行全量清空，防止 pub/sub 断线期间遗漏显式失效事件。
     * <p>
     * 先递增全部租户两层的代际（作废全部在途回源），再执行 catalog 级跨租户全量清空
     * （evictAll(catalog)，不依赖跟踪索引枚举租户——索引与主缓存是独立 Caffeine，容量压力下
     * 索引会先于主缓存淘汰，按索引推导租户会漏清）。
     * </p>
     */
    public void clearAll() {
        invalidationMarker.clearAll();
        cacheService.evictAll(GatewayCacheCatalog.INTERFACE_ADMISSION_ROUTES);
        cacheService.evictAll(GatewayCacheCatalog.INTERFACE_ADMISSION_CANDIDATES);
        trackedCandidates.invalidateAll();
    }

    /** 仍可能参与缓存命中门禁或在途校验的键（两层：已写入 + 在途）。 */
    public Set<MarkerKey> liveKeys() {
        Set<MarkerKey> keys = new HashSet<>();
        keys.addAll(trackedCandidates.asMap().keySet());
        keys.addAll(candidatesRegistry.keys());
        keys.addAll(routesRegistry.keys());
        return keys;
    }

    /** 孤立标记定期清理（60s 扫描，T-ACCESS-008：替代原 stale-grace 派生周期） */
    @Scheduled(fixedDelayString = "PT60S")
    void cleanupOrphanedMarkers() {
        invalidationMarker.retainLiveKeys(liveKeys());
    }

    private Set<Long> normalizeLongs(Set<Long> values) {
        if (values == null || values.isEmpty()) {
            return Set.of();
        }
        return values.stream()
            .filter(v -> v != null)
            .collect(Collectors.toUnmodifiableSet());
    }

    private Set<String> normalizeStrings(Set<String> values) {
        if (values == null || values.isEmpty()) {
            return Set.of();
        }
        return values.stream()
            .filter(v -> v != null && !v.isBlank())
            .collect(Collectors.toUnmodifiableSet());
    }
}
