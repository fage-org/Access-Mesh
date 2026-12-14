package cn.ac.fage.accessmesh.gateway.cache;

import cn.ac.fage.accessmesh.gateway.cache.InterfaceSnapshotCacheKeys.MarkerKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.AbstractSet;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 失效标记的代际语义（T-GW-005 / T-ACCESS-008 / T-ACCESS-181）：键标记与层代际各自只影响
 * 「本租户 × 本层」，清除失效位不归零代际，清理孤立标记不会让已失效的回源复活。
 */
class InvalidationMarkerTest {

    private static final long TENANT = 1L;
    private static final long OTHER_TENANT = 2L;
    private static final MarkerKey ROUTES = InterfaceSnapshotCacheKeys.routesKey(TENANT, "reports");
    private static final MarkerKey CANDIDATES = InterfaceSnapshotCacheKeys.candidatesKey(TENANT, "USER", 10L, "reports");
    /** 并发回归的规模：回源侧至少跑满这么多轮「回源开始 → 撤权标记 → 校验」，清理侧同步反复清理。 */
    private static final long CONCURRENT_LOAD_TARGET = 200_000;
    /** 清理轮数上限只是防呆：正常情况下由回源侧跑满 {@link #CONCURRENT_LOAD_TARGET} 轮收尾。 */
    private static final int CLEANUP_ROUND_CAP = 5_000_000;

    private final InvalidationMarker marker = new InvalidationMarker();

    @Test
    void shouldInvalidateLoadTokenWhenKeyIsMarked() {
        InvalidationMarker.LoadToken token = marker.beginLoad(CANDIDATES);

        marker.mark(CANDIDATES);

        assertThat(marker.isCurrent(token)).isFalse();
        assertThat(marker.contains(CANDIDATES)).isTrue();
    }

    @Test
    void keyMarkTouchesOnlyThatKeyNotTheOtherLayer() {
        var routesToken = marker.beginLoad(ROUTES);
        var candidatesToken = marker.beginLoad(CANDIDATES);

        marker.mark(ROUTES);

        assertThat(marker.isCurrent(routesToken)).isFalse();
        assertThat(marker.isCurrent(candidatesToken)).as("候选层的在途回源不因路由表失效而作废").isTrue();
        assertThat(marker.contains(CANDIDATES)).isFalse();
    }

    @Test
    void layerEpochBumpInvalidatesOnlyThatTenantAndLayer() {
        var routesToken = marker.beginLoad(ROUTES);
        var candidatesToken = marker.beginLoad(CANDIDATES);
        var otherTenantRoutes = marker.beginLoad(InterfaceSnapshotCacheKeys.routesKey(OTHER_TENANT, "reports"));

        marker.bumpEpoch(TENANT, AdmissionLayer.CANDIDATES);

        assertThat(marker.isCurrent(candidatesToken)).isFalse();
        assertThat(marker.isCurrent(routesToken)).as("同租户另一层不受影响").isTrue();
        assertThat(marker.isCurrent(otherTenantRoutes)).as("其他租户不受影响").isTrue();
    }

    @Test
    void bumpingOneLayerClearsOnlyThatLayersMarks() {
        marker.mark(ROUTES);
        marker.mark(CANDIDATES);

        marker.bumpEpoch(TENANT, AdmissionLayer.CANDIDATES);

        assertThat(marker.contains(CANDIDATES)).isFalse();
        assertThat(marker.contains(ROUTES)).isTrue();
    }

    /**
     * 回归锁（旧实现下失败）：租户级清理递增的是全局 epoch 并清空全部租户的失效标记——
     * 另一租户「已标记、尚未清理完」的键会丢掉失效位，其旧缓存条目重新被放行。
     */
    @Test
    void tenantWideClearOfOneTenantKeepsTheOtherTenantsMarksAndTokens() {
        MarkerKey otherRoutes = InterfaceSnapshotCacheKeys.routesKey(OTHER_TENANT, "reports");
        var staleBeforeMark = marker.beginLoad(otherRoutes);
        marker.mark(otherRoutes);

        // 租户 1 两层租户级清理
        marker.bumpEpoch(TENANT, AdmissionLayer.ROUTES);
        marker.bumpEpoch(TENANT, AdmissionLayer.CANDIDATES);

        assertThat(marker.contains(otherRoutes)).as("租户 2 的失效位不得被租户 1 的清理抹掉").isTrue();
        assertThat(marker.isCurrent(staleBeforeMark)).as("租户 2 标记前取得的 token 不得复活").isFalse();
        assertThat(marker.isCurrent(marker.beginLoad(otherRoutes)))
            .as("租户 2 标记之后发起的新回源不被无谓作废").isTrue();
    }

    @Test
    void shouldInvalidateLoadTokenWhenTheLayerEpochBumps() {
        InvalidationMarker.LoadToken token = marker.beginLoad(CANDIDATES);

        marker.bumpEpoch(TENANT, AdmissionLayer.CANDIDATES);

        assertThat(marker.isCurrent(token)).isFalse();
    }

    @Test
    void shouldCommitAndClearTheInvalidatedFlagOnlyWhenTokenIsCurrent() {
        InvalidationMarker.LoadToken token = marker.beginLoad(CANDIDATES);
        AtomicBoolean committed = new AtomicBoolean(false);

        boolean success = marker.commitIfCurrent(token, () -> committed.set(true), () -> {});

        assertThat(success).isTrue();
        assertThat(committed).isTrue();
        assertThat(marker.contains(CANDIDATES)).isFalse();
    }

    @Test
    void shouldSkipCommitWhenTokenIsStale() {
        InvalidationMarker.LoadToken token = marker.beginLoad(CANDIDATES);
        marker.mark(CANDIDATES);
        AtomicBoolean committed = new AtomicBoolean(false);

        boolean success = marker.commitIfCurrent(token, () -> committed.set(true), () -> {});

        assertThat(success).isFalse();
        assertThat(committed).isFalse();
        assertThat(marker.contains(CANDIDATES)).isTrue();
    }

    /**
     * 无锁提交的交错窗口：失效发生在「先校验」之后、「写入」前后——失效方已递增代际，
     * 其清理可能早于本次写入。再校验必须发现并回滚刚写入的条目，否则旧回源复活。
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void invalidationInterleavedWithTheWriteIsCaughtByTheRecheckAndRolledBack(boolean byLayerEpoch) {
        Map<MarkerKey, String> cache = new HashMap<>();
        InvalidationMarker.LoadToken token = marker.beginLoad(CANDIDATES);
        AtomicBoolean rolledBack = new AtomicBoolean();

        boolean success = marker.commitIfCurrent(token, () -> {
            // 失效与写入交错：代际递增与清理都发生在写入之后、再校验之前
            if (byLayerEpoch) {
                marker.bumpEpoch(TENANT, AdmissionLayer.CANDIDATES);
            } else {
                marker.mark(CANDIDATES);
            }
            cache.remove(CANDIDATES);
            cache.put(CANDIDATES, "stale");
        }, () -> {
            rolledBack.set(true);
            cache.remove(CANDIDATES);
        });

        assertThat(success).isFalse();
        assertThat(rolledBack.get()).isTrue();
        assertThat(cache).as("旧回源不得留在缓存").isEmpty();
    }

    @Test
    void rollbackIsNotInvokedWhenTheTokenWasAlreadyStaleBeforeTheWrite() {
        InvalidationMarker.LoadToken token = marker.beginLoad(CANDIDATES);
        marker.mark(CANDIDATES);
        AtomicBoolean rolledBack = new AtomicBoolean();

        assertThat(marker.commitIfCurrent(token, () -> {}, () -> rolledBack.set(true))).isFalse();

        assertThat(rolledBack.get()).as("没有写入就不该回滚（回滚会误删别的请求刚写入的新条目）").isFalse();
    }

    /** 清除失效位只清位、不归零代际：否则「标记之前取得 token」的在途回源会重新变成当前代际。 */
    @Test
    void clearingTheInvalidatedFlagKeepsTheGenerationSoOlderLoadsStayStale() {
        var beforeMark = marker.beginLoad(CANDIDATES);
        marker.mark(CANDIDATES);
        var afterMark = marker.beginLoad(CANDIDATES);

        assertThat(marker.commitIfCurrent(afterMark, () -> {}, () -> {})).isTrue();
        assertThat(marker.contains(CANDIDATES)).isFalse();

        assertThat(marker.commitIfCurrent(beforeMark, () -> {}, () -> {}))
            .as("标记前取得的 token 不得因失效位被清除而复活").isFalse();
    }

    @Test
    void shouldCleanupOrphanedKeysWhenOversized() {
        MarkerKey live = InterfaceSnapshotCacheKeys.routesKey(TENANT, "live");
        MarkerKey orphan1 = InterfaceSnapshotCacheKeys.routesKey(TENANT, "orphan-1");
        MarkerKey orphan2 = InterfaceSnapshotCacheKeys.candidatesKey(TENANT, "USER", 20L, "orphan-2");
        marker.mark(live);
        marker.mark(orphan1);
        marker.mark(orphan2);

        marker.cleanupIfOversized(Set.of(live));

        assertThat(marker.contains(live)).isTrue();
        assertThat(marker.contains(orphan1)).isFalse();
        assertThat(marker.contains(orphan2)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void cleanupWithAnOldLiveSetMustNotReviveAnInvalidatedLoad(boolean oversized) {
        MarkerKey key = InterfaceSnapshotCacheKeys.candidatesKey(TENANT, "USER", 10L, "new-load");
        Set<MarkerKey> earlierLiveKeys = Set.of();
        var token = marker.beginLoad(key);
        marker.mark(key);
        if (oversized) {
            marker.mark(InterfaceSnapshotCacheKeys.routesKey(TENANT, "orphan"));
            marker.cleanupIfOversized(earlierLiveKeys);
        } else {
            marker.retainLiveKeys(earlierLiveKeys);
        }

        AtomicBoolean committed = new AtomicBoolean();
        assertThat(marker.commitIfCurrent(token, () -> committed.set(true), () -> {})).isFalse();
        assertThat(committed).isFalse();
        assertThat(marker.commitIfCurrent(marker.beginLoad(key), () -> {}, () -> {})).isTrue();
    }

    /**
     * 清理必须先递增代际、再删标记（回归锁：先删后递增的实现下失败）。标记之前取得 token 的在途回源
     * 不在过期的 liveKeys 快照里；它的键若在清理途中才被标记，逐键删除时先删掉的那个键的缺失代际
     * 会被读成 0——在「已删、尚未递增」的间隙里旧 token 重新成为当前代际，
     * 失效之前拉到的旧快照就能提交进缓存。
     */
    @Test
    void orphanCleanupBumpsTheEpochBeforeDroppingAnyMark() {
        List<MarkerKey> keys = IntStream.range(0, 4)
            .mapToObj(i -> InterfaceSnapshotCacheKeys.candidatesKey(TENANT, "USER", 10L, "service-" + i))
            .toList();
        // 每个键都有一个「标记之前」取得 token 的在途回源（快照早于它们开始，全部不在快照里）
        List<InvalidationMarker.LoadToken> preMarkTokens = keys.stream().map(marker::beginLoad).toList();
        keys.forEach(marker::mark);
        AtomicInteger staleCommits = new AtomicInteger();
        Set<MarkerKey> staleLiveSnapshot = new AbstractSet<>() {
            @Override
            public boolean contains(Object o) {
                // 清理逐键判定期间，旧回源恰好提交
                for (InvalidationMarker.LoadToken token : preMarkTokens) {
                    if (marker.commitIfCurrent(token, () -> {}, () -> {})) {
                        staleCommits.incrementAndGet();
                    }
                }
                return false;
            }

            @Override
            public Iterator<MarkerKey> iterator() {
                return List.<MarkerKey>of().iterator();
            }

            @Override
            public int size() {
                return 0;
            }
        };

        marker.retainLiveKeys(staleLiveSnapshot);

        assertThat(staleCommits.get()).as("失效之前拉到的旧快照不得提交").isZero();
        assertThat(marker.size()).isZero();
    }

    /**
     * 回归锁（旧实现下稳定失败）：清理分两步——先扫一遍决定给哪些层递增代际，再按当时的标记表删除；
     * 租户级清理同样是「先递增、再删除」。两步之间才打上的标记不在第一步的结论里：它被删掉，而所在层的
     * 代际没有递增，「读不到的代际」被当成 0，撤权之前取得的 token 重新成为当前代际。这里让清理与
     * 「回源开始 → 撤权标记 → 校验」并发跑满固定的轮数：正确实现下校验恒为 false，不靠 sleep 赌时序。
     */
    @Test
    void cleanupRacingWithFreshMarksMustNotReviveLoadsTakenBeforeThem() throws InterruptedException {
        MarkerKey fresh = InterfaceSnapshotCacheKeys.candidatesKey(TENANT, "USER", 10L, "fresh-load");
        MarkerKey orphan = InterfaceSnapshotCacheKeys.routesKey(TENANT, "orphan");
        Set<MarkerKey> earlierLiveKeys = Set.of();
        AtomicLong revivals = new AtomicLong();
        AtomicLong loads = new AtomicLong();
        AtomicBoolean racing = new AtomicBoolean(true);
        List<Throwable> failures = new CopyOnWriteArrayList<>();

        Thread cleaner = new Thread(() -> {
            try {
                for (int round = 0; round < CLEANUP_ROUND_CAP && loads.get() < CONCURRENT_LOAD_TARGET; round++) {
                    // 孤立标记只落在路由表层：这次清理不会（因为第一遍的结论）递增候选层的代际
                    marker.mark(orphan);
                    marker.retainLiveKeys(earlierLiveKeys);
                    marker.bumpEpoch(TENANT, AdmissionLayer.CANDIDATES);
                }
            } catch (Throwable failure) {
                failures.add(failure);
            } finally {
                racing.set(false);
            }
        }, "marker-cleanup");
        Thread[] loaders = new Thread[3];
        for (int i = 0; i < loaders.length; i++) {
            loaders[i] = new Thread(() -> {
                try {
                    while (racing.get()) {
                        var token = marker.beginLoad(fresh);   // 撤权之前开始的回源
                        marker.mark(fresh);                    // 撤权事件到达
                        if (marker.isCurrent(token)) {
                            revivals.incrementAndGet();         // 撤权之前取得的 token 复活
                        }
                        loads.incrementAndGet();
                    }
                } catch (Throwable failure) {
                    failures.add(failure);
                }
            }, "marker-loader-" + i);
        }

        cleaner.start();
        for (Thread loader : loaders) {
            loader.start();
        }
        cleaner.join(TimeUnit.SECONDS.toMillis(30));
        for (Thread loader : loaders) {
            loader.join(TimeUnit.SECONDS.toMillis(30));
        }

        assertThat(failures).isEmpty();
        assertThat(cleaner.isAlive()).as("清理线程应结束").isFalse();
        assertThat(loaders).allSatisfy(loader -> assertThat(loader.isAlive()).as("回源线程应结束").isFalse());
        assertThat(revivals.get()).as("清理不得让撤权之前取得的 token 复活").isZero();
    }

    /**
     * 回归锁（旧的读取次序下失败）：token 与校验各读两个量——键代际与层代际——读取次序决定两次读取之间
     * 落进「标记 → 清理递增代际并删除」时的结果。取 token 必须先读层代际、后读键代际：反过来读，token 带着
     * 新代际与删除之后的键代际（0），撤权之前开始的回源重新成为当前代际。上一条压测打不中这种只隔一条
     * 指令的窗口，这里在两次读取之间确定性地注入「标记 + 清理」。
     */
    @Test
    void beginLoadReadsTheLayerEpochBeforeTheKeyGeneration() {
        MarkerKey key = InterfaceSnapshotCacheKeys.candidatesKey(TENANT, "USER", 10L, "straddled-load");
        InvalidationMarker hooked = hookedMarker(key, new AtomicBoolean(true));

        var token = hooked.beginLoad(key);

        assertThat(hooked.isCurrent(token)).as("两次读取之间落进标记与清理的 token 不得有效").isFalse();
    }

    /**
     * 回归锁（旧的读取次序下失败）：校验与取 token 相反，必须先读键代际、后读层代际。反过来读，层代际取到
     * 的是递增之前的值、键代际取到的是删除之后的值（0），两次读取之间落进一整段清理时，撤权之前取得的
     * token 被判成有效。
     */
    @Test
    void isCurrentReadsTheKeyGenerationBeforeTheLayerEpoch() {
        MarkerKey key = InterfaceSnapshotCacheKeys.candidatesKey(TENANT, "USER", 10L, "straddled-check");
        AtomicBoolean injectBetweenReads = new AtomicBoolean(false);
        InvalidationMarker hooked = hookedMarker(key, injectBetweenReads);
        var token = hooked.beginLoad(key);
        injectBetweenReads.set(true);

        assertThat(hooked.isCurrent(token)).as("校验的两次读取之间落进标记与清理，token 不得有效").isFalse();
    }

    /** 带注入点的标记器：下一次读键代际时，读完立刻对 key 执行一次「撤权标记 + 清理」，只注入一次。 */
    private InvalidationMarker hookedMarker(MarkerKey key, AtomicBoolean armed) {
        return new InvalidationMarker() {
            @Override
            long keyGeneration(MarkerKey requested) {
                long generation = super.keyGeneration(requested);
                if (armed.compareAndSet(true, false)) {
                    mark(key);
                    retainLiveKeys(Set.of());
                }
                return generation;
            }
        };
    }

    @Test
    void clearAllInvalidatesEveryTenantAndBothLayers() {
        var tenantRoutes = marker.beginLoad(ROUTES);
        var tenantCandidates = marker.beginLoad(CANDIDATES);
        var otherCandidates = marker.beginLoad(
            InterfaceSnapshotCacheKeys.candidatesKey(OTHER_TENANT, "USER", 10L, "reports"));

        marker.clearAll();

        assertThat(marker.isCurrent(tenantRoutes)).isFalse();
        assertThat(marker.isCurrent(tenantCandidates)).isFalse();
        assertThat(marker.isCurrent(otherCandidates)).isFalse();
    }
}
