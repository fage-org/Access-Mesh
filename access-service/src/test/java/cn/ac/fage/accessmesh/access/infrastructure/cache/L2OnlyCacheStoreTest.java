package cn.ac.fage.accessmesh.access.infrastructure.cache;

import cn.ac.fage.accessmesh.common.cache.CacheCatalogEntry;
import cn.ac.fage.accessmesh.common.cache.CacheMode;
import cn.ac.fage.accessmesh.common.cache.CacheProperties;
import cn.ac.fage.accessmesh.common.cache.CacheService;
import cn.ac.fage.accessmesh.common.cache.DefaultCacheService;
import cn.ac.fage.accessmesh.common.cache.TypeRef;
import cn.ac.fage.accessmesh.common.cache.impl.RedissonBucketStore;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RBucket;
import org.redisson.api.RKeys;
import org.redisson.api.RedissonClient;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * L2_ONLY 目录经真实 {@link RedissonBucketStore} 的行为回归锁（内存版 Redisson 桩）。
 * <p>
 * T-ACCESS-166 删除 L1_L2 复合模式与跨实例 L1 广播后，原 DualInstanceCacheInvalidationTest 的
 * 广播用例随被测代码退役；本类保留其中与 L1 无关的两条独有证据：
 * ① 授权 L2 回填的绝对过期时刻锚定读取起点（30 秒安全边界的上游侧不变式）；
 * ② 租户级 evictAll 只清本目录命名空间的键、不波及其他目录。
 * </p>
 */
class L2OnlyCacheStoreTest {

    private static final Long TENANT_ID = 1L;

    /**
     * 内存版 Redisson：ConcurrentHashMap 承载 RBucket 数据（带绝对过期时刻），RKeys 按前缀扫描。
     */
    static final class FakeRedis {
        record Entry(String json, long expireAtMillis) {
        }

        final ConcurrentHashMap<String, Entry> store = new ConcurrentHashMap<>();
        final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        LongSupplier clockMillis = System::currentTimeMillis;

        private long now() {
            return clockMillis.getAsLong();
        }

        private boolean alive(String key) {
            Entry entry = store.get(key);
            return entry != null && now() < entry.expireAtMillis();
        }

        @SuppressWarnings("unchecked")
        RedissonClient client() {
            RedissonClient redisson = mock(RedissonClient.class);

            // RBucket：get/set(json, ttl)/delete
            when(redisson.<String>getBucket(anyString())).thenAnswer(inv -> {
                String key = inv.getArgument(0);
                RBucket<String> bucket = mock(RBucket.class);
                when(bucket.get()).thenAnswer(g -> alive(key) ? store.get(key).json() : null);
                doAnswer(s -> {
                    store.put(key, new Entry(s.getArgument(0), now() + ((Duration) s.getArgument(1)).toMillis()));
                    return null;
                }).when(bucket).set(anyString(), any(Duration.class));
                when(bucket.delete()).thenAnswer(d -> store.remove(key) != null);
                return bucket;
            });

            // RKeys：模式扫描 + 批量删除
            RKeys keys = mock(RKeys.class);
            when(redisson.getKeys()).thenReturn(keys);
            when(keys.getKeysByPattern(anyString(), any(Integer.class))).thenAnswer(inv -> {
                // 支持租户级 "1:code:*" 与 catalog 级 "*:code:*" 两种模式
                String pattern = inv.getArgument(0);
                String prefix = pattern.replace("*", "");
                return store.keySet().stream().filter(k -> k.contains(prefix) && alive(k)).toList();
            });
            doAnswer(del -> {
                // varargs 桩：Mockito 将 String... 调用参数展开——getArguments() 逐元素返回各键
                for (Object k : del.getArguments()) {
                    store.remove((String) k);
                }
                return null;
            }).when(keys).delete(any(String[].class));

            return redisson;
        }
    }

    private FakeRedis redis;
    private ObjectMapper objectMapper;
    private CacheProperties properties;

    /** L2_ONLY 测试目录：TTL 2s（压缩演示剩余 TTL 锚定读取起点；生产 10s 由边界校验强制） */
    private final CacheCatalogEntry<String> l2OnlyCatalog =
        CacheCatalogEntry.<String>builder()
            .code("test:l2only")
            .l2Ttl(Duration.ofSeconds(2))
            .mode(CacheMode.L2_ONLY)
            .valueType(new TypeRef<String>() {})
            .build();

    @BeforeEach
    void setUp() {
        redis = new FakeRedis();
        objectMapper = JsonMapper.builder().configureForJackson2().build();
        properties = new CacheProperties();
    }

    private RedissonBucketStore bucketStore() {
        return new RedissonBucketStore(redis.client(), objectMapper, redis.meterRegistry, properties);
    }

    /**
     * 30s 安全边界上游侧不变式（压缩演示，生产 TTL 10s）：
     * 授权 L2 回填的绝对过期时刻锚定读取起点（读取起点 + catalog TTL），
     * 与写入时刻无关——即使回填发生在读取起点 + TTL - 0.5s，条目也只在剩余 0.5s 内可用；
     * Gateway 侧「回源 5s 截止 + L1 15s」由 gateway 模块测试与启动校验强制，
     * 三者合计 ≤ 30s（见 AccessCacheCatalogBoundaryTest.safetyBudget_shouldStayWithin30Seconds）。
     */
    @Test
    void upstreamL2Backfill_shouldAnchorAbsoluteExpiryToReadStart() {
        java.util.concurrent.atomic.AtomicLong millis = new java.util.concurrent.atomic.AtomicLong();
        redis.clockMillis = millis::get;
        CacheService instance = new DefaultCacheService(bucketStore(), null, properties, () -> millis.get() * 1_000_000L);
        var token = instance.beginRead(l2OnlyCatalog);
        millis.set(1_500);
        instance.evict(l2OnlyCatalog, TENANT_ID, "snap");
        instance.put(token, TENANT_ID, "snap", "value");
        assertThat(instance.get(l2OnlyCatalog, TENANT_ID, "snap")).isEqualTo("value");
        assertThat(redis.store.values()).singleElement()
            .extracting(FakeRedis.Entry::expireAtMillis).isEqualTo(2_000L);
        millis.set(2_300);
        assertThat(instance.get(l2OnlyCatalog, TENANT_ID, "snap")).isNull();
    }

    /**
     * L2_ONLY 目录租户级 evictAll 的 store 层前缀扫描锁：evictAll 按
     * {tenantId}:{catalogCode}:* 前缀精确清本命名空间键，不波及其他目录。
     */
    @Test
    void orgVisibilityEvictAll_shouldClearOnlyItsNamespaceKeys() {
        redis.store.put("1:access:org-visibility:7",
            new FakeRedis.Entry("\"operator-7\"", System.currentTimeMillis() + 60_000));
        redis.store.put("1:perm:role-mutex-rule:other",
            new FakeRedis.Entry("\"dict\"", System.currentTimeMillis() + 60_000));

        // ORG_VISIBILITY 是 L2_ONLY——evictAll 走 RedissonBucketStore，
        // 按 {tenantId}:{catalogCode}:* 前缀扫描，不波及其他目录命名空间
        CacheService l2OnlyInstance = new DefaultCacheService(bucketStore(), null, properties);
        l2OnlyInstance.evictAll(AccessCacheCatalog.ORG_VISIBILITY, TENANT_ID);

        assertThat(redis.store).doesNotContainKey("1:access:org-visibility:7");
        assertThat(redis.store).containsKey("1:perm:role-mutex-rule:other");
    }
}
