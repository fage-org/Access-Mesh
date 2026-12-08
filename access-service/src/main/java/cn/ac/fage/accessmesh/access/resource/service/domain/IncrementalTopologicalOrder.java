package cn.ac.fage.accessmesh.access.resource.service.domain;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;

/**
 * 资源依赖图的迭代式增量拓扑序判环（重构方案 §5.3）。
 * <p>
 * 维护图的一个拓扑序（每个节点的序键，任意边 u→v 恒有 key(u) &lt; key(v)）。追加边 from→to 时：
 * 两端已满足序关系则直接接受（to 不可能沿出边回到 from）；否则只在两端的序键区间内做一次有界
 * 正向搜索——to 能到达 from 即成环，图不变；无环则把区间内受影响节点重排为
 * 「from 的祖先 → 未触及节点 → to 的后代」，拓扑序保持有效。遍历一律显式栈，不递归；
 * 单条边的搜索与重排范围由序键区间界定，不逐边全图遍历。
 * 新节点按需登记：目标是新节点时排在末尾，源是新节点（无入边，不可能成环）时紧贴目标之前插入。
 * 初始图自身成环（存量脏数据）时不存在拓扑序，判定退化为无界正向搜索，结果仍然精确。
 * 实例只在单次编译/单次判定内使用，不共享、不缓存。
 * </p>
 */
public final class IncrementalTopologicalOrder {

    /** 登记新节点与整体重编号的序键间距；区间重排与中点插入会压缩间距，耗尽时整体重编号。 */
    private static final long GAP = 1L << 32;

    private final Map<Long, Set<Long>> successors = new HashMap<>();
    private final Map<Long, Set<Long>> predecessors = new HashMap<>();
    private final Map<Long, Long> key = new HashMap<>();
    private final TreeMap<Long, Long> byKey = new TreeMap<>();
    /** 初始图存在拓扑序；存量边成环时为 false，追加边改走无界搜索且不重排。 */
    private boolean ordered;

    private IncrementalTopologicalOrder() {}

    /** 由既有边构造（迭代式 Kahn 排序，待处理节点按 id 升序，结果与输入边的迭代顺序无关）。 */
    public static IncrementalTopologicalOrder of(Map<Long, Set<Long>> directEdges) {
        IncrementalTopologicalOrder order = new IncrementalTopologicalOrder();
        Map<Long, Integer> indegrees = new HashMap<>();
        directEdges.forEach((from, targets) -> {
            indegrees.putIfAbsent(from, 0);
            for (Long to : targets) {
                if (order.link(from, to)) indegrees.merge(to, 1, Integer::sum);
            }
        });
        PriorityQueue<Long> pending = new PriorityQueue<>();
        indegrees.forEach((node, degree) -> {
            if (degree == 0) pending.add(node);
        });
        int placed = 0;
        while (!pending.isEmpty()) {
            Long node = pending.poll();
            order.append(node);
            placed++;
            for (Long next : order.successors.getOrDefault(node, Set.of())) {
                if (indegrees.merge(next, -1, Integer::sum) == 0) pending.add(next);
            }
        }
        order.ordered = placed == indegrees.size();
        if (!order.ordered) {
            // 成环节点没有拓扑位：按 id 升序补在末尾，仅为让序键有定义（本实例后续走无界搜索）
            indegrees.keySet().stream().sorted().forEach(node -> {
                if (!order.key.containsKey(node)) order.append(node);
            });
        }
        return order;
    }

    /** 追加边；成环（含自环）时图不变并返回 false。 */
    public boolean add(Long from, Long to) {
        if (from.equals(to)) return false;
        if (!ordered) {
            if (!key.containsKey(from)) append(from);
            if (!key.containsKey(to)) append(to);
            if (search(to, successors, node -> true).contains(from)) return false;
            link(from, to);
            return true;
        }
        if (!key.containsKey(to)) {
            // 目标是新节点：没有出边，不可能成环；排在末尾即满足序关系
            if (!key.containsKey(from)) append(from);
            append(to);
            link(from, to);
            return true;
        }
        if (!key.containsKey(from)) {
            // 源是新节点：没有入边，不可能成环；紧贴目标之前插入即满足序关系
            insertBefore(from, to);
            link(from, to);
            return true;
        }
        long source = key.get(from);
        long target = key.get(to);
        if (source < target) {
            link(from, to);
            return true;
        }
        Set<Long> descendants = search(to, successors, node -> key.get(node) <= source);
        if (descendants.contains(from)) return false;
        Set<Long> ancestors = search(from, predecessors, node -> key.get(node) >= target);
        link(from, to);
        reorder(target, source, ancestors, descendants);
        return true;
    }

    /** 只读判定：追加 from→to 是否成环（不改图、不重排）。 */
    public boolean wouldFormCycle(Long from, Long to) {
        if (from.equals(to)) return true;
        if (!key.containsKey(from) || !key.containsKey(to)) return false;
        long source = key.get(from);
        return search(to, successors, node -> !ordered || key.get(node) <= source).contains(from);
    }

    /**
     * 区间重排：序键落在 [low, high] 的节点按「from 的祖先 → 未触及节点 → to 的后代」重新分配序键。
     * 区间内不存在「后代 → 祖先」边（否则 to 经该边到达 from，已判为成环），也不存在
     * 「未触及 → 祖先」「后代 → 未触及」边（搜索界内的这类邻居必被访问，应归入祖先/后代集合），
     * 故区间内的边只落在「祖先 → 任意」与「未触及 → 后代」两类，新序列仍是拓扑序。
     * 注意「祖先 → 未触及」边是存在的：祖先必须排在未触及节点之前，顺序不得调换。
     */
    private void reorder(long low, long high, Set<Long> ancestors, Set<Long> descendants) {
        List<Long> sequence = new ArrayList<>();
        List<Long> untouched = new ArrayList<>();
        List<Long> descendantsLast = new ArrayList<>();
        for (Long node : byKey.subMap(low, true, high, true).values()) {
            if (ancestors.contains(node)) sequence.add(node);
            else if (descendants.contains(node)) descendantsLast.add(node);
            else untouched.add(node);
        }
        sequence.addAll(untouched);
        sequence.addAll(descendantsLast);
        // 区间内 n 个节点键互不相同 ⇒ n ≤ high-low+1，步长 ≥ 1 且 key(i) ≤ high
        long step = Math.max(1L, (high - low) / sequence.size());
        sequence.forEach(node -> byKey.remove(key.get(node)));
        for (int index = 0; index < sequence.size(); index++) {
            Long node = sequence.get(index);
            long newKey = low + step * index;
            key.put(node, newKey);
            byKey.put(newKey, node);
        }
    }

    /** 从 start 沿 adjacency 遍历满足 bound 的节点（含 start）；显式栈，不递归。 */
    private static Set<Long> search(Long start, Map<Long, Set<Long>> adjacency, Predicate<Long> bound) {
        Set<Long> visited = new LinkedHashSet<>();
        Deque<Long> pending = new ArrayDeque<>();
        visited.add(start);
        pending.push(start);
        while (!pending.isEmpty()) {
            Long current = pending.pop();
            for (Long next : adjacency.getOrDefault(current, Set.of())) {
                if (bound.test(next) && visited.add(next)) pending.push(next);
            }
        }
        return visited;
    }

    /** 登记双向邻接；边已存在时返回 false。 */
    private boolean link(Long from, Long to) {
        return successors.computeIfAbsent(from, ignored -> new LinkedHashSet<>()).add(to)
            && predecessors.computeIfAbsent(to, ignored -> new LinkedHashSet<>()).add(from);
    }

    private void append(Long node) {
        if (!byKey.isEmpty() && byKey.lastKey() > Long.MAX_VALUE - GAP) renumber();
        long newKey = byKey.isEmpty() ? 0 : byKey.lastKey() + GAP;
        key.put(node, newKey);
        byKey.put(newKey, node);
    }

    private void insertBefore(Long node, Long target) {
        Long lower = byKey.lowerKey(key.get(target));
        long newKey = lower == null ? key.get(target) - GAP : lower + (key.get(target) - lower) / 2;
        if ((lower == null && newKey >= key.get(target)) || (lower != null && (newKey <= lower || newKey >= key.get(target)))) {
            renumber();
            lower = byKey.lowerKey(key.get(target));
            newKey = lower == null ? key.get(target) - GAP : lower + (key.get(target) - lower) / 2;
        }
        key.put(node, newKey);
        byKey.put(newKey, node);
    }

    /** 整体重编号：按现有顺序以 GAP 为间距重新分配序键，顺序不变。 */
    private void renumber() {
        List<Long> sequence = new ArrayList<>(byKey.values());
        byKey.clear();
        for (int index = 0; index < sequence.size(); index++) {
            long newKey = GAP * index;
            key.put(sequence.get(index), newKey);
            byKey.put(newKey, sequence.get(index));
        }
    }
}
