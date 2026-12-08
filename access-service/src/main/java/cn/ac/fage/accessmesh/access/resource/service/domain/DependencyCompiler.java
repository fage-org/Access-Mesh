package cn.ac.fage.accessmesh.access.resource.service.domain;

import cn.ac.fage.accessmesh.access.sync.SyncKeyCodecUtil;
import cn.ac.fage.accessmesh.access.sync.guard.LocalProjectionOwner;
import cn.ac.fage.accessmesh.access.type.entity.OperationPermission;
import cn.ac.fage.accessmesh.access.type.enums.ResourceTypeCode;
import cn.ac.fage.accessmesh.perm.common.dto.req.PermissionManifestReq.ResourceKey;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 已装载事实的纯编译；不读取缓存/数据库，不按资源启停过滤，不物化角色权限。 */
@Component
public class DependencyCompiler {

    /** 编译拒绝原因值域（产出口径单源；消费方按 reason 分类 retryClass 时禁止对字面量比较）。 */
    public static final String REASON_TYPE_MISSING = "TYPE_MISSING";
    public static final String REASON_CROSS_OWNER = "CROSS_OWNER";
    public static final String REASON_RESOURCE_MISSING = "RESOURCE_MISSING";
    public static final String REASON_SELF_DEPENDENCY = "SELF_DEPENDENCY";
    public static final String REASON_OPERATION_INVALID = "OPERATION_INVALID";
    public static final String REASON_CYCLE = "CYCLE";

    public record Declaration(String declarationKey, ResourceKey source, String sourceOperationCode,
                              ResourceKey target, List<String> requiredOperationCodes, String description) {
        public Declaration { requiredOperationCodes = List.copyOf(requiredOperationCodes); }
        public String businessKey() {
            return SyncKeyCodecUtil.dependencyDeclarationBusinessKey(declarationKey,
                    target.resourceTypeCode(), target.resourceCode(), target.codeType());
        }
    }
    /** owner 为空表示非外部 SYNC 类型，不能用于依赖声明。 */
    public record TypeInfo(Integer value, String owner) {}
    /** 编译边：每条目标操作一行；sourceOperationId 为空表示任意操作触发（T-ACCESS-172）。 */
    public record Edge(Long sourceId, Long targetId, Long sourceOperationId, Long requiredOperationId) {}
    /** edges 在编译通过时为该声明按目标操作展开的边，拒绝时为空。 */
    public record Resolution(Declaration declaration, String reason, List<Edge> edges) {
        public Resolution { edges = List.copyOf(edges); }
    }
    /** edges 为本服务编译产出的全部边（按源/目标/触发操作/目标操作去重，每目标操作一行）。 */
    public record Result(List<Resolution> declarations, List<Edge> edges) {}
    private record OperationKey(Integer type, String code) {}
    private record EdgeKey(Long source, Long target, Long trigger) {}

    /**
     * 判环按声明处理序逐条追加到资源级邻接图（与操作维度无关），由
     * {@link IncrementalTopologicalOrder} 在拓扑序区间内迭代判定；成环的声明以 CYCLE 拒绝且不进图，
     * 后续声明继续判定。
     */
    public Result compile(String sourceService, List<Declaration> declarations, Map<ResourceKey, Long> resources,
                          Map<String, TypeInfo> types, List<OperationPermission> operations,
                          List<Edge> retainedGraph, Set<String> unchangedResolvedKeys) {
        Map<OperationKey, Long> operationIds = new HashMap<>();
        for (OperationPermission operation : operations) {
            operationIds.put(new OperationKey(operation.getResourceType(), operation.getCode()), operation.getId());
        }
        IncrementalTopologicalOrder graph = IncrementalTopologicalOrder.of(adjacency(retainedGraph));
        Map<EdgeKey, Set<Long>> merged = new LinkedHashMap<>();
        List<Resolution> resolutions = new ArrayList<>();
        List<Declaration> ordered = new ArrayList<>(declarations);
        ordered.sort(Comparator.comparing((Declaration d) -> !unchangedResolvedKeys.contains(d.businessKey()))
                .thenComparing(Declaration::businessKey));
        for (Declaration declaration : ordered) {
            TypeInfo sourceType = types.get(declaration.source().resourceTypeCode());
            TypeInfo targetType = types.get(declaration.target().resourceTypeCode());
            String reason = null;
            Long sourceId = resources.get(declaration.source());
            Long targetId = resources.get(declaration.target());
            Long trigger = null;
            Set<Long> required = new LinkedHashSet<>();
            if (sourceType == null || targetType == null) {
                reason = REASON_TYPE_MISSING;
            } else if (!ownedBy(sourceService, sourceType) || !ownedBy(sourceService, targetType)
                    || ResourceTypeCode.API.equals(declaration.source().resourceTypeCode())
                    || ResourceTypeCode.API.equals(declaration.target().resourceTypeCode())) {
                reason = REASON_CROSS_OWNER;
            } else if (sourceId == null || targetId == null) {
                reason = REASON_RESOURCE_MISSING;
            } else if (Objects.equals(sourceId, targetId)) {
                reason = REASON_SELF_DEPENDENCY;
            } else {
                if (declaration.sourceOperationCode() != null) {
                    trigger = operationIds.get(new OperationKey(sourceType.value(), declaration.sourceOperationCode()));
                    if (trigger == null) reason = REASON_OPERATION_INVALID;
                }
                for (String code : declaration.requiredOperationCodes()) {
                    Long requiredId = operationIds.get(new OperationKey(targetType.value(), code));
                    if (requiredId == null) reason = REASON_OPERATION_INVALID;
                    else required.add(requiredId);
                }
                if (required.isEmpty()) reason = REASON_OPERATION_INVALID;
                if (reason == null && !graph.add(sourceId, targetId)) reason = REASON_CYCLE;
            }
            if (reason != null) {
                resolutions.add(new Resolution(declaration, reason, List.of()));
                continue;
            }
            List<Edge> edges = new ArrayList<>(required.size());
            for (Long requiredId : required) {
                edges.add(new Edge(sourceId, targetId, trigger, requiredId));
            }
            resolutions.add(new Resolution(declaration, null, edges));
            Set<Long> mergedRequired = merged.computeIfAbsent(new EdgeKey(sourceId, targetId, trigger),
                    ignored -> new LinkedHashSet<>());
            edges.forEach(edge -> mergedRequired.add(edge.requiredOperationId()));
        }
        List<Edge> resultEdges = new ArrayList<>();
        merged.forEach((key, requiredIds) -> {
            for (Long requiredId : requiredIds) {
                resultEdges.add(new Edge(key.source(), key.target(), key.trigger(), requiredId));
            }
        });
        return new Result(List.copyOf(resolutions), List.copyOf(resultEdges));
    }

    /** 编译边 → 资源级邻接（每条目标操作一行，同资源对的多行折并为一个邻接项）。 */
    private static Map<Long, Set<Long>> adjacency(List<Edge> edges) {
        Map<Long, Set<Long>> adjacency = new LinkedHashMap<>();
        for (Edge edge : edges) {
            adjacency.computeIfAbsent(edge.sourceId(), ignored -> new LinkedHashSet<>()).add(edge.targetId());
        }
        return adjacency;
    }

    private boolean ownedBy(String service, TypeInfo type) {
        return type.owner() != null && !type.owner().isBlank()
                && !LocalProjectionOwner.isLocalOwner(type.owner()) && type.owner().equals(service);
    }
}
