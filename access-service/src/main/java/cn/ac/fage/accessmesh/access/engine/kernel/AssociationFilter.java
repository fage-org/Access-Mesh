package cn.ac.fage.accessmesh.access.engine.kernel;

import cn.ac.fage.accessmesh.access.resource.dto.req.ResourceResolveRequest;
import cn.ac.fage.accessmesh.access.resource.entity.ResourceEntity;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceAssociationDomainService;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceAssociationRuntime;
import cn.ac.fage.accessmesh.access.type.service.domain.ResourceAssociationDeclaration.Mode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 共享内核组件⑤：专属（EXCLUSIVE）与通用（SHARED）资源关系的上下文过滤。
 * <p>
 * 只在请求携带主资源上下文（{@link ParentRequirement}）且相关类型声明了关联时参与：
 * 带主上下文的目标在类型级判定之前核验实际目标的关系适用性，避免类型级授权短路放过
 * 不存在、已停用或跨归属的对象；阶段候选在条件与互斥求值之前按同一口径过滤。
 * 无主上下文、类型未声明关联与准入阶段保持各自语义，不进入本组件。
 * 关系目录每次执行新鲜读取，不缓存。
 * </p>
 */
public final class AssociationFilter {
    private final ResourceAssociationDomainService associations;
    private final FactStore facts;

    public AssociationFilter(ResourceAssociationDomainService associations, FactStore facts) {
        this.associations = Objects.requireNonNull(associations);
        this.facts = Objects.requireNonNull(facts);
    }

    /**
     * 主资源上下文的关系目录。返回 null 表示没有声明关联的类型（或请求不带主上下文），
     * 此时全部事实按原语义处理。
     *
     * @param parent 主资源上下文
     * @param types  本次可能涉及的资源类型值
     */
    public ResourceAssociationRuntime.Context context(RunContext run, ParentRequirement parent, Set<Integer> types) {
        if (parent == null) return null;
        RunContext.Memory memory = run.memory();
        Set<Integer> missing = new LinkedHashSet<>(types);
        missing.removeAll(memory.associationTypesLoaded);
        if (!missing.isEmpty()) {
            memory.associationRules.putAll(associations.runtimeTypes(run.tenantId(), missing));
            memory.associationTypesLoaded.addAll(missing);
        }
        if (memory.associationRules.isEmpty()) return null;
        // 关系目录追加装载后，按旧目录算出的上下文已过期（适用类型可能扩大），重建
        Integer knownRules = memory.associationContextRuleCounts.get(parent);
        if (knownRules != null && knownRules != memory.associationRules.size()) {
            memory.associationContexts.remove(parent);
        }
        ResourceAssociationRuntime.Context context = memory.associationContexts.computeIfAbsent(parent, ignored -> {
            Long id;
            if (parent.resource() instanceof ByEntityId entity) {
                id = entity.entityId();
            } else {
                ByCode code = (ByCode) parent.resource();
                var request = new ResourceResolveRequest(parent.resourceTypeCode(), code.code(), code.codeType(), code.domainCode());
                id = facts.resolveResources(run, List.of(request)).get(request.toKey());
            }
            return associations.runtimeContext(run.tenantId(), parent.resourceTypeCode(), id, memory.associationRules);
        });
        memory.associationContextRuleCounts.put(parent, memory.associationRules.size());
        return context;
    }

    /** 关系目录内的资源（按主资源上下文隔离记忆，仅加载缺失的 ID）；不存在的 ID 不出现在结果中。 */
    public Map<Long, ResourceEntity> resources(RunContext run, ParentRequirement parent,
                                               ResourceAssociationRuntime.Context context, Set<Long> ids) {
        if (ids.isEmpty()) return Map.of();
        RunContext.Memory memory = run.memory();
        Set<Long> loaded = memory.associationResourcesLoaded.computeIfAbsent(parent, ignored -> new LinkedHashSet<>());
        Map<Long, ResourceEntity> stored = memory.associationResources.computeIfAbsent(parent, ignored -> new LinkedHashMap<>());
        Set<Long> missing = new LinkedHashSet<>(ids);
        missing.removeAll(loaded);
        if (!missing.isEmpty()) {
            stored.putAll(associations.runtimeResources(run.tenantId(), context, missing));
            loaded.addAll(missing);
        }
        Map<Long, ResourceEntity> result = new LinkedHashMap<>();
        ids.forEach(id -> {
            if (stored.containsKey(id)) result.put(id, stored.get(id));
        });
        return Map.copyOf(result);
    }

    /** 批量预热某主资源上下文下候选事实涉及的关系目录与关联资源，供后续逐目标 {@link #filter} 零 DB 过滤。 */
    public void preload(RunContext run, ParentRequirement parent, List<GrantFact> factsList) {
        if (parent == null || factsList.isEmpty()) return;
        Set<Integer> types = factsList.stream().map(GrantFact::resourceType).filter(Objects::nonNull)
            .collect(Collectors.toSet());
        var context = context(run, parent, types);
        if (context == null) return;
        Set<Long> ids = factsList.stream().filter(f -> context.related(f.resourceType()) && f.resourceEntityId() != null)
            .map(GrantFact::resourceEntityId).collect(Collectors.toSet());
        resources(run, parent, context, ids);
    }

    /**
     * 阶段候选的关系适用性过滤：与主上下文无关的类型原样保留；相关类型只保留
     * 「类型可关联」且对象（或整类 scopeAll）落在当前主资源有效归属内的事实。
     */
    public List<GrantFact> filter(RunContext run, ParentRequirement parent, List<GrantFact> factsList) {
        if (parent == null || factsList.isEmpty()) return factsList;
        Set<Integer> types = factsList.stream().map(GrantFact::resourceType).filter(Objects::nonNull)
            .collect(Collectors.toSet());
        var context = context(run, parent, types);
        if (context == null) return factsList;
        Set<Long> ids = factsList.stream().filter(f -> context.related(f.resourceType()) && f.resourceEntityId() != null)
            .map(GrantFact::resourceEntityId).collect(Collectors.toSet());
        var allowed = resources(run, parent, context, ids);
        return factsList.stream().filter(f -> !context.related(f.resourceType()) || context.applicable(f.resourceType())
            && (Boolean.TRUE.equals(f.scopeAll()) || f.resourceEntityId() != null && allowed.containsKey(f.resourceEntityId())
                && Objects.equals(allowed.get(f.resourceEntityId()).getResourceType(), f.resourceType()))).toList();
    }

    /** 相关类型的判定面祖先闭包：在停用、软删、异类型节点处停止；EXCLUSIVE 另在不同主资源归属处停止。 */
    public Map<Long, Set<Long>> ancestorClosures(RunContext run, ResourceAssociationRuntime.Context context, Set<Long> ids) {
        var result = associations.relatedAncestorClosures(run.tenantId(), context, ids);
        run.budget().closures(result.values().stream().mapToLong(Set::size).sum());
        return result;
    }

    /**
     * 带主上下文的目标核验：返回其中不适用的子句——目标资源不存在、不在当前主资源的有效归属内，
     * 或对象类型与子句操作的类型不配对。被排除的子句不进入任何判定阶段。
     */
    public Set<TargetClause> inapplicableTargets(RunContext run, ParentRequirement parent,
                                                 ResourceAssociationRuntime.Context context, Set<TargetClause> related) {
        if (related.isEmpty()) return Set.of();
        List<ResourceResolveRequest> requested = related.stream().filter(c -> c.resource() instanceof ByCode)
            .map(c -> resourceRequest(c.operation(), (ByCode) c.resource())).toList();
        var resolved = facts.resolveResources(run, requested);
        Map<String, Integer> typeValues = facts.resolveTypes(run, related.stream()
            .map(c -> c.operation().resourceTypeCode()).collect(Collectors.toSet()));
        Map<TargetClause, Long> ids = new LinkedHashMap<>();
        related.forEach(c -> ids.put(c, c.resource() instanceof ByEntityId entity ? entity.entityId()
            : resolved.get(resourceRequest(c.operation(), (ByCode) c.resource()).toKey())));
        var allowed = resources(run, parent, context, ids.values().stream().filter(Objects::nonNull)
            .collect(Collectors.toSet()));
        Set<TargetClause> excluded = new LinkedHashSet<>();
        related.forEach(c -> {
            Long id = ids.get(c);
            Integer type = typeValues.get(c.operation().resourceTypeCode());
            if (id == null || !allowed.containsKey(id)
                || !Objects.equals(allowed.get(id).getResourceType(), type)) {
                excluded.add(c);
            }
        });
        return excluded;
    }

    private static ResourceResolveRequest resourceRequest(TypeOperation operation, ByCode code) {
        return new ResourceResolveRequest(operation.resourceTypeCode(), code.code(), code.codeType(), code.domainCode());
    }

    /** EXCLUSIVE 类型的有效对象：整类授权在该主资源下实际可操作的范围，全量读取、不截断。 */
    public void prepareExclusiveScopes(RunContext run, ParentRequirement parent,
                                       ResourceAssociationRuntime.Context context, List<GrantFact> kept) {
        Set<Integer> types = kept.stream().filter(f -> Boolean.TRUE.equals(f.scopeAll()) && context.related(f.resourceType())
                && context.types().get(f.resourceType()).mode() == Mode.EXCLUSIVE)
            .map(GrantFact::resourceType).collect(Collectors.toSet());
        if (types.isEmpty()) return;
        Map<Integer, List<ResourceDescription>> result = new LinkedHashMap<>();
        types.forEach(type -> result.put(type, new ArrayList<>()));
        var rows = associations.exclusiveScope(run.tenantId(), context, types);
        run.budget().outputs(rows.size());
        rows.forEach(row -> result.get(row.getResourceType()).add(ResourceDescription.from(row)));
        result.replaceAll((type, values) -> List.copyOf(values));
        run.memory().exclusiveScopes.computeIfAbsent(parent, ignored -> new LinkedHashMap<>()).putAll(result);
    }

    /** 已装载的专属范围（须先 {@link #prepareExclusiveScopes}）。 */
    public Map<Integer, List<ResourceDescription>> exclusiveScopes(RunContext run, ParentRequirement parent,
                                                                   List<GrantFact> kept) {
        Map<Integer, List<ResourceDescription>> stored = run.memory().exclusiveScopes.get(parent);
        if (stored == null || stored.isEmpty()) return Map.of();
        Map<Integer, List<ResourceDescription>> result = new LinkedHashMap<>();
        kept.stream().filter(f -> Boolean.TRUE.equals(f.scopeAll())).map(GrantFact::resourceType).distinct()
            .forEach(type -> {
                var rows = stored.get(type);
                if (rows != null) result.put(type, rows);
            });
        return Map.copyOf(result);
    }
}
