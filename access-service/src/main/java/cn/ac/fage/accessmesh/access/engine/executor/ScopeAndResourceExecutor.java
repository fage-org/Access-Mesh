package cn.ac.fage.accessmesh.access.engine.executor;

import cn.ac.fage.accessmesh.access.engine.executor.ScopeResult.ScopeStatus;
import cn.ac.fage.accessmesh.access.engine.kernel.AssociationFilter;
import cn.ac.fage.accessmesh.access.engine.kernel.CallerContext;
import cn.ac.fage.accessmesh.access.engine.kernel.CollectionStatus;
import cn.ac.fage.accessmesh.access.engine.kernel.DecisionCore;
import cn.ac.fage.accessmesh.access.engine.kernel.Descriptions;
import cn.ac.fage.accessmesh.access.engine.kernel.EffectiveOperationEntry;
import cn.ac.fage.accessmesh.access.engine.kernel.EngineKernel;
import cn.ac.fage.accessmesh.access.engine.kernel.FactStore;
import cn.ac.fage.accessmesh.access.engine.kernel.GrantFact;
import cn.ac.fage.accessmesh.access.engine.kernel.OperationCatalog;
import cn.ac.fage.accessmesh.access.engine.kernel.OperationDefinition;
import cn.ac.fage.accessmesh.access.engine.kernel.PresentationEntry;
import cn.ac.fage.accessmesh.access.engine.kernel.PresentationEntry.Derivation;
import cn.ac.fage.accessmesh.access.engine.kernel.PresentationExpansion;
import cn.ac.fage.accessmesh.access.engine.kernel.PolicyEvaluator;
import cn.ac.fage.accessmesh.access.engine.kernel.QueryEngineMetrics.SelectionKind;
import cn.ac.fage.accessmesh.access.engine.kernel.QueryEngineMetrics.StageOutcome;
import cn.ac.fage.accessmesh.access.engine.kernel.ReadMode;
import cn.ac.fage.accessmesh.access.engine.kernel.ResourceDescription;
import cn.ac.fage.accessmesh.access.engine.kernel.RoleDescription;
import cn.ac.fage.accessmesh.access.engine.kernel.RunContext;
import cn.ac.fage.accessmesh.access.engine.kernel.RunContext.AuthorizationStage;
import cn.ac.fage.accessmesh.access.engine.kernel.Stage;
import cn.ac.fage.accessmesh.access.engine.kernel.TypeOperation;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceAssociationRuntime.Context;
import cn.ac.fage.accessmesh.perm.common.enums.ScopeMode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 范围与资源执行器：薄语义层，回答「主体持有哪些授权、在某个主资源下能操作到什么范围」。
 * <p>
 * 三个入口各管一件事，读取来源与是否评估在入口上焊死：
 * {@link #listAccessibleResources} 评估后的可访问资源清单（固定读快照）；
 * {@link #queryScopes} 主资源上下文下的数据范围（父权限判定与范围授权同源读取）；
 * {@link #listRawFacts} 不评估的原始授权行（读取来源必须显式给出）。
 * 本类是 {@code ROLE_PERM_SNAPSHOT} 的唯一消费方；阶段算法在 {@link DecisionCore}，
 * 数据读取全部经 {@link FactStore}。
 * </p>
 */
public final class ScopeAndResourceExecutor {
    private static final String RESOURCES_ROOT = "resources";
    private static final String SCOPES_ROOT = "scopes";
    private static final String RAW_ROOT = "rawFacts";

    private final EngineKernel kernel;
    private final FactStore facts;
    private final AssociationFilter associations;

    public ScopeAndResourceExecutor(EngineKernel kernel) {
        this.kernel = Objects.requireNonNull(kernel);
        this.facts = kernel.facts();
        this.associations = kernel.associations();
    }

    /**
     * 主体的可访问资源清单（服务 {@code auth/query-resources}、有效权限视图、菜单派生）。
     * 完整清单评估完成后才交给调用方筛选；展示展开只派生展示行，不改变评估结果。
     *
     * @param request 清单请求
     * @return 保留事实、展示投影、有效操作投影与描述块
     */
    public ResourceListResult listAccessibleResources(ResourceListRequest request) {
        ExecutorRequests.require(request, "request 不能为空");
        return kernel.execute(request.tenantId(), request.subject(), request.callerContext(), run -> {
            run.authorizationStage(AuthorizationStage.FACT_COLLECTION);
            run.registerRoots(List.of(RESOURCES_ROOT));
            run.budget().input(1, 1);
            if (run.roles().isEmpty()) {
                run.stage(SelectionKind.GRANT_LIST, Stage.GRANT_LIST, StageOutcome.SKIPPED_NO_ROLE);
                return new ResourceListResult(run.executionId(), run.evaluatedAt(), CollectionStatus.NO_ROLE,
                    List.of(), List.of(), List.of(), Descriptions.empty(), Map.of());
            }
            List<GrantFact> raw = facts.listGrants(run, ReadMode.CACHED_SNAPSHOT);
            run.budget().candidates(raw.size());
            PolicyEvaluator policies = run.policies();
            policies.preload(raw);
            PolicyEvaluator.Verdict verdict = policies.evaluate(raw);
            run.recordMutexEvidence(RunContext.rootEvidence(RESOURCES_ROOT), Stage.GRANT_LIST, verdict.triggeredRules());
            run.stage(SelectionKind.GRANT_LIST, Stage.GRANT_LIST, StageOutcome.COMPLETED);
            List<GrantFact> retained = verdict.retained();

            Set<Integer> types = types(raw);
            Map<Integer, OperationCatalog> catalogs = facts.catalogs(run, types);
            List<PresentationEntry> presentation = present(run, retained, request.expansion());
            List<EffectiveOperationEntry> effective = effectiveOperations(run, retained, presentation, catalogs);

            // 展开行的展示实体同样要有描述；展开不新增授权，角色集仍取自评估前的事实
            Set<Long> resourceIds = entities(raw);
            presentation.stream().map(PresentationEntry::displayedEntityId).filter(Objects::nonNull).forEach(resourceIds::add);
            Set<Long> roleIds = new LinkedHashSet<>();
            raw.stream().map(GrantFact::roleId).filter(Objects::nonNull).forEach(roleIds::add);
            Map<Long, ResourceDescription> resources = facts.resourceDescriptions(run, resourceIds);
            Map<Long, RoleDescription> roles = facts.roleDescriptions(run, roleIds);
            Map<Long, OperationDefinition> operations = new LinkedHashMap<>();
            catalogs.values().forEach(catalog -> operations.putAll(catalog.operations()));
            run.budget().outputs((long) resources.size() + roles.size() + operations.size());
            Descriptions descriptions = new Descriptions(resources, roles, operations, Map.of(), Map.of());
            return new ResourceListResult(run.executionId(), run.evaluatedAt(), status(raw, retained), retained,
                presentation, effective, descriptions, facts.typeCodes(run, types));
        });
    }

    /**
     * 主资源上下文下的数据范围（服务 {@code auth/query-scopes}）。
     * <p>
     * 先读一份授权数据，再用这同一份数据做两件事：判定主体在主资源上的父权限、收集范围授权。
     * 父权限不通过则整体拒绝、不收集范围；通过时，依赖父权限的子授权行只有在其父授权实际通过的
     * 范围内才计入，随后做关系适用性过滤与条件/权限互斥评估，最后按范围要求投影四态分组。
     * </p>
     *
     * @param request 范围查询请求
     * @return 整体状态、父操作命中摘要与每个范围要求的分组
     */
    public ScopeResult queryScopes(ScopeRequest request) {
        ExecutorRequests.require(request, "request 不能为空");
        return kernel.execute(request.tenantId(), request.subject(), request.callerContext(), run -> {
            run.authorizationStage(AuthorizationStage.FACT_COLLECTION);
            run.registerRoots(List.of(SCOPES_ROOT));
            run.budget().input(1, request.requirements().size() + 1);
            List<ScopeGroup> denied = request.requirements().stream().map(ScopeGroup::denied).toList();
            if (run.roles().isEmpty()) {
                run.stage(SelectionKind.GRANT_LIST, Stage.GRANT_LIST, StageOutcome.SKIPPED_NO_ROLE);
                return new ScopeResult(run.executionId(), run.evaluatedAt(), ScopeStatus.NO_ROLE, List.of(),
                    List.of(), List.of(), Descriptions.empty(), denied);
            }
            List<GrantFact> loaded = facts.listGrants(run, request.readMode());
            run.budget().candidates(loaded.size());
            // 父权限判定与范围授权取同一份清单：候选选择负责按阶段与主资源实体从中还原父候选。
            // 清单为空时主资源权限判定必不通过，直接整体拒绝，不再解析操作；非空时登记根项归属，
            // 使父权限互斥证据的 affected 字段准确指向 scopes
            DecisionCore.ParentVerdict parent;
            if (loaded.isEmpty()) {
                parent = DecisionCore.ParentVerdict.FAILED;
            } else {
                run.parentTrace(request.parent()).affect(SCOPES_ROOT);
                parent = run.decisions().parent(request.parent(), (scopeAll, parentEntityId, operationIds) -> loaded);
            }
            if (!parent.passed()) {
                run.stage(SelectionKind.GRANT_LIST, Stage.GRANT_LIST, StageOutcome.SKIPPED_PARENT_DENIED);
                return new ScopeResult(run.executionId(), run.evaluatedAt(), ScopeStatus.NO_PERMISSION, List.of(),
                    List.of(), List.of(), Descriptions.empty(), denied);
            }
            List<GrantFact> raw = associations.filter(run, request.parent(),
                DecisionCore.bind(loaded, parent.matchedPermissionIds()));
            PolicyEvaluator policies = run.policies();
            policies.preload(raw);
            PolicyEvaluator.Verdict verdict = policies.evaluate(raw);
            run.recordMutexEvidence(RunContext.rootEvidence(SCOPES_ROOT), Stage.GRANT_LIST, verdict.triggeredRules());
            run.stage(SelectionKind.GRANT_LIST, Stage.GRANT_LIST, StageOutcome.COMPLETED);
            List<GrantFact> retained = verdict.retained();

            // 范围要求的操作定义独立装载：主体在该类型下没有授权行时，范围操作仍须能解析出 DENIED
            Map<TypeOperation, OperationDefinition> requested = facts.resolveOperations(run, request.operations());
            Set<Integer> types = types(raw);
            requested.values().forEach(operation -> types.add(operation.resourceType()));
            Map<Integer, OperationCatalog> catalogs = facts.catalogs(run, types);
            // 整类授权在专属（EXCLUSIVE）类型下要收窄到主资源的有效对象，结果取自同一主资源上下文
            Context context = associations.context(run, request.parent(), types(raw));
            if (context != null) {
                associations.prepareExclusiveScopes(run, request.parent(), context, retained);
            }
            Map<Integer, List<ResourceDescription>> exclusiveScopes = associations.exclusiveScopes(
                run, request.parent(), retained);
            // 只装载命中范围要求的保留实例描述（范围投影不消费角色描述，免除无消费方的 abstract_role 查询）
            Set<Long> resourceIds = new LinkedHashSet<>();
            for (OperationDefinition target : requested.values()) {
                for (GrantFact fact : retained) {
                    if (!Boolean.TRUE.equals(fact.scopeAll()) && fact.resourceEntityId() != null
                        && covers(catalogs, fact, target)) {
                        resourceIds.add(fact.resourceEntityId());
                    }
                }
            }
            Map<Long, OperationDefinition> operations = new LinkedHashMap<>();
            catalogs.values().forEach(catalog -> operations.putAll(catalog.operations()));
            Map<Long, ResourceDescription> resources = facts.resourceDescriptions(run, resourceIds);
            run.budget().outputs((long) resources.size() + operations.size());
            Descriptions descriptions = new Descriptions(resources, Map.of(), operations, requested, exclusiveScopes);
            return new ScopeResult(run.executionId(), run.evaluatedAt(), ScopeStatus.GRANTED,
                parent.matchedOperationCodes(), raw, retained, descriptions,
                project(request.requirements(), raw, retained, requested, catalogs, descriptions));
        });
    }

    /**
     * 不评估的原始授权行（服务 {@code checkCanGrant}：转授资格只认存储形态的授权行）。
     *
     * @param request 原始行读取请求（读取来源显式给出）
     * @return 主体的原始授权行
     */
    public RawFactsResult listRawFacts(RawFactsRequest request) {
        ExecutorRequests.require(request, "request 不能为空");
        return kernel.execute(request.tenantId(), request.subject(), CallerContext.of(null), run -> {
            run.authorizationStage(AuthorizationStage.FACT_COLLECTION);
            run.registerRoots(List.of(RAW_ROOT));
            run.budget().input(1, 1);
            if (run.roles().isEmpty()) {
                run.stage(SelectionKind.GRANT_LIST, Stage.GRANT_LIST, StageOutcome.SKIPPED_NO_ROLE);
                return new RawFactsResult(run.executionId(), run.evaluatedAt(), CollectionStatus.NO_ROLE, List.of());
            }
            List<GrantFact> raw = facts.listGrants(run, request.readMode());
            run.budget().candidates(raw.size());
            // 不评估、不改写：条件引用不一致的行原样返回，只留存储损坏诊断
            PolicyEvaluator.diagnose(run.tenantId(), raw);
            run.stage(SelectionKind.GRANT_LIST, Stage.GRANT_LIST, StageOutcome.COMPLETED);
            return new RawFactsResult(run.executionId(), run.evaluatedAt(), status(raw, raw), raw);
        });
    }

    // ===== 投影 =====

    /** 聚合状态：有保留事实为 PRESENT；否则有候选为 FILTERED_EMPTY，无候选为 NO_MATCH。 */
    private static CollectionStatus status(List<GrantFact> raw, List<GrantFact> retained) {
        if (!retained.isEmpty()) return CollectionStatus.PRESENT;
        return raw.isEmpty() ? CollectionStatus.NO_MATCH : CollectionStatus.FILTERED_EMPTY;
    }

    private static Set<Integer> types(List<GrantFact> factsList) {
        Set<Integer> types = new LinkedHashSet<>();
        factsList.stream().map(GrantFact::resourceType).filter(Objects::nonNull).forEach(types::add);
        return types;
    }

    /** 实例授权行指向的资源实体 ID（整类授权行不定位实例，不在此列）。 */
    private static Set<Long> entities(List<GrantFact> factsList) {
        Set<Long> ids = new LinkedHashSet<>();
        factsList.stream().filter(f -> !Boolean.TRUE.equals(f.scopeAll())).map(GrantFact::resourceEntityId)
            .filter(Objects::nonNull).forEach(ids::add);
        return ids;
    }

    /**
     * 展示投影：每条保留事实先出一条 ORIGINAL 行；请求展开时，实例授权再按展示方向派生
     * 父/子实例的展示行（派生行引用同一授权，不新增授权）。
     */
    private List<PresentationEntry> present(RunContext run, List<GrantFact> kept, PresentationExpansion expansion) {
        Set<Long> parents = new LinkedHashSet<>();
        Set<Long> children = new LinkedHashSet<>();
        for (GrantFact fact : kept) {
            if (fact.resourceEntityId() == null || Boolean.TRUE.equals(fact.scopeAll())) continue;
            if (expansion.parents()) parents.add(fact.resourceEntityId());
            if (expansion.children()) children.add(fact.resourceEntityId());
        }
        Map<Long, Set<Long>> ancestors = facts.ancestorClosures(run, parents);
        Map<Long, Set<Long>> descendants = facts.descendantClosures(run, children);
        Set<PresentationEntry> entries = new LinkedHashSet<>();
        for (GrantFact fact : kept) {
            run.budget().checkpoint();
            Long id = fact.resourceEntityId();
            run.budget().outputs(1);
            entries.add(new PresentationEntry(fact.permissionId(), fact.roleId(), id, Derivation.ORIGINAL));
            if (id == null || Boolean.TRUE.equals(fact.scopeAll())) continue;
            if (expansion.parents()) {
                ancestors.getOrDefault(id, Set.of()).stream().filter(parent -> !id.equals(parent)).sorted().forEach(parent -> {
                    run.budget().outputs(1);
                    entries.add(new PresentationEntry(fact.permissionId(), fact.roleId(), parent, Derivation.PARENT));
                });
            }
            if (expansion.children()) {
                descendants.getOrDefault(id, Set.of()).stream().sorted().forEach(child -> {
                    run.budget().outputs(1);
                    entries.add(new PresentationEntry(fact.permissionId(), fact.roleId(), child, Derivation.CHILD));
                });
            }
        }
        return List.copyOf(entries);
    }

    /** 有效操作投影：保留事实经操作目录的传递覆盖展开，条目顺序跟随展示投影与目录装载顺序。 */
    private static List<EffectiveOperationEntry> effectiveOperations(RunContext run, List<GrantFact> kept,
                                                                     List<PresentationEntry> presentation,
                                                                     Map<Integer, OperationCatalog> catalogs) {
        Map<Long, GrantFact> sources = new LinkedHashMap<>();
        kept.forEach(fact -> sources.putIfAbsent(fact.permissionId(), fact));
        List<EffectiveOperationEntry> result = new ArrayList<>();
        for (PresentationEntry entry : presentation) {
            run.budget().checkpoint();
            GrantFact fact = sources.get(entry.sourcePermissionId());
            OperationCatalog catalog = fact.resourceType() == null ? null : catalogs.get(fact.resourceType());
            if (catalog == null || fact.operationPermissionId() == null) continue;
            OperationDefinition granted = catalog.operations().get(fact.operationPermissionId());
            if (granted == null) continue;
            for (Long coveredId : catalog.covers().getOrDefault(granted.id(), Set.of())) {
                OperationDefinition covered = catalog.operations().get(coveredId);
                if (covered == null) continue;
                // 覆盖标记只落在源资源自身的覆盖行上；父/子展示行保留其派生方向
                Derivation derivation = entry.derivation() == Derivation.ORIGINAL && !Objects.equals(granted.id(), coveredId)
                    ? Derivation.OPERATION_COVERAGE : entry.derivation();
                run.budget().outputs(1);
                result.add(new EffectiveOperationEntry(fact.permissionId(), fact.roleId(), entry.displayedEntityId(),
                    derivation, fact.resourceType(), granted.id(), granted.code(), covered.code(), coveredId));
            }
        }
        return List.copyOf(result);
    }

    /** 范围四态：先看评估前是否有授权覆盖该范围操作（无=DENIED），再看评估后保留的授权落到哪一态。 */
    private static List<ScopeGroup> project(List<TypeOperation> requirements, List<GrantFact> raw,
                                            List<GrantFact> retained, Map<TypeOperation, OperationDefinition> requested,
                                            Map<Integer, OperationCatalog> catalogs, Descriptions descriptions) {
        return requirements.stream().map(requirement -> {
            OperationDefinition target = requested.get(requirement);
            if (target == null || raw.stream().noneMatch(fact -> covers(catalogs, fact, target))) {
                return ScopeGroup.denied(requirement);
            }
            List<GrantFact> covered = retained.stream().filter(fact -> covers(catalogs, fact, target)).toList();
            if (covered.stream().anyMatch(fact -> Boolean.TRUE.equals(fact.scopeAll()) && fact.resourceEntityId() == null)) {
                List<ResourceDescription> scoped = descriptions.exclusiveScopes().get(target.resourceType());
                if (scoped != null) {
                    return new ScopeGroup(requirement, scoped.isEmpty() ? ScopeMode.EMPTY : ScopeMode.INSTANCE,
                        scoped.stream().map(row -> new ScopeGroup.ScopeItem(row.code(), row.codeType(), row.name())).toList());
                }
                return new ScopeGroup(requirement, ScopeMode.ALL, List.of());
            }
            Map<ResourceKey, ScopeGroup.ScopeItem> items = new LinkedHashMap<>();
            for (GrantFact fact : covered) {
                if (fact.resourceEntityId() == null) continue;
                ResourceDescription resource = descriptions.resources().get(fact.resourceEntityId());
                if (resource == null || !Objects.equals(resource.resourceType(), target.resourceType())) continue;
                items.putIfAbsent(new ResourceKey(resource.codeType(), resource.code()),
                    new ScopeGroup.ScopeItem(resource.code(), resource.codeType(), resource.name()));
            }
            return new ScopeGroup(requirement, items.isEmpty() ? ScopeMode.EMPTY : ScopeMode.INSTANCE,
                List.copyOf(items.values()));
        }).toList();
    }

    /** 覆盖判定与判定面同口径：授权行的操作传递覆盖目标操作。 */
    private static boolean covers(Map<Integer, OperationCatalog> catalogs, GrantFact fact, OperationDefinition target) {
        if (!Objects.equals(fact.resourceType(), target.resourceType()) || fact.operationPermissionId() == null) {
            return false;
        }
        OperationCatalog catalog = catalogs.get(fact.resourceType());
        return catalog != null && catalog.covers(fact.operationPermissionId(), target.id());
    }

    private record ResourceKey(String codeType, String code) {}
}
