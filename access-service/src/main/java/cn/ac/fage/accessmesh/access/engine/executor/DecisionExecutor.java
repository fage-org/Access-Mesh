package cn.ac.fage.accessmesh.access.engine.executor;

import cn.ac.fage.accessmesh.access.engine.kernel.AssociationFilter;
import cn.ac.fage.accessmesh.access.engine.kernel.ByCode;
import cn.ac.fage.accessmesh.access.engine.kernel.ByEntityId;
import cn.ac.fage.accessmesh.access.engine.kernel.CandidateSelector.Clause;
import cn.ac.fage.accessmesh.access.engine.kernel.DecisionCore;
import cn.ac.fage.accessmesh.access.engine.kernel.DecisionCore.Evaluation;
import cn.ac.fage.accessmesh.access.engine.kernel.DenyReason;
import cn.ac.fage.accessmesh.access.engine.kernel.EngineKernel;
import cn.ac.fage.accessmesh.access.engine.kernel.FactStore;
import cn.ac.fage.accessmesh.access.engine.kernel.GrantFact;
import cn.ac.fage.accessmesh.access.engine.kernel.OperationCatalog;
import cn.ac.fage.accessmesh.access.engine.kernel.OperationDefinition;
import cn.ac.fage.accessmesh.access.engine.kernel.ParentRequirement;
import cn.ac.fage.accessmesh.access.engine.kernel.PolicyEvaluator;
import cn.ac.fage.accessmesh.access.engine.kernel.QueryEngineMetrics.SelectionKind;
import cn.ac.fage.accessmesh.access.engine.kernel.QueryEngineMetrics.StageOutcome;
import cn.ac.fage.accessmesh.access.engine.kernel.ResourceContext;
import cn.ac.fage.accessmesh.access.engine.kernel.RunContext;
import cn.ac.fage.accessmesh.access.engine.kernel.RunContext.AuthorizationStage;
import cn.ac.fage.accessmesh.access.engine.kernel.Stage;
import cn.ac.fage.accessmesh.access.engine.kernel.StageFacts;
import cn.ac.fage.accessmesh.access.engine.kernel.TargetClause;
import cn.ac.fage.accessmesh.access.engine.kernel.TypeOperation;
import cn.ac.fage.accessmesh.access.resource.dto.req.ResourceResolveKey;
import cn.ac.fage.accessmesh.access.resource.dto.req.ResourceResolveRequest;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceAssociationRuntime.Context;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 判定执行器：薄语义层，只回答「主体能否对目标做操作」。
 * <p>
 * 入口服务 {@code QueryGate}（管理面单点门禁与批量拒绝集合）、{@code auth/check}、
 * {@code auth/batch-check}。一次请求内的全部目标共享主体解析、类型与操作解析、授权行装载与
 * 条件规则装载；每个目标独立成判（一个目标的退化输入不影响同批其他目标）。阶段算法在
 * {@link DecisionCore}，数据读取全部经 {@link FactStore}，本类不含缓存与角色解析逻辑。
 * </p>
 */
public final class DecisionExecutor {
    private final EngineKernel kernel;
    private final FactStore facts;
    private final AssociationFilter associations;

    public DecisionExecutor(EngineKernel kernel) {
        this.kernel = Objects.requireNonNull(kernel);
        this.facts = kernel.facts();
        this.associations = kernel.associations();
    }

    /**
     * 判定一批目标。结构错误零权限 I/O 拒绝；技术故障抛 {@code QueryExecutionException}，
     * 不伪装成拒绝或半批结果。空目标不打开运行态。
     *
     * @param request 判定请求
     * @return 每个目标的判定结果（保持请求顺序）
     */
    public DecisionBatchResult check(DecisionRequest request) {
        ExecutorRequests.require(request, "request 不能为空");
        List<DecisionTarget> targets = request.targets();
        if (targets.isEmpty()) {
            // 空目标短路同样先完成请求头结构校验（零权限 I/O），不放行非法 tenantId/subject/context
            EngineKernel.validate(request.tenantId(), request.subject(), request.callerContext());
            return new DecisionBatchResult(UUID.randomUUID().toString(), kernel.timestamp(), Map.of());
        }
        return kernel.execute(request.tenantId(), request.subject(), request.callerContext(), run -> {
            run.authorizationStage(AuthorizationStage.FINAL_DECISION);
            run.registerRoots(targets.stream().map(DecisionTarget::key).toList());
            run.budget().input(targets.size(), selectionCount(targets));
            return decide(run, targets);
        });
    }

    /** 输入规模观测：全部目标的子句数＋共享父要求的父操作数（同值父要求按值只计一次）。 */
    private static long selectionCount(List<DecisionTarget> targets) {
        long clauses = targets.stream().mapToLong(target -> target.clauses().size()).sum();
        Map<ParentRequirement, Integer> parents = new LinkedHashMap<>();
        targets.forEach(target -> {
            if (target.parentContext() != null) {
                parents.putIfAbsent(target.parentContext(), target.parentContext().operationCodes().size());
            }
        });
        return clauses + parents.values().stream().mapToLong(Integer::longValue).sum();
    }

    private DecisionBatchResult decide(RunContext run, List<DecisionTarget> targets) {
        DecisionCore core = run.decisions();
        Map<DecisionTarget, Evaluation> evaluations = new LinkedHashMap<>();
        targets.forEach(target -> evaluations.put(target, core.evaluation(!target.typeOnly(), true,
            target.parentContext(), RunContext.rootEvidence(target.key()))));
        Map<String, DecisionOutcome> outcomes = new LinkedHashMap<>();
        if (run.roles().isEmpty()) {
            targets.forEach(target -> {
                emitStages(run, target, evaluations.get(target), true);
                outcomes.put(target.key(), outcome(run, target, evaluations.get(target), DenyReason.NO_ROLE));
            });
            return new DecisionBatchResult(run.executionId(), run.evaluatedAt(), outcomes);
        }
        Map<TypeOperation, ResolvedOperation> operations = prepareOperations(run, targets);
        AssociationTargets association = prepareAssociationTargets(run, targets, operations, evaluations);
        processTypeGrantStage(run, core, targets, operations, association, evaluations);
        processInstanceStage(run, core, targets, operations, association, evaluations);
        targets.forEach(target -> {
            emitStages(run, target, evaluations.get(target), false);
            outcomes.put(target.key(), outcome(run, target, evaluations.get(target), evaluations.get(target).reason()));
        });
        return new DecisionBatchResult(run.executionId(), run.evaluatedAt(), outcomes);
    }

    /** 拒绝原因为 null 即允许；拒绝时沿用阶段算法给出的原因（无角色时由调用方指定 NO_ROLE）。 */
    private static DecisionOutcome outcome(RunContext run, DecisionTarget target, Evaluation evaluation,
                                           DenyReason reason) {
        boolean allowed = reason == null;
        return new DecisionOutcome(target.key(), allowed, allowed ? null : reason, evaluation.matchedRoleIds(),
            evaluation.matchedPermissionIds(), evaluation.conditionEvaluated(),
            target.includeExplain() ? explain(run, evaluation) : null);
    }

    /** 阶段终态打点：打点集合＝该目标的适用阶段，实际执行与短路由终态对齐（跳过不记 COMPLETED）。 */
    private static void emitStages(RunContext run, DecisionTarget target, Evaluation evaluation, boolean noRole) {
        SelectionKind selection = target.typeOnly() ? SelectionKind.TYPE_LEVEL : SelectionKind.TARGET_SET;
        run.stage(selection, Stage.TYPE_GRANT, noRole ? StageOutcome.SKIPPED_NO_ROLE : StageOutcome.COMPLETED);
        if (!target.typeOnly()) {
            run.stage(selection, Stage.INSTANCE, noRole ? StageOutcome.SKIPPED_NO_ROLE
                : evaluation.shortCircuited() ? StageOutcome.SKIPPED_SUFFICIENT_DECISION : StageOutcome.COMPLETED);
        }
    }

    /** 诊断轨迹只解释本次实际执行：不重新评估条件，也不补跑被跳过的阶段。 */
    private static DecisionExplain explain(RunContext run, Evaluation evaluation) {
        List<DecisionExplain.StageTrace> stages = evaluation.stageFacts().stream()
            .map(stage -> new DecisionExplain.StageTrace(stage.stage(), stage.rawAfterContext(),
                stage.retainedAfterEvaluation(), evaluation.mutexHits().getOrDefault(stage.stage(), List.of())))
            .toList();
        DecisionExplain.ParentTrace parent = null;
        RunContext.ParentTrace trace = evaluation.parentTrace();
        if (trace != null && evaluation.parent() != null) {
            parent = new DecisionExplain.ParentTrace(trace.unitId(), List.copyOf(trace.affectedRootKeys()),
                evaluation.parent().passed(), List.copyOf(evaluation.parent().matchedPermissionIds()),
                evaluation.parent().matchedOperationCodes());
        }
        return new DecisionExplain(run.subjectResolution(), List.copyOf(run.roles()), run.roleMutexHits(),
            stages, parent);
    }

    // ===== 操作解析与关联核验 =====

    /** 已解析的目标操作：资源类型、类型码 + 能命中它的授权操作 ID 集合（含自身，按蕴含边闭包展开）。 */
    private record ResolvedOperation(int type, String typeCode, Set<Long> operationIds) {
        ResolvedOperation { operationIds = Set.copyOf(operationIds); }
    }

    /**
     * 候选配对子句及其被访问资源（条件 {@code resource.*} 的绑定来源，T-ACCESS-175）。
     *
     * @param clause   候选配对
     * @param typeCode 被访问资源的类型码（子句操作所属类型）
     * @param code     业务编码定位的子句直接给出；实体 ID 定位的子句由 {@code entityId} 延后解析
     * @param entityId 实体 ID 定位的子句的被访问实体；其余为 null
     */
    private record ScopedClause(Clause clause, String typeCode, String code, Long entityId) {
        AccessedResource accessed() {
            return new AccessedResource(typeCode, code, entityId);
        }
    }

    /** 一个被访问资源：同一目标内同资源的子句归为一组，共用一个条件求值上下文。 */
    private record AccessedResource(String typeCode, String code, Long entityId) {
        /** 类型级目标没有具体资源（编码与实体皆空）：只绑定类型码，{@code resource.code} 留空。 */
        ResourceContext resource(Map<Long, String> codesByEntity) {
            if (code != null) {
                return new ResourceContext(typeCode, code);
            }
            String resolved = entityId == null ? null : codesByEntity.get(entityId);
            return new ResourceContext(typeCode, resolved);
        }
    }

    /** 一个被访问资源分组完成父绑定后的原始候选。 */
    private record GroupRaw(AccessedResource accessed, List<GrantFact> raw) {}

    /** 覆盖关系与准入口径一致：复用请求内新鲜操作目录，覆盖目标操作的操作 ID 集合按蕴含边闭包展开。 */
    private Map<TypeOperation, ResolvedOperation> prepareOperations(RunContext run, List<DecisionTarget> targets) {
        Set<TypeOperation> keys = new LinkedHashSet<>();
        targets.forEach(target -> target.clauses().forEach(clause -> keys.add(clause.operation())));
        Map<TypeOperation, OperationDefinition> definitions = facts.resolveOperations(run, keys);
        Set<Integer> types = new LinkedHashSet<>();
        definitions.values().forEach(op -> types.add(op.resourceType()));
        Map<Integer, OperationCatalog> catalogs = facts.catalogs(run, types);
        Map<TypeOperation, ResolvedOperation> resolved = new LinkedHashMap<>();
        definitions.forEach((key, target) -> {
            OperationCatalog catalog = catalogs.get(target.resourceType());
            Set<Long> operationIds = catalog == null ? Set.of() : catalog.covering(target.id());
            if (!operationIds.isEmpty()) {
                resolved.put(key, new ResolvedOperation(target.resourceType(), key.resourceTypeCode(), operationIds));
            }
        });
        return Collections.unmodifiableMap(resolved);
    }

    /** 带主上下文目标的关系目录与核验结果；无主上下文的目标不查询目录，也没有被排除的子句。 */
    private record AssociationTargets(Map<ParentRequirement, Context> contexts,
                                      Map<DecisionTarget, Set<TargetClause>> excluded) {

        boolean related(DecisionTarget target, Integer type) {
            Context context = target.parentContext() == null ? null : contexts.get(target.parentContext());
            return context != null && context.related(type);
        }

        Set<TargetClause> excluded(DecisionTarget target) {
            return excluded.getOrDefault(target, Set.of());
        }
    }

    /** 在类型级快速路径之前核对相关类型的实际目标，保持每个 OR 子句的操作和对象配对。 */
    private AssociationTargets prepareAssociationTargets(RunContext run, List<DecisionTarget> targets,
                                                         Map<TypeOperation, ResolvedOperation> operations,
                                                         Map<DecisionTarget, Evaluation> evaluations) {
        Map<ParentRequirement, List<DecisionTarget>> owners = new LinkedHashMap<>();
        targets.forEach(target -> {
            if (target.parentContext() != null) {
                owners.computeIfAbsent(target.parentContext(), ignored -> new ArrayList<>()).add(target);
            }
        });
        Set<Integer> types = new LinkedHashSet<>();
        operations.values().forEach(op -> types.add(op.type()));
        Map<ParentRequirement, Context> contexts = new LinkedHashMap<>();
        owners.keySet().forEach(parent -> {
            Context context = associations.context(run, parent, types);
            if (context != null) contexts.put(parent, context);
        });
        Map<DecisionTarget, Set<TargetClause>> excluded = new LinkedHashMap<>();
        owners.forEach((parent, owned) -> {
            Context context = contexts.get(parent);
            if (context == null) return;
            Map<DecisionTarget, Set<TargetClause>> relatedByTarget = new LinkedHashMap<>();
            Set<TargetClause> allRelated = new LinkedHashSet<>();
            for (DecisionTarget target : owned) {
                Set<TargetClause> related = target.clauses().stream()
                    .filter(clause -> operations.containsKey(clause.operation())
                        && context.related(operations.get(clause.operation()).type()))
                    .collect(Collectors.toCollection(LinkedHashSet::new));
                if (related.isEmpty()) continue;
                relatedByTarget.put(target, related);
                allRelated.addAll(related);
            }
            if (allRelated.isEmpty()) return;
            // 同主资源上下文的全部相关子句一次合批核验（消除按目标循环 N+1 查库）
            Set<TargetClause> inapplicableAll = associations.inapplicableTargets(run, parent, context, allRelated);
            if (inapplicableAll.isEmpty()) return;
            relatedByTarget.forEach((target, related) -> {
                Set<TargetClause> inapplicable = related.stream().filter(inapplicableAll::contains)
                    .collect(Collectors.toCollection(LinkedHashSet::new));
                if (!inapplicable.isEmpty()) {
                    excluded.put(target, inapplicable);
                    evaluations.get(target).markAssociationExcluded();
                }
            });
        });
        return new AssociationTargets(Map.copyOf(contexts), Map.copyOf(excluded));
    }

    // ===== 阶段 =====

    private void processTypeGrantStage(RunContext run, DecisionCore core, List<DecisionTarget> targets,
                                       Map<TypeOperation, ResolvedOperation> operations,
                                       AssociationTargets association, Map<DecisionTarget, Evaluation> evaluations) {
        // 类型级阶段：整类授权作用于被访问目标；若目标已携带具体实例（ByCode / ByEntityId），
        // 同步带入 ScopedClause，使整类授权上的 resource.code 条件可正确求值；
        // 无条件整类授权在 codesByEntity() 中不触发资源表读取，保持零 DB 开销。
        Map<DecisionTarget, List<ScopedClause>> clauses = new LinkedHashMap<>();
        targets.forEach(target -> clauses.put(target, target.clauses().stream()
            .filter(clause -> !association.excluded(target).contains(clause))
            .map(clause -> {
                ResolvedOperation op = operations.get(clause.operation());
                if (op == null) return null;
                String code = clause.resource() instanceof ByCode byCode ? byCode.code() : null;
                Long entityId = clause.resource() instanceof ByEntityId byEntity ? byEntity.entityId() : null;
                return new ScopedClause(new Clause(op.type(), op.operationIds(), Set.of()),
                    op.typeCode(), code, entityId);
            })
            .filter(Objects::nonNull).toList()));
        evaluateStage(run, core, Stage.TYPE_GRANT, clauses,
            facts.scopeGrants(run, operationIds(clauses)), evaluations);
    }

    private void processInstanceStage(RunContext run, DecisionCore core, List<DecisionTarget> targets,
                                      Map<TypeOperation, ResolvedOperation> operations,
                                      AssociationTargets association, Map<DecisionTarget, Evaluation> evaluations) {
        List<DecisionTarget> items = targets.stream()
            .filter(target -> !target.typeOnly() && !evaluations.get(target).shortCircuited()).toList();
        List<ResourceResolveRequest> requested = new ArrayList<>();
        items.forEach(target -> target.clauses().forEach(clause -> {
            if (operations.containsKey(clause.operation()) && clause.resource() instanceof ByCode code) {
                requested.add(resourceRequest(clause.operation(), code));
            }
        }));
        Map<ResourceResolveKey, Long> resourceIds = facts.resolveResources(run, requested);
        Map<TargetClause, Long> resolvedTargets = new LinkedHashMap<>();
        Set<Long> inheritedTargets = new LinkedHashSet<>();
        Map<ParentRequirement, Set<Long>> relatedTargets = new LinkedHashMap<>();
        items.forEach(target -> target.clauses().forEach(clause -> {
            if (!operations.containsKey(clause.operation()) || association.excluded(target).contains(clause)) return;
            ResolvedOperation op = operations.get(clause.operation());
            Long id = clause.resource() instanceof ByEntityId entity ? entity.entityId()
                : resourceIds.get(resourceRequest(clause.operation(), (ByCode) clause.resource()).toKey());
            if (id == null) return;
            resolvedTargets.put(clause, id);
            if (!target.inheritAncestors()) return;
            if (association.related(target, op.type())) {
                relatedTargets.computeIfAbsent(target.parentContext(), ignored -> new LinkedHashSet<>()).add(id);
            } else {
                inheritedTargets.add(id);
            }
        }));
        Map<Long, Set<Long>> closures = facts.ancestorClosures(run, inheritedTargets);
        Map<ParentRequirement, Map<Long, Set<Long>>> relatedClosures = new LinkedHashMap<>();
        relatedTargets.forEach((parent, ids) -> relatedClosures.put(parent,
            associations.ancestorClosures(run, association.contexts().get(parent), ids)));
        Map<DecisionTarget, List<ScopedClause>> clauses = new LinkedHashMap<>();
        Set<Long> allEntities = new LinkedHashSet<>();
        items.forEach(target -> {
            List<ScopedClause> resolved = new ArrayList<>();
            for (TargetClause clause : target.clauses()) {
                if (association.excluded(target).contains(clause)) continue;
                Long id = resolvedTargets.get(clause);
                if (id == null) continue;
                ResolvedOperation op = operations.get(clause.operation());
                // 相关类型的祖先闭包按关联边界计算；其余类型沿同类型祖先链
                Map<Long, Set<Long>> applicableClosures = association.related(target, op.type())
                    ? relatedClosures.getOrDefault(target.parentContext(), Map.of()) : closures;
                Set<Long> closure = target.inheritAncestors()
                    ? applicableClosures.getOrDefault(id, Set.of()) : Set.of(id);
                // 被访问资源 = 子句自己定位的资源（祖先链只提供授权来源，不改变被访问资源）
                resolved.add(new ScopedClause(new Clause(op.type(), op.operationIds(), closure), op.typeCode(),
                    clause.resource() instanceof ByCode code ? code.code() : null,
                    clause.resource() instanceof ByEntityId ? id : null));
                allEntities.addAll(closure);
            }
            clauses.put(target, List.copyOf(resolved));
        });
        evaluateStage(run, core, Stage.INSTANCE, clauses,
            facts.instanceGrants(run, allEntities, operationIds(clauses)), evaluations);
    }

    /**
     * 一个阶段：从同一次装载的超集里按配对还原各目标的候选，关系适用性过滤与父绑定后，
     * 全部目标共用一次条件规则装载，再逐目标求值。
     * <p>
     * 目标内按被访问资源分组（条件里的 {@code resource.*} 取该组的被访问资源）：
     * 分组候选的并集与整目标候选一致，整类授权行可同时落在多个组里，任一组通过即保留。
     * </p>
     */
    private void evaluateStage(RunContext run, DecisionCore core, Stage stage,
                               Map<DecisionTarget, List<ScopedClause>> scoped, List<GrantFact> loaded,
                               Map<DecisionTarget, Evaluation> evaluations) {
        Map<DecisionTarget, List<Clause>> clauses = new LinkedHashMap<>();
        scoped.forEach((target, values) ->
            clauses.put(target, values.stream().map(ScopedClause::clause).toList()));
        DecisionCore.StageCandidates candidates = new DecisionCore.StageCandidates(stage, loaded,
            kernel.candidateIndexEnabled(), clauses.values());
        Map<DecisionTarget, Map<AccessedResource, List<ScopedClause>>> groupsByTarget = new LinkedHashMap<>();
        Map<ParentRequirement, List<GrantFact>> preloadByParent = new LinkedHashMap<>();
        scoped.forEach((target, values) -> {
            Map<AccessedResource, List<ScopedClause>> groups = new LinkedHashMap<>();
            values.forEach(value -> groups.computeIfAbsent(value.accessed(), ignored -> new ArrayList<>()).add(value));
            groupsByTarget.put(target, groups);
            if (target.parentContext() != null) {
                List<GrantFact> selected = candidates.select(clauses.get(target));
                if (!selected.isEmpty()) {
                    preloadByParent.computeIfAbsent(target.parentContext(), ignored -> new ArrayList<>()).addAll(selected);
                }
            }
        });
        // 按主资源上下文一次合批预热关联资源，后续逐目标 filter 全部命中请求内记忆（零 N+1）
        preloadByParent.forEach((parent, factsList) -> associations.preload(run, parent, factsList));
        Map<DecisionTarget, List<GroupRaw>> prepared = new LinkedHashMap<>();
        scoped.forEach((target, values) -> {
            Evaluation evaluation = evaluations.get(target);
            List<GroupRaw> preparedGroups = new ArrayList<>();
            groupsByTarget.get(target).forEach((accessed, groupClauses) -> {
                List<GrantFact> groupSelected = candidates.select(
                    groupClauses.stream().map(ScopedClause::clause).toList());
                List<GrantFact> groupApplicable = target.parentContext() == null ? groupSelected
                    : associations.filter(run, target.parentContext(), groupSelected);
                preparedGroups.add(new GroupRaw(accessed, evaluation.prepare(stage, groupSelected, groupApplicable,
                    requirement -> core.parent(requirement, decisionPools(run)))));
            });
            prepared.put(target, preparedGroups);
        });
        Map<Long, String> codesByEntity = codesByEntity(run, prepared.values());
        Map<DecisionTarget, List<PolicyEvaluator.ScopedFacts>> rawByTarget = new LinkedHashMap<>();
        prepared.forEach((target, preparedGroups) -> rawByTarget.put(target, preparedGroups.stream()
            .map(group -> new PolicyEvaluator.ScopedFacts(group.accessed().resource(codesByEntity), group.raw()))
            .toList()));
        core.preload(rawByTarget.values().stream().flatMap(List::stream)
            .map(PolicyEvaluator.ScopedFacts::raw).toList());
        rawByTarget.forEach((target, groups) -> evaluations.get(target).commitScoped(stage, groups));
    }

    /**
     * 实体 ID 定位的主资源业务编码：仅当该资源的候选里出现条件（需要绑定 {@code resource.code}）时
     * 才批量读取，一次读全；没有需要绑定的候选时零读取。
     */
    private Map<Long, String> codesByEntity(RunContext run, Collection<List<GroupRaw>> preparedTargets) {
        Set<Long> needed = new LinkedHashSet<>();
        preparedTargets.forEach(groups -> groups.forEach(group -> {
            if (group.accessed().entityId() != null && group.raw().stream().anyMatch(GrantFact::hasCondition)) {
                needed.add(group.accessed().entityId());
            }
        }));
        if (needed.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> codes = new LinkedHashMap<>();
        facts.resourceDescriptions(run, needed).forEach((id, description) -> codes.put(id, description.code()));
        return codes;
    }

    /** 点查的主授权来源：按「角色 × 操作 ID × 资源实体」精确查库，不读整份授权清单。 */
    private DecisionCore.ParentPools decisionPools(RunContext run) {
        return (scopeAll, parentEntityId, operationIds) -> scopeAll
            ? facts.scopeGrants(run, operationIds)
            : facts.instanceGrants(run, Set.of(parentEntityId), operationIds);
    }

    /** 同请求各子句按资源类型合并覆盖操作 ID 集合（一次装载全部类型的候选行）。 */
    private static Map<Integer, Set<Long>> operationIds(Map<DecisionTarget, List<ScopedClause>> clauses) {
        Map<Integer, Set<Long>> operationIds = new LinkedHashMap<>();
        clauses.values().forEach(values -> values.forEach(scoped ->
            operationIds.computeIfAbsent(scoped.clause().type(), ignored -> new LinkedHashSet<>())
                .addAll(scoped.clause().operationIds())));
        return operationIds;
    }

    private static ResourceResolveRequest resourceRequest(TypeOperation operation, ByCode code) {
        return new ResourceResolveRequest(operation.resourceTypeCode(), code.code(), code.codeType(), code.domainCode());
    }
}
