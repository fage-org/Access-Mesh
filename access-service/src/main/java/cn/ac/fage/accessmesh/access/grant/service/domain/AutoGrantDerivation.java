package cn.ac.fage.accessmesh.access.grant.service.domain;

import cn.ac.fage.accessmesh.access.engine.kernel.OperationCatalog;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * 自动授权共享推导核心（T-PERM-072）。
 * <p>
 * 已装载事实的纯推导：从角色 MANUAL 实例主授权种子出发，沿编译图 {@code resource_dependency}
 * 做逻辑闭包 BFS，产出 desired 自动事实与直接前驱共享 DAG。物化（072）、来源解释与对账（073）
 * 复用同一推导与精确去重核心；不读取缓存/数据库，不枚举完整路径，不持久化推导图。
 * </p>
 * <p>
 * 事实键 = (资源实体, 操作 ID, 条件身份)；条件身份二选一——公共条件行 ID，或授权行内联条件的
 * 规范化哈希（T-ACCESS-175，与 {@code uk_role_resource_permission} 的 AUTO_DEP 去重口径一致），
 * 两者皆空即无条件变体。触发判定用源操作的传递覆盖集合（蕴含边闭包，T-ACCESS-172），目标操作
 * 沿用源事实条件直传；NULL 与带条件变体并存、不同操作不因覆盖压缩（M2 定案）。编译图每条目标
 * 操作一行边，一条边只推导一个目标事实。
 * </p>
 */
@Component
public class AutoGrantDerivation {

    /**
     * 逻辑事实键（资源实体 + 操作 ID + 条件身份）。conditionId 引用公共条件模板，
     * inlineConditionHash 是授权行内联条件规范化文本的 SHA-256；两者互斥，皆空表示无条件变体。
     */
    public record Fact(long resourceEntityId, long operationPermissionId, Long conditionId, String inlineConditionHash)
        implements Comparable<Fact> {

        /** 无内联条件的便捷形态（公共条件或无条件变体）。 */
        public Fact(long resourceEntityId, long operationPermissionId, Long conditionId) {
            this(resourceEntityId, operationPermissionId, conditionId, null);
        }

        @Override
        public int compareTo(Fact other) {
            int byResource = Long.compare(resourceEntityId, other.resourceEntityId);
            if (byResource != 0) return byResource;
            int byOperation = Long.compare(operationPermissionId, other.operationPermissionId);
            if (byOperation != 0) return byOperation;
            int byCondition = Objects.compare(conditionId, other.conditionId,
                Comparator.nullsFirst(Comparator.naturalOrder()));
            if (byCondition != 0) return byCondition;
            return Objects.compare(inlineConditionHash, other.inlineConditionHash,
                Comparator.nullsFirst(Comparator.naturalOrder()));
        }
    }

    /** 编译图边（resource_dependency 有效行形态，每条目标操作一行）；sourceOperationId=null 表示任意操作触发。 */
    public record DependencyEdge(Long sourceId, Long targetId, Long sourceOperationId, Long requiredOperationId) {}

    /**
     * 推导结果：desired 自动事实（按事实键排序）与每个事实的直接前驱集合（共享 DAG；
     * 解释/对账沿直接边按需展开，不返回全路径枚举）。desired = 至少有一个直接前驱的事实
     * ——种子本身无前驱，被推导命中的与种子同键事实（AUTO/MANUAL 并列形态）在 desired 内。
     */
    public record Result(List<Fact> desiredFacts, Map<Fact, Set<Fact>> directPredecessors) {}

    /**
     * 预构建只读图索引（源实体→出边 + 各类型操作目录 + 暂停节点）：多角色批量重算（recompute/
     * reconcile/preview 三次推导）对同一张图只构建一次索引、逐角色复用，免 N 角色×
     * E 边的重复索引构建。索引与输入列表一样按不可变对待——构建后共享、绝不修改。
     */
    public static final class PreparedGraph {
        private final Map<Long, List<DependencyEdge>> edgesBySource;
        private final Map<Integer, OperationCatalog> catalogs;
        private final Set<Long> pausedResourceIds;

        private PreparedGraph(Map<Long, List<DependencyEdge>> edgesBySource,
                              Map<Integer, OperationCatalog> catalogs, Set<Long> pausedResourceIds) {
            this.edgesBySource = edgesBySource;
            this.catalogs = catalogs;
            this.pausedResourceIds = pausedResourceIds;
        }
    }

    /**
     * 构建只读图索引（边按源实体分组 + 按类型的操作目录闭包 + 暂停传播的资源）；同图多角色推导共享一次构建。
     *
     * @param pausedResourceIds 停用资源（status = 0）：既不沿出边继续传播，也不接收推导事实
     */
    public PreparedGraph prepareGraph(List<DependencyEdge> edges, Map<Integer, OperationCatalog> catalogs,
                                      Collection<Long> pausedResourceIds) {
        Map<Long, List<DependencyEdge>> edgesBySource = new HashMap<>();
        for (DependencyEdge edge : edges) {
            edgesBySource.computeIfAbsent(edge.sourceId(), key -> new ArrayList<>()).add(edge);
        }
        return new PreparedGraph(edgesBySource, Map.copyOf(catalogs), Set.copyOf(pausedResourceIds));
    }

    /** 单次推导便捷形态：内部构建一次索引后走 {@link #derive(List, Map, PreparedGraph)}。 */
    public Result derive(List<Fact> seeds,
                         Map<Long, Integer> resourceTypes,
                         List<DependencyEdge> edges,
                         Map<Integer, OperationCatalog> catalogs,
                         Collection<Long> pausedResourceIds) {
        return derive(seeds, resourceTypes, prepareGraph(edges, catalogs, pausedResourceIds));
    }

    /** 共享索引推导形态：多角色对同一 {@link PreparedGraph} 逐角色调用。 */
    public Result derive(List<Fact> seeds, Map<Long, Integer> resourceTypes, PreparedGraph graph) {
        Map<Fact, Set<Fact>> predecessors = new TreeMap<>();
        Set<Fact> visited = new LinkedHashSet<>();
        ArrayDeque<Fact> pending = new ArrayDeque<>();
        for (Fact seed : seeds) {
            if (seed == null) continue;
            // 停用资源不作为传播节点：其上的种子事实不沿出边传播
            if (graph.pausedResourceIds.contains(seed.resourceEntityId())) continue;
            if (visited.add(seed)) pending.offer(seed);
        }
        while (!pending.isEmpty()) {
            Fact current = pending.poll();
            for (DependencyEdge edge : graph.edgesBySource.getOrDefault(current.resourceEntityId(), List.of())) {
                if (graph.pausedResourceIds.contains(edge.targetId())) continue;
                if (!triggers(current, edge, resourceTypes, graph.catalogs)) continue;
                Fact next = new Fact(edge.targetId(), edge.requiredOperationId(),
                    current.conditionId(), current.inlineConditionHash());
                predecessors.computeIfAbsent(next, key -> new LinkedHashSet<>()).add(current);
                if (visited.add(next)) pending.offer(next);
            }
        }
        List<Fact> desired = new ArrayList<>(predecessors.keySet());
        desired.sort(Comparator.naturalOrder());
        return new Result(List.copyOf(desired), new LinkedHashMap<>(predecessors));
    }

    /** 触发判定：NULL 触发=任意操作；否则源操作的传递覆盖集合包含边的触发操作（DAG 传递覆盖，T-ACCESS-172）。 */
    private boolean triggers(Fact fact, DependencyEdge edge, Map<Long, Integer> resourceTypes,
                             Map<Integer, OperationCatalog> catalogs) {
        return edge.sourceOperationId() == null
            || covers(fact, edge.sourceOperationId(), resourceTypes, catalogs);
    }

    /**
     * 事实的操作是否覆盖触发操作（推导、来源解释与对账共用的唯一口径）。
     * 目录或操作定义缺失（防御：有效引用守卫下不应出现）回退为同操作精确匹配，不放大覆盖。
     */
    static boolean covers(Fact fact, Long triggerOperationId, Map<Long, Integer> resourceTypes,
                          Map<Integer, OperationCatalog> catalogs) {
        Integer resourceType = resourceTypes.get(fact.resourceEntityId());
        OperationCatalog catalog = resourceType == null ? null : catalogs.get(resourceType);
        if (catalog == null || !catalog.operations().containsKey(fact.operationPermissionId())) {
            return triggerOperationId.equals(fact.operationPermissionId());
        }
        return catalog.covers(fact.operationPermissionId(), triggerOperationId);
    }
}
