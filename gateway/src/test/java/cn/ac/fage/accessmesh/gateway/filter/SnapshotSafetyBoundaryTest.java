package cn.ac.fage.accessmesh.gateway.filter;

import cn.ac.fage.accessmesh.common.cache.CacheProperties;
import cn.ac.fage.accessmesh.common.cache.CacheCatalogEntry;
import cn.ac.fage.accessmesh.common.cache.CacheMode;
import cn.ac.fage.accessmesh.common.cache.CacheService;
import cn.ac.fage.accessmesh.common.cache.DefaultCacheService;
import cn.ac.fage.accessmesh.common.cache.TypeRef;
import cn.ac.fage.accessmesh.common.cache.spi.DistributedCacheStore;
import cn.ac.fage.accessmesh.common.model.R;
import cn.ac.fage.accessmesh.gateway.support.PermissionFilterTestSupport;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 30 秒安全边界组合验收测试（T-ACCESS-008 复评 P2-6 修复；T-ACCESS-059 / T-ACCESS-181 两层准入链适配）。
 * <p>
 * 真实时钟串联任务验收场景：上游授权 L2 条目接近 10 秒过期（L2_ONLY 目录 TTL=10s，
 * 按绝对过期时刻存取的 SPI 存储——与 RedissonBucketStore 的 RBucket TTL 语义一致）→
 * Gateway 回源注入接近 5 秒全链路延迟（4.5s，距 5s 墙钟截止留 ~0.5s 抗负载抖动余量）→ Gateway 以 catalog
 * 15s L1 回填。验证：回填写入时刻 + 15s ≤ 条目写入时刻 + 30s，且上游条目按绝对过期
 * 时刻（写入 + 10s）死亡——最坏陈旧窗口不超过 30 秒。两层共用同一套 TTL 与截止，预算不变。
 * 实际耗时约 13.7 秒（9.2s 等待 + 4.5s 回源延迟）。
 * </p>
 */
class SnapshotSafetyBoundaryTest {

    private static final Long TENANT_ID = 1L;

    /** 定时器/JIT 抖动兜底余量 */
    private static final long CLOCK_MARGIN_MS = 800;

    /**
     * 上游 L2 存储：按绝对过期时刻存取（写入时刻 + TTL），与 RBucket per-key TTL 语义一致。
     */
    static final class AbsoluteExpiryL2Store implements DistributedCacheStore {
        record Entry(Object value, long expireAtMillis) {
        }

        final ConcurrentHashMap<String, Entry> store = new ConcurrentHashMap<>();

        private boolean alive(String key) {
            Entry entry = store.get(key);
            return entry != null && System.currentTimeMillis() < entry.expireAtMillis();
        }

        @Override
        @SuppressWarnings("unchecked")
        public <V> V get(CacheCatalogEntry<V> catalog, String fullKey) {
            return alive(fullKey) ? (V) store.get(fullKey).value() : null;
        }

        @Override
        public <V> Map<String, V> getBatch(CacheCatalogEntry<V> catalog,
                                           Set<String> fullKeys) {
            Map<String, V> result = new HashMap<>();
            for (String key : fullKeys) {
                V v = get(catalog, key);
                if (v != null) {
                    result.put(key, v);
                }
            }
            return result;
        }

        @Override
        public <V> void put(CacheCatalogEntry<V> catalog, String fullKey, V value) {
            store.put(fullKey, new Entry(value,
                System.currentTimeMillis() + catalog.getL2Ttl().toMillis()));
        }

        @Override
        public <V> void put(CacheCatalogEntry<V> catalog, String fullKey, V value,
                            Duration effectiveTtl) {
            store.put(fullKey, new Entry(value, System.currentTimeMillis() + effectiveTtl.toMillis()));
        }

        @Override
        public <V> void putBatch(CacheCatalogEntry<V> catalog, Map<String, V> data) {
            data.forEach((k, v) -> put(catalog, k, v));
        }

        @Override
        public <V> void putBatch(CacheCatalogEntry<V> catalog, Map<String, V> data,
                                 Duration effectiveTtl) {
            data.forEach((k, v) -> put(catalog, k, v, effectiveTtl));
        }

        @Override
        public <V> void evict(CacheCatalogEntry<V> catalog, String fullKey) {
            store.remove(fullKey);
        }

        @Override
        public <V> void evictAll(CacheCatalogEntry<V> catalog, Long tenantId) {
            store.clear();
        }
    }

    private PermissionFilterTestSupport.Fixture fx;
    private PermissionFilter filter;

    @BeforeEach
    void setUp() {
        fx = new PermissionFilterTestSupport.Fixture();
        filter = fx.filter(Duration.ofSeconds(5));
    }

    @Test
    void upstreamNearExpiryPlus5sFetchPlus15sGatewayL1_shouldStayWithin30sBudget() throws Exception {
        var upstreamCatalog = CacheCatalogEntry.<String>builder()
            .code("test:upstream:auth-l2")
            .mode(CacheMode.L2_ONLY)
            .l2Ttl(Duration.ofSeconds(10))
            .valueType(new TypeRef<String>() {})
            .build();
        CacheService upstream = new DefaultCacheService(new AbsoluteExpiryL2Store(), null, new CacheProperties());

        // T0：上游写入（TTL 10s，绝对过期 T0+10s）
        long t0 = System.currentTimeMillis();
        upstream.put(upstreamCatalog, TENANT_ID, "auth", "granted-set");

        // 等待至接近 10s 过期（剩 ~0.8s）
        Thread.sleep(9_200);
        assertThat(upstream.get(upstreamCatalog, TENANT_ID, "auth"))
            .as("接近 10s 过期时上游 L2 仍可读")
            .isEqualTo("granted-set");

        // Gateway 回源：路由表立即返回；候选读取上游 L2 后注入接近 5s 的全链路延迟（真实墙钟截止 5s 内）
        when(fx.permissionClient.interfaceAdmissionRoutes(anyString(), anyLong()))
            .thenReturn(Mono.just(R.ok(fx.defaultRoutes())));
        AtomicInteger candidateCalls = new AtomicInteger();
        when(fx.permissionClient.interfaceAdmissionCandidates(anyString(), anyLong(), anyString(), anyLong()))
            .thenAnswer(inv -> Mono.defer(() -> {
                candidateCalls.incrementAndGet();
                String upstreamValue = upstream.get(upstreamCatalog, TENANT_ID, "auth");
                InterfaceAdmissionCandidatesResp resp = upstreamValue != null
                    ? fx.candidatesResp(fx.unconditional("VIEW")) : fx.candidatesResp();
                return Mono.just(R.ok(resp)).delayElement(Duration.ofMillis(4_500));
            }));

        GatewayFilterChain chain = mock(GatewayFilterChain.class);
        when(chain.filter(any())).thenReturn(Mono.empty());
        filter.filter(fx.exchange("/api/test"), chain).block(Duration.ofSeconds(8));
        long fillTime = System.currentTimeMillis();

        // 4.5s 延迟在 5s 截止内（余量 ~0.5s）：两层快照正常回填 Gateway L1（15s TTL）
        assertThat(candidateCalls.get()).isEqualTo(1);
        assertThat(fx.cachedRoutes()).isNotNull();
        assertThat(fx.cachedCandidates()).isNotNull();

        // 组合边界：Gateway 回填时刻 + 15s L1 ≤ T0 + 30s（最坏陈旧窗口 ≤ 30s）
        long staleWindowMs = (fillTime - t0) + 15_000;
        assertThat(staleWindowMs)
            .as("10s 上游 L2 + ~5s 回源 + 15s 网关 L1 应 ≤ 30s（实际 %d ms）", staleWindowMs)
            .isLessThanOrEqualTo(30_000 + CLOCK_MARGIN_MS);

        // 上游条目按绝对过期时刻（T0+10s）死亡：越过边界后读取为 miss
        long remain = t0 + 10_300 - System.currentTimeMillis();
        if (remain > 0) {
            Thread.sleep(remain);
        }
        assertThat(upstream.get(upstreamCatalog, TENANT_ID, "auth"))
            .as("上游 L2 条目应在 T0+10s 绝对过期")
            .isNull();
    }
}
