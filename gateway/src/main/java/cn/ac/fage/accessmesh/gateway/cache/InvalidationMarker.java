package cn.ac.fage.accessmesh.gateway.cache;

import cn.ac.fage.accessmesh.gateway.cache.InterfaceSnapshotCacheKeys.MarkerKey;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 显式失效标记与回源代际校验（T-GW-005 / T-ACCESS-008 / T-ACCESS-181）。
 * <p>
 * 键上的标记表示该键已被显式失效（perm:invalidate 广播）：缓存命中被标记的键时强制驱逐并回源，
 * 禁止继续放行。回源提交前校验「键代际 + 层代际」，失效之后才返回的旧回源不得重新写回缓存。
 * </p>
 * <p>
 * 结构按租户分片（{@code ConcurrentHashMap<Long, TenantEpochState>}），全程无锁：每个键的标记与每层代际
 * 各是一个原子量，读路径不与任何租户的失效互斥。原先的全局 {@code synchronized} 与全局 epoch 下，
 * 一个租户的租户级清理会清空全部租户的失效标记、并作废全部租户的在途回源；现在只影响本租户的本层。
 * </p>
 * <p>
 * 提交采用「先校验 → 写入 → 再校验」：失效方遵守「先递增代际、再清理缓存」，于是写入若与失效交错，
 * 要么再校验发现代际已变而回滚，要么写入早于失效方的清理而被其清掉——两步之间没有锁也不存在复活窗口。
 * </p>
 * <p>
 * 无锁的清理与租户级失效不会让「失效之前取得 token」的在途回源重新成为当前代际，靠下面四条一起成立；
 * 去掉任何一条，清理与标记交错时都会留下复活窗口：
 * </p>
 * <ul>
 *   <li>标记的代际取自租户内的发号器，不按键自增——标记条目被清理后键的代际归零，按键自增会让新标记从头编号，
 *       与清理前取得、尚在途的 token 重合；</li>
 *   <li>{@link #beginLoad} 先读层代际、再读键代际——两次读取之间落进「标记 → 清理递增代际」时，反过来读会让
 *       token 带上新层代际与旧键代际，随后清理删掉该标记，它就重新成为当前代际；</li>
 *   <li>清理与租户级失效按「取快照 → 递增代际 → 删除」进行，删除只针对快照里的条目并按「键＋标记值」匹配——
 *       递增之后才写入的标记不被删除，它作废的在途回源仍由键代际拦住；</li>
 *   <li>{@link #isCurrent} 与取 token 相反，先读键代际、再读层代际——反过来读，层代际取到的是递增之前的值、
 *       键代际取到的是删除之后的值，两次读取之间落进一整段清理时标记之前的 token 被判成有效。</li>
 * </ul>
 */
@Component
public class InvalidationMarker {

    /** 单个租户的失效状态：两层各一个代际，键标记按层落在同一张表里（键自带层标识）。 */
    private static final class TenantEpochState {
        private final AtomicLong routesEpoch = new AtomicLong();
        private final AtomicLong candidatesEpoch = new AtomicLong();
        /** 标记代际发号器（租户内跨键共用）：只增不减，标记条目被清理之后发出的号也不复用。 */
        private final AtomicLong markSequence = new AtomicLong();
        private final ConcurrentHashMap<MarkerKey, KeyMark> marks = new ConcurrentHashMap<>();

        AtomicLong epoch(AdmissionLayer layer) {
            return layer == AdmissionLayer.ROUTES ? routesEpoch : candidatesEpoch;
        }
    }

    /**
     * 键上的标记。{@code generation} 是本次标记的发号（租户内唯一、不复用），清除失效位时保留——保留代际
     * 才认得出「标记之后才取得 token」的在途回源；{@code invalidated} 表示缓存命中必须驱逐回源。
     */
    private record KeyMark(long generation, boolean invalidated) {}

    /** 一次回源取得的代际快照：提交时两者都与当前值相等才算有效。 */
    public record LoadToken(MarkerKey key, long keyGeneration, long tenantEpoch) {}

    private final ConcurrentHashMap<Long, TenantEpochState> tenants = new ConcurrentHashMap<>();

    /** 取得回源代际。之后的任何失效（键标记或该租户该层的代际递增）都会让这个 token 失效。 */
    public LoadToken beginLoad(MarkerKey key) {
        Objects.requireNonNull(key, "key must not be null");
        TenantEpochState state = state(key.tenantId());
        // 先读层代际、再读键代际，顺序不能反，见类注释
        long tenantEpoch = state.epoch(key.layer()).get();
        return new LoadToken(key, keyGeneration(key), tenantEpoch);
    }

    /** 标记一批键失效（先于清理缓存调用）：换一个键代际并置失效位，在途回源随之作废。 */
    public void mark(Collection<MarkerKey> keys) {
        if (keys == null || keys.isEmpty()) {
            return;
        }
        for (MarkerKey key : keys) {
            if (key != null) {
                mark(key);
            }
        }
    }

    public void mark(MarkerKey key) {
        Objects.requireNonNull(key, "key must not be null");
        TenantEpochState state = state(key.tenantId());
        // 代际取自发号器而不是「上一次标记加一」，见类注释
        long generation = state.markSequence.incrementAndGet();
        state.marks.compute(key, (ignored, previous) -> new KeyMark(generation, true));
    }

    /** 缓存是否命中一个已被显式失效的键。 */
    public boolean contains(MarkerKey key) {
        TenantEpochState state = tenants.get(key.tenantId());
        if (state == null) {
            return false;
        }
        KeyMark mark = state.marks.get(key);
        return mark != null && mark.invalidated();
    }

    public boolean isCurrent(LoadToken token) {
        if (token == null) {
            return false;
        }
        TenantEpochState state = tenants.get(token.key().tenantId());
        // 与取 token 相反：先读键代际、再读层代际，顺序不能反，见类注释
        return state != null
            && keyGeneration(token.key()) == token.keyGeneration()
            && state.epoch(token.key().layer()).get() == token.tenantEpoch();
    }

    /**
     * 代际有效时执行写入并清除失效位；返回 false 表示本次回源已作废，没有写入。
     * <p>
     * 写入之后再次校验：写入与失效交错时（失效已递增代际、其清理可能早于本次写入），用
     * {@code rollback} 撤掉刚写入的条目。{@code rollback} 只在写入已执行后才可能被调用。
     * </p>
     */
    public boolean commitIfCurrent(LoadToken token, Runnable commit, Runnable rollback) {
        if (!isCurrent(token)) {
            return false;
        }
        commit.run();
        if (!isCurrent(token)) {
            rollback.run();
            return false;
        }
        TenantEpochState state = tenants.get(token.key().tenantId());
        if (state != null) {
            // 只清除失效位、保留代际：标记之后才取得 token 的其他在途回源仍按其代际判定
            state.marks.computeIfPresent(token.key(), (ignored, mark) ->
                mark.generation() == token.keyGeneration() ? new KeyMark(mark.generation(), false) : mark);
        }
        return true;
    }

    /**
     * 递增某租某一层的代际并丢弃该层全部键标记（租户级失效的第一步，随后由调用方清缓存）。
     * 只影响本租户本层：其他租户的标记与在途回源不受牵连。
     * <p>
     * 丢弃的是取快照那一刻已在表里的标记，删除顺序见 {@link #retainLiveKeys}。
     * </p>
     */
    public void bumpEpoch(long tenantId, AdmissionLayer layer) {
        TenantEpochState state = state(tenantId);
        List<Map.Entry<MarkerKey, KeyMark>> marked = state.marks.entrySet().stream()
            .filter(entry -> entry.getKey().layer() == layer)
            .toList();
        state.epoch(layer).incrementAndGet();
        marked.forEach(entry -> state.marks.remove(entry.getKey(), entry.getValue()));
    }

    /** 订阅重连恢复：全部租户、两层的代际一并递增（断线期间遗漏的事件无法按租户枚举）。 */
    public void clearAll() {
        tenants.forEach((tenantId, state) -> {
            for (AdmissionLayer layer : AdmissionLayer.values()) {
                bumpEpoch(tenantId, layer);
            }
        });
    }

    /**
     * 保留仍可能参与缓存命中门禁或在途校验的键，清掉孤立标记。
     * <p>
     * 被删的键可能恰有「标记之前取得 token」的在途回源：liveKeys快照取得于它开始之前，它不在快照里，
     * 而它的键在清理途中才被标记。删除会把缺失的代际重新解释为 0，这样一个旧 token 会重新成为当前代际。
     * 所以先递增该租户该层的代际（清理前取得的 token 一律作废）、再删标记——两步颠倒会留下一小段
     * 「旧 token 复活」的空窗，失效之前拉到的旧快照可在其中提交。
     * </p>
     * <p>
     * 三步的次序是「取快照 → 递增代际 → 删除」，删除只针对快照里的条目并按「键＋标记值」匹配：
     * <b>快照之后才写入的标记不删</b>。若改回「按当下集合删除」，递增代际与删除之间新写入的标记会被一并删掉，
     * 而它的代际没有递增过，于是「递增之后、标记之前」取得的 token 重新成为当前代际，撤权之前拉到的
     * 旧快照可被提交。标记值已被改写的条目（提交后失效位已清除）同样留着，等下一轮清理。
     * </p>
     */
    public void retainLiveKeys(Set<MarkerKey> liveKeys) {
        Set<MarkerKey> live = liveKeys == null ? Set.of() : liveKeys;
        tenants.forEach((tenantId, state) -> {
            List<Map.Entry<MarkerKey, KeyMark>> orphans = new ArrayList<>();
            EnumSet<AdmissionLayer> cleared = EnumSet.noneOf(AdmissionLayer.class);
            for (Map.Entry<MarkerKey, KeyMark> entry : state.marks.entrySet()) {
                if (!live.contains(entry.getKey())) {
                    orphans.add(entry);
                    cleared.add(entry.getKey().layer());
                }
            }
            cleared.forEach(layer -> state.epoch(layer).incrementAndGet());
            orphans.forEach(entry -> state.marks.remove(entry.getKey(), entry.getValue()));
        });
    }

    /** 标记总数超过 live key 数量的 2 倍时触发上限保护清理。 */
    public void cleanupIfOversized(Set<MarkerKey> liveKeys) {
        Set<MarkerKey> live = liveKeys == null ? Set.of() : liveKeys;
        long total = tenants.values().stream().mapToLong(state -> state.marks.size()).sum();
        if (total > Math.max(1L, live.size() * 2L)) {
            retainLiveKeys(live);
        }
    }

    int size() {
        return tenants.values().stream().mapToInt(state -> state.marks.size()).sum();
    }

    private TenantEpochState state(long tenantId) {
        return tenants.computeIfAbsent(tenantId, ignored -> new TenantEpochState());
    }

    /**
     * 键的当前代际：没有标记时为 0。取 token 与校验都经这里读键代际，它在两次读取中的位置不能挪，
     * 见类注释。
     */
    long keyGeneration(MarkerKey key) {
        TenantEpochState state = tenants.get(key.tenantId());
        KeyMark mark = state == null ? null : state.marks.get(key);
        return mark == null ? 0L : mark.generation();
    }
}
