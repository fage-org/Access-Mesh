package cn.ac.fage.accessmesh.access.engine.kernel;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 单资源类型的操作目录：操作定义 + 蕴含边传递闭包（重构方案 §2.1）。
 * <p>
 * 按资源类型在请求内新鲜装载、不缓存；闭包在内存中一次性算出，判定面与展示面共用同一口径：
 * 持有 {@code covers(opId)} 中任一操作即覆盖 {@code opId}，反向查询 {@code covering(targetOpId)}
 * 给出能命中目标操作的全部操作 ID（含自身；记录组件 {@code coveredBy} 即该反向映射），用于按操作 ID 精确查授权行。
 * 写入口的禁环判定复用同一份边遍历（{@link #wouldFormCycle}）；边数据成环时遍历仍终止。
 * 集合保持目录装载顺序（操作按 id 升序），保证依赖遍历顺序的输出稳定。
 * </p>
 */
public record OperationCatalog(Integer resourceType, Map<Long, OperationDefinition> operations,
                               Map<Long, Set<Long>> covers, Map<Long, Set<Long>> coveredBy) {

    public OperationCatalog {
        operations = Collections.unmodifiableMap(new LinkedHashMap<>(operations));
        covers = unmodifiableSets(covers);
        coveredBy = unmodifiableSets(coveredBy);
    }

    /** 键与集合成员均不可变：{@link #covering} 直接返回内部集合视图，调用方原地增删不得污染目录。 */
    private static Map<Long, Set<Long>> unmodifiableSets(Map<Long, Set<Long>> source) {
        Map<Long, Set<Long>> copy = new LinkedHashMap<>();
        source.forEach((key, value) -> copy.put(key, Collections.unmodifiableSet(new LinkedHashSet<>(value))));
        return Collections.unmodifiableMap(copy);
    }

    /** 空目录：该类型当前没有有效操作，任何操作都不覆盖任何操作。 */
    public static OperationCatalog empty(Integer resourceType) {
        return new OperationCatalog(resourceType, Map.of(), Map.of(), Map.of());
    }

    /** 由同一资源类型的操作定义构造目录；定义携带的出边指向目录外节点时该边不参与闭包。 */
    public static OperationCatalog of(Integer resourceType, Collection<OperationDefinition> definitions) {
        Map<Long, OperationDefinition> operations = new LinkedHashMap<>();
        Map<Long, Set<Long>> edges = new LinkedHashMap<>();
        for (OperationDefinition definition : definitions) {
            operations.put(definition.id(), definition);
            edges.put(definition.id(), new LinkedHashSet<>());
        }
        for (OperationDefinition definition : definitions) {
            Set<Long> outgoing = edges.get(definition.id());
            for (Long implied : definition.impliedOperationIds()) {
                if (operations.containsKey(implied)) outgoing.add(implied);
            }
        }
        Map<Long, Set<Long>> reachableByOperation = new LinkedHashMap<>();
        for (Long id : operations.keySet()) {
            reachableByOperation.put(id, reachable(edges, id));
        }
        // 按目录装载顺序输出闭包成员（自身在前），与遍历起点无关
        Map<Long, Set<Long>> covers = new LinkedHashMap<>();
        Map<Long, Set<Long>> coveredBy = new LinkedHashMap<>();
        for (Long id : operations.keySet()) {
            Set<Long> forward = new LinkedHashSet<>(Set.of(id));
            operations.keySet().forEach(target -> {
                if (reachableByOperation.get(id).contains(target)) forward.add(target);
            });
            covers.put(id, forward);
            Set<Long> backward = new LinkedHashSet<>(Set.of(id));
            operations.keySet().forEach(granted -> {
                if (reachableByOperation.get(granted).contains(id)) backward.add(granted);
            });
            coveredBy.put(id, backward);
        }
        return new OperationCatalog(resourceType, operations, covers, coveredBy);
    }

    /** 按资源类型分组构造目录（输入可含多个类型的定义）。 */
    public static Map<Integer, OperationCatalog> byType(Collection<OperationDefinition> definitions) {
        Map<Integer, List<OperationDefinition>> grouped = new LinkedHashMap<>();
        for (OperationDefinition definition : definitions) {
            grouped.computeIfAbsent(definition.resourceType(), ignored -> new ArrayList<>()).add(definition);
        }
        Map<Integer, OperationCatalog> result = new LinkedHashMap<>();
        grouped.forEach((type, values) -> result.put(type, OperationCatalog.of(type, values)));
        return result;
    }

    /** granted 是否覆盖 target（同类型且 target 在 granted 的传递覆盖集合内）。 */
    public boolean covers(Long grantedId, Long targetId) {
        Set<Long> set = covers.get(grantedId);
        return set != null && set.contains(targetId);
    }

    /** 能命中目标操作的授权操作 ID 集合（含目标自身）；未知操作返回空集合。 */
    public Set<Long> covering(Long targetId) {
        return coveredBy.getOrDefault(targetId, Set.of());
    }

    /**
     * 在既有出边上追加 parent → implied 是否成环（含自环与双向互相覆盖）。
     *
     * @param directEdges 现有直接边（节点 → 出边目标集合）
     * @param parent      覆盖方操作 ID
     * @param implied     被覆盖操作 ID
     */
    public static boolean wouldFormCycle(Map<Long, Set<Long>> directEdges, Long parent, Long implied) {
        if (parent.equals(implied)) return true;
        return reachable(directEdges, implied).contains(parent);
    }

    /** start 沿出边可达的全部节点（不含 start 自身；坏数据成环亦终止）。 */
    public static Set<Long> reachable(Map<Long, Set<Long>> directEdges, Long start) {
        Set<Long> visited = new LinkedHashSet<>();
        java.util.Deque<Long> stack = new java.util.ArrayDeque<>();
        stack.push(start);
        while (!stack.isEmpty()) {
            Long current = stack.pop();
            for (Long next : directEdges.getOrDefault(current, Set.of())) {
                if (visited.add(next)) stack.push(next);
            }
        }
        visited.remove(start);
        return visited;
    }
}
