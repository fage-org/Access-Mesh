package cn.ac.fage.accessmesh.access.engine.query;

import java.util.stream.Collectors;

import cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService;
import cn.ac.fage.accessmesh.access.engine.query.EvaluationCoverage.*;
import cn.ac.fage.accessmesh.access.engine.util.OperationPermissionUtils;
import cn.ac.fage.accessmesh.access.resource.dto.req.ResourceResolveRequest;
import cn.ac.fage.accessmesh.access.resource.mapper.ResourceEntityMapper;
import cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConditionDomainService;
import cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConflictDomainService;
import cn.ac.fage.accessmesh.access.type.entity.OperationPermission;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 新查询唯一执行主体：主体解析→目标阶段或授权清单→事实与展示投影。
 * 自 T-PERM-089 起经 {@link QueryEngineConfiguration} 注册 Bean（check/batchCheck/
 * 管理门禁/getDenied 已切换），终名随 T-PERM-092 确定。
 * 父要求复用目标阶段；输出投影在全部评估后完成。根级受控冲突证据输出与 TRACE
 * 输出已随 T-PERM-088 接入（证据自 T-ACCESS-164 起为本地 WARN 日志、不落库）：运行中
 * 技术失败统一包装 {@link QueryExecutionException}（不当 DENY/空清单/半批返回），证据在
 * finally 一次受控输出且不覆盖主异常。
 * 不调用旧完整核心，所有请求状态随 RunState 释放；Clock 沿进程本地时钟语义。
 */
public final class QueryExecutionEngine {
    private static final Logger log = LoggerFactory.getLogger(QueryExecutionEngine.class);
    private final Clock clock;
    private final QueryReadSupport reads;
    private final SubjectDomainService subjects;
    private final PermissionConditionDomainService conditions;
    private final PermissionConflictDomainService conflicts;
    private final ResourceEntityMapper resourceMapper;
    private final QueryAuditCollector audit;
    private final QueryEngineMetrics metrics;
    private final boolean indexedCandidates;
    private final EngineLimits limits;

    QueryExecutionEngine(Clock clock, QueryReadSupport reads, SubjectDomainService subjects,
                         PermissionConditionDomainService conditions, PermissionConflictDomainService conflicts,
                         ResourceEntityMapper resourceMapper, QueryAuditCollector audit,
                         QueryEngineMetrics metrics) {
        this(clock, reads, subjects, conditions, conflicts, resourceMapper, audit, metrics,
            true, EngineLimits.unlimited());
    }

    QueryExecutionEngine(Clock clock, QueryReadSupport reads, SubjectDomainService subjects,
                         PermissionConditionDomainService conditions, PermissionConflictDomainService conflicts,
                         ResourceEntityMapper resourceMapper, QueryAuditCollector audit,
                         QueryEngineMetrics metrics, boolean indexedCandidates, EngineLimits limits) {
        this.clock = Objects.requireNonNull(clock);
        this.reads = Objects.requireNonNull(reads);
        this.subjects = Objects.requireNonNull(subjects);
        this.conditions = Objects.requireNonNull(conditions);
        this.conflicts = Objects.requireNonNull(conflicts);
        this.resourceMapper = Objects.requireNonNull(resourceMapper);
        this.audit = Objects.requireNonNull(audit);
        this.indexedCandidates = indexedCandidates;
        this.limits = Objects.requireNonNull(limits);
        // 打点失败不得放大为查询故障或覆盖主异常/跳过 release（外评 P3：Micrometer 绑定 089+ 接线后的防御面；
        // 统一走 GuardedQueryEngineMetrics 工厂——T-PERM-094 复评 P3 收口；证据收集器自 T-ACCESS-164
        // 起只输出日志、不接指标）
        this.metrics = GuardedQueryEngineMetrics.guard(metrics);
    }

    /** 结构错误零权限 I/O 拒绝；技术故障保留原异常并包装，不伪装 DENY 或返回半批结果。 */
    public QueryResult execute(QueryRequest request) {
        QueryRequestValidator.validate(request);
        if (request.items().isEmpty()) {
            return new QueryResult(UUID.randomUUID().toString(), LocalDateTime.now(clock), List.of());
        }
        RunState run = new RunState(request, clock, limits);
        // 执行耗时观测（T-PERM-094）：从真实执行起点（结构校验与空请求快速返回之后）计时，
        // 与 EngineLimits deadline 同用 System.nanoTime 墙钟语义。
        long startedNanos = System.nanoTime();
        try {
            run.budget().input(request);
            request.items().forEach(item -> run.items().put(item, new RunState.ItemExecution()));
            resolveSubject(run);
            run.budget().checkpoint();
            boolean admission = request.items().getFirst().selection() instanceof OperationAdmission;
            // 准入配置故障优先于 NO_ROLE；普通查询保持主体短路。
            Map<QueryItem, List<CandidateSelector.Clause>> admissionClauses = admission ? prepareAdmissionClauses(run) : Map.of();
            if (run.roles().isEmpty()) {
                QueryResult result = noRoleResults(run, QueryProjector.project(run, reads, resourceMapper));
                run.budget().checkpoint();
                return result;
            }
            run.evaluator(new CandidateEvaluator(run, reads, conditions, conflicts));
            if (admission) {
                processAdmissionStage(run, admissionClauses);
            } else {
                Map<TypeOperation, ResolvedOperation> operations = prepareOperations(run, request.items());
                prepareAssociationTargets(run, operations);
                processTypeGrantStage(run, operations, run.items());
                processInstanceStage(run, operations, run.items());
                processGrantListStage(run);
            }
            Map<QueryItem, ResultDetails> details = QueryProjector.project(run, reads, resourceMapper);
            run.budget().checkpoint();
            QueryResult result = new QueryResult(run.executionId(), run.evaluatedAt(), request.items().stream()
                .map(item -> complete(item, run, details.get(item))).toList());
            run.budget().checkpoint();
            return result;
        } catch (RuntimeException error) {
            run.recordExecutionFailure(error);
            throw technicalFailure(error);
        } finally {
            // 证据输出先于释放；收集器内部消化一切输出期异常，不覆盖主异常（§4.1/§6.1）
            audit.submitConfirmedEvidenceOnce(run);
            logExecutionSummary(run, executionOutcome(run));
            metrics.executionCompleted(executionOutcome(run), System.nanoTime() - startedNanos);
            run.release();
        }
    }

    /**
     * 执行观测摘要（T-PERM-115，口径见服务架构·查询观测边界）：成功与失败各一条结构化单行；
     * 任一观测线跨越时同次仅一条 WARN（含触发项清单）替代 DEBUG。计数与日志失败不得改变
     * 查询结果——整块防御吞掉，不放大为查询故障。耗时与 deadline 观测同源（Budget.started）。
     */
    private static void logExecutionSummary(RunState run, QueryEngineMetrics.ExecutionOutcome outcome) {
        try {
            EngineLimits.Budget.Summary summary = run.budget().summary();
            String line = "executionId={} tenantId={} items={} selections={} grantRows={} closureEntries={}"
                + " candidatePairs={} outputEntries={} evidence={} elapsedMillis={} outcome={}";
            if (summary.triggered().isEmpty()) {
                log.debug("query execution summary: " + line, run.executionId(), run.request().tenantId(),
                    summary.items(), summary.selections(), summary.grants(), summary.closures(),
                    summary.candidates(), summary.outputs(), summary.evidence(), summary.elapsedMillis(), outcome);
            } else {
                log.warn("query execution exceeded observation thresholds: " + line + " triggered={}",
                    run.executionId(), run.request().tenantId(), summary.items(), summary.selections(),
                    summary.grants(), summary.closures(), summary.candidates(), summary.outputs(),
                    summary.evidence(), summary.elapsedMillis(), outcome, summary.triggered());
            }
        } catch (RuntimeException loggingFailure) {
            log.warn("query execution summary logging failed", loggingFailure);
        }
    }

    /** 执行终态：保留边界（上下文/准入快照）超限单列为容量信号（BUDGET_EXCEEDED），其余失败为技术故障；
     *  内部计算规模与引擎时限预算已随 T-PERM-115 退役为观测（超阈仅 WARN，不再构成失败终态）。 */
    private static QueryEngineMetrics.ExecutionOutcome executionOutcome(RunState run) {
        if (!run.executionFailed()) {
            return QueryEngineMetrics.ExecutionOutcome.SUCCESS;
        }
        return run.executionFailure() instanceof QueryBudgetExceededException
            ? QueryEngineMetrics.ExecutionOutcome.BUDGET_EXCEEDED
            : QueryEngineMetrics.ExecutionOutcome.TECHNICAL_FAILURE;
    }

    /** 运行中技术故障统一包装（X01/X02）；结构错误及已分类的配置故障保留具体类型。 */
    private static RuntimeException technicalFailure(RuntimeException error) {
        if (error instanceof QueryValidationException || error instanceof QueryExecutionException) {
            return error;
        }
        return new QueryExecutionException("权限查询执行技术故障: " + error.getMessage(), error);
    }

    private void resolveSubject(RunState run) {
        if (run.request().subject() instanceof Roles roles) {
            ResolvedSubject resolved = resolveSubject(roles);
            run.resolveSubject(resolved.roles(), resolved.resolution());
        } else {
            User user = (User) run.request().subject();
            Set<Long> held = subjects.resolveEffectiveRoles(run.request().tenantId(), user.userId());
            if (held.isEmpty()) {
                run.resolveSubject(Set.of(), SubjectResolution.USER_EFFECTIVE_WITH_MUTEX);
                return;
            }
            var computed = conflicts.computeRoleMutex(run.request().tenantId(), held);
            run.roleHits(computed.hits());
            run.resolveSubject(computed.keptRoleIds(), SubjectResolution.USER_EFFECTIVE_WITH_MUTEX);
        }
    }

    static ResolvedSubject resolveSubject(Roles roles) {
        return new ResolvedSubject(roles.roleIds(), SubjectResolution.EXPLICIT_ROLES);
    }

    private Map<QueryItem, List<CandidateSelector.Clause>> prepareAdmissionClauses(RunState run) {
        Set<TypeOperation> requested = new LinkedHashSet<>();
        run.items().keySet().forEach(item -> requested.add(((OperationAdmission) item.selection()).requirement()));
        Map<TypeOperation, OperationDefinition> targets = reads.resolveOperations(run, requested);
        Set<Integer> types = new LinkedHashSet<>();
        targets.values().forEach(op -> types.add(op.resourceType()));
        Map<Integer, List<OperationDefinition>> catalogs = reads.freshOperations(run, types);
        Map<QueryItem, List<CandidateSelector.Clause>> clauses = new LinkedHashMap<>();
        for (QueryItem item : run.items().keySet()) {
            TypeOperation requirement = ((OperationAdmission) item.selection()).requirement();
            OperationDefinition target = targets.get(requirement);
            if (target == null || !validOperationBit(target.binaryBit())) {
                throw new AdmissionConfigurationException("准入要求不存在或损坏: " + requirement);
            }
            List<OperationDefinition> catalog = catalogs.get(target.resourceType());
            // 掩码只看位、不看正负；不覆盖当前要求的坏行不能阻断该要求。
            if (catalog.stream().filter(op -> (OperationPermissionUtils.effectiveBits(
                    op.binaryBit(), op.inheritMask()) & target.binaryBit()) != 0)
                .anyMatch(op -> !validOperationBit(op.binaryBit()) || op.inheritMask() == null)) {
                throw new AdmissionConfigurationException("准入操作目录损坏: " + requirement.resourceTypeCode());
            }
            long mask = OperationPermissionUtils.computeCoveringBitMask(
                catalog.stream().map(OperationDefinition::toCacheRow).toList(), target.binaryBit());
            clauses.put(item, List.of(new CandidateSelector.Clause(target.resourceType(), mask, Set.of())));
        }
        return clauses;
    }

    private void processAdmissionStage(RunState run, Map<QueryItem, List<CandidateSelector.Clause>> clauses) {
        List<GrantFact> loaded = reads.admissionGrants(run, masks(clauses));
        Set<Long> parentIds = new LinkedHashSet<>();
        loaded.stream().map(GrantFact::dependOn).filter(Objects::nonNull).forEach(parentIds::add);
        Map<Long, GrantFact> parents = reads.admissionParents(run, parentIds);
        List<GrantFact> structured = loaded.stream().filter(fact -> {
            GrantFact parent = parents.get(fact.dependOn());
            boolean valid = validScope(fact) && (fact.dependOn() == null
                || (parent != null && parent.dependOn() == null && validScope(parent)
                    && Objects.equals(parent.roleId(), fact.roleId())
                    && fact.conditionId() == null && !Boolean.TRUE.equals(fact.canGrant())));
            if (!valid) log.warn("Admission invalid grant structure: tenantId={}, permissionId={}, dependOn={}",
                run.request().tenantId(), fact.permissionId(), fact.dependOn());
            return valid;
        }).toList();
        Map<QueryItem, List<GrantFact>> rawByItem = new LinkedHashMap<>();
        CandidateSelector selector = indexedCandidates
            ? CandidateSelector.prepare(structured, Stage.ADMISSION_CANDIDATES, clauses.values()) : null;
        clauses.forEach((item, paired) -> {
            run.budget().checkpoint();
            List<GrantFact> selected = selector == null
                ? CandidateSelector.select(structured, paired, Stage.ADMISSION_CANDIDATES) : selector.select(paired);
            run.budget().candidates(selected.size());
            rawByItem.put(item, selected);
        });
        run.evaluator().preload(rawByItem);
        rawByItem.forEach((item, raw) -> recordEvaluation(run, item, run.items().get(item),
            Stage.ADMISSION_CANDIDATES, clauses.get(item), raw));
    }

    private static boolean validOperationBit(Long bit) {
        return bit != null && bit > 0 && (bit & (bit - 1)) == 0;
    }

    private static boolean validScope(GrantFact fact) {
        return Boolean.TRUE.equals(fact.scopeAll()) ? fact.resourceEntityId() == null
            : Boolean.FALSE.equals(fact.scopeAll()) && fact.resourceEntityId() != null;
    }

    private Map<TypeOperation, ResolvedOperation> prepareOperations(RunState run, List<QueryItem> items) {
        Set<TypeOperation> keys = new LinkedHashSet<>();
        items.forEach(item -> keys.addAll(requirements(item.selection())));
        Map<TypeOperation, OperationDefinition> targets = reads.resolveOperations(run, keys);
        Set<Integer> types = new LinkedHashSet<>();
        targets.values().forEach(op -> types.add(op.resourceType()));
        Map<Integer, List<OperationPermission>> catalogs = new LinkedHashMap<>();
        // T-PERM-113：普通判定与准入口径一致——复用请求内新鲜操作目录（与 resolveOperations 同桶，
        // 冷/热形态不产生第二次目录读取）；长 TTL 掩码缓存 OPERATION_PERMISSIONS_BY_TYPE 已退役
        reads.freshOperations(run, types).forEach((type, values) ->
            catalogs.put(type, values.stream().map(OperationDefinition::toCacheRow).toList()));
        Map<TypeOperation, ResolvedOperation> resolved = new LinkedHashMap<>();
        targets.forEach((key, target) -> {
            long mask = OperationPermissionUtils.computeCoveringBitMask(catalogs.get(target.resourceType()), target.binaryBit());
            if (mask != 0) resolved.put(key, new ResolvedOperation(target.resourceType(), mask));
        });
        return Map.copyOf(resolved);
    }

    private static List<TypeOperation> requirements(Selection selection) {
        if (selection instanceof TypeLevel type) return type.requirements();
        if (selection instanceof GrantList) return List.of();
        return ((TargetSet) selection).clauses().stream().map(TargetClause::operation).toList();
    }

    private void processTypeGrantStage(RunState run, Map<TypeOperation, ResolvedOperation> operations,
                                       Map<QueryItem, RunState.ItemExecution> executions) {
        Map<QueryItem, List<CandidateSelector.Clause>> clauses = new LinkedHashMap<>();
        for (QueryItem item : executions.keySet()) {
            if (!applicableStages(item.selection()).contains(Stage.TYPE_GRANT)) continue;
            List<TypeOperation> requirements = item.selection() instanceof TargetSet target
                ? target.clauses().stream().filter(c -> !executions.get(item).excludedAssociationTargets.contains(c))
                    .map(TargetClause::operation).toList() : requirements(item.selection());
            clauses.put(item, requirements.stream().map(operations::get).filter(Objects::nonNull)
                .map(op -> new CandidateSelector.Clause(op.type(), op.mask(), Set.of())).toList());
        }
        evaluateStage(run, Stage.TYPE_GRANT, clauses, reads.scopeGrants(run, run.roles(), masks(clauses)), executions);
        clauses.keySet().forEach(item -> {
            RunState.ItemExecution state = executions.get(item);
            if (item.selection() instanceof TargetSet && item.resultForm() == ResultForm.DECISION && state.retained()) {
                state.shortCircuited = true;
            }
        });
    }

    private void processInstanceStage(RunState run, Map<TypeOperation, ResolvedOperation> operations,
                                      Map<QueryItem, RunState.ItemExecution> executions) {
        List<QueryItem> items = executions.keySet().stream().filter(item -> item.selection() instanceof TargetSet
            && !executions.get(item).shortCircuited).toList();
        List<ResourceResolveRequest> requested = new ArrayList<>();
        items.forEach(item -> ((TargetSet) item.selection()).clauses().forEach(clause -> {
            if (operations.containsKey(clause.operation()) && clause.resource() instanceof ByCode code) {
                requested.add(resourceRequest(clause.operation(), code));
            }
        }));
        var resourceIds = reads.resolveResources(run, requested);
        Map<TargetClause, Long> targets = new LinkedHashMap<>();
        Set<Long> inheritedTargets = new LinkedHashSet<>();
        Set<Long> relatedTargets = new LinkedHashSet<>();
        var context = run.readMemory().associationContext;
        items.forEach(item -> {
            TargetSet selection = (TargetSet) item.selection();
            for (TargetClause clause : selection.clauses()) {
                if (!operations.containsKey(clause.operation()) || executions.get(item).excludedAssociationTargets.contains(clause)) continue;
                Long id = clause.resource() instanceof ByEntityId entity ? entity.entityId()
                    : resourceIds.get(resourceRequest(clause.operation(), (ByCode) clause.resource()).toKey());
                if (id != null) {
                    targets.put(clause, id);
                    if (selection.inheritance() == Inheritance.SELF_AND_ANCESTORS) {
                        if (selection.parent() != null && context != null && context.related(operations.get(clause.operation()).type())) relatedTargets.add(id);
                        else inheritedTargets.add(id);
                    }
                }
            }
        });
        Map<Long, Set<Long>> closures = new LinkedHashMap<>(reads.ancestorClosures(run, resourceMapper, inheritedTargets));
        Map<Long, Set<Long>> relatedClosures = relatedTargets.isEmpty() ? Map.of() : reads.associationAncestors(run, context, relatedTargets);
        Map<QueryItem, List<CandidateSelector.Clause>> clauses = new LinkedHashMap<>();
        Set<Long> allEntities = new LinkedHashSet<>();
        items.forEach(item -> {
            TargetSet selection = (TargetSet) item.selection();
            List<CandidateSelector.Clause> resolved = new ArrayList<>();
            for (TargetClause clause : selection.clauses()) {
                if (executions.get(item).excludedAssociationTargets.contains(clause)) continue;
                Long id = targets.get(clause);
                if (id == null) continue;
                ResolvedOperation op = operations.get(clause.operation());
                Map<Long, Set<Long>> applicableClosures = selection.parent() != null && context != null && context.related(op.type()) ? relatedClosures : closures;
                Set<Long> closure = selection.inheritance() == Inheritance.SELF ? Set.of(id) : applicableClosures.getOrDefault(id, Set.of());
                resolved.add(new CandidateSelector.Clause(op.type(), op.mask(), closure));
                allEntities.addAll(closure);
            }
            clauses.put(item, List.copyOf(resolved));
        });
        evaluateStage(run, Stage.INSTANCE, clauses, reads.instanceGrants(run, run.roles(), allEntities, masks(clauses)), executions);
    }

    private static ResourceResolveRequest resourceRequest(TypeOperation op, ByCode code) {
        return new ResourceResolveRequest(op.resourceTypeCode(), code.code(), code.codeType(), code.domainCode());
    }

    /** 在 ALL 快速路径之前核对相关类型的实际目标，保持每个 OR 子句的操作和对象配对。 */
    private void prepareAssociationTargets(RunState run, Map<TypeOperation, ResolvedOperation> operations) {
        ParentRequirement parent = run.request().items().stream().map(i -> parentRequirement(i.selection()))
            .filter(Objects::nonNull).findFirst().orElse(null);
        var context = reads.associationContext(run, parent,
            operations.values().stream().map(ResolvedOperation::type).collect(Collectors.toSet()));
        if (context == null) return;
        Set<TargetClause> related = new LinkedHashSet<>();
        run.request().items().forEach(item -> {
            if (item.selection() instanceof TargetSet target && target.parent() != null) target.clauses().stream()
                .filter(c -> operations.containsKey(c.operation()) && context.related(operations.get(c.operation()).type())).forEach(related::add);
        });
        List<ResourceResolveRequest> requested = related.stream().filter(c -> c.resource() instanceof ByCode)
            .map(c -> resourceRequest(c.operation(), (ByCode) c.resource())).toList();
        var resolved = reads.resolveResources(run, requested);
        Map<TargetClause, Long> ids = new LinkedHashMap<>();
        related.forEach(c -> ids.put(c, c.resource() instanceof ByEntityId entity ? entity.entityId()
            : resolved.get(resourceRequest(c.operation(), (ByCode) c.resource()).toKey())));
        var allowed = reads.associationResources(run, context, ids.values().stream().filter(Objects::nonNull)
            .collect(Collectors.toSet()));
        run.items().forEach((item, state) -> {
            if (!(item.selection() instanceof TargetSet target) || target.parent() == null) return;
            target.clauses().stream().filter(related::contains).filter(c -> ids.get(c) == null || !allowed.containsKey(ids.get(c))
                || !Objects.equals(allowed.get(ids.get(c)).getResourceType(), operations.get(c.operation()).type()))
                .forEach(state.excludedAssociationTargets::add);
            state.associationExcluded = !state.excludedAssociationTargets.isEmpty();
        });
    }

    private static Map<Integer, Long> masks(Map<QueryItem, List<CandidateSelector.Clause>> clauses) {
        Map<Integer, Long> masks = new LinkedHashMap<>();
        clauses.values().forEach(values -> values.forEach(c -> masks.merge(c.type(), c.mask(), (a, b) -> a | b)));
        return masks;
    }

    private void evaluateStage(RunState run, Stage stage,
        Map<QueryItem, List<CandidateSelector.Clause>> clauses, List<GrantFact> loaded,
        Map<QueryItem, RunState.ItemExecution> executions) {
        Map<QueryItem, List<GrantFact>> rawByItem = new LinkedHashMap<>();
        CandidateSelector selector = indexedCandidates ? CandidateSelector.prepare(loaded, stage, clauses.values()) : null;
        ParentRequirement associationParent = clauses.keySet().stream().map(i -> parentRequirement(i.selection()))
            .filter(Objects::nonNull).findFirst().orElse(null);
        Set<Long> applicableIds = associationParent == null ? Set.of() : reads.associationFacts(run, associationParent, loaded).stream()
            .map(GrantFact::permissionId).collect(Collectors.toSet());
        clauses.forEach((item, paired) -> {
            run.budget().checkpoint();
            List<GrantFact> candidates = selector == null ? CandidateSelector.select(loaded, paired, stage)
                : selector.select(paired);
            run.budget().candidates(candidates.size());
            RunState.ItemExecution state = executions.get(item);
            ParentRequirement requirement = parentRequirement(item.selection());
            List<GrantFact> applicable = requirement == null ? candidates
                : candidates.stream().filter(f -> applicableIds.contains(f.permissionId())).toList();
            state.associationExcluded |= applicable.size() < candidates.size();
            candidates = applicable;
            boolean hasDependent = candidates.stream().anyMatch(f -> f.dependOn() != null);
            Set<Long> parentIds = requirement != null && hasDependent
                ? resolveParent(run, item, state, requirement).matchedPermissionIds() : Set.of();
            List<GrantFact> raw = bind(candidates, parentIds);
            // TYPE_LEVEL 的子行不属于有效选择；只有目标项把排除解释为父上下文不匹配。
            if (item.selection() instanceof TargetSet && raw.size() < candidates.size()) {
                state.dependentExcluded = true;
            }
            rawByItem.put(item, raw);
        });
        run.evaluator().preload(rawByItem);
        rawByItem.forEach((item, raw) -> {
            recordEvaluation(run, item, executions.get(item), stage, clauses.get(item), raw);
        });
    }

    private void processGrantListStage(RunState run) {
        for (QueryItem item : run.request().items()) {
            if (!(item.selection() instanceof GrantList selection)) continue;
            RunState.ItemExecution state = run.items().get(item);
            List<GrantFact> raw = reads.listGrants(run, run.roles());
            run.budget().candidates(raw.size());
            if (!raw.isEmpty() && selection.requiredParent() != null) {
                RunState.ParentExecution parent = resolveParent(run, item, state, selection.requiredParent());
                if (!parent.execution.retained()) {
                    state.parentDenied = true;
                    continue;
                }
                raw = bind(raw, parent.matchedPermissionIds());
            }
            List<GrantFact> applicable = reads.associationFacts(run, selection.requiredParent(), raw);
            state.associationExcluded |= applicable.size() < raw.size();
            raw = applicable;
            run.evaluator().preload(Map.of(item, raw));
            recordEvaluation(run, item, state, Stage.GRANT_LIST, List.of(), raw);
        }
    }

    private RunState.ParentExecution resolveParent(RunState run, QueryItem child, RunState.ItemExecution childState,
                                                   ParentRequirement requirement) {
        RunState.ParentExecution parent = run.parents().get(requirement);
        boolean unloaded = parent == null;
        if (unloaded) {
            List<TargetClause> clauses = requirement.operationCodes().stream().sorted()
                .map(code -> new TargetClause(new TypeOperation(requirement.resourceTypeCode(), code), requirement.resource())).toList();
            // 内部项使用独立执行表，不能与调用方的 key 碰撞；没有父字段保证仅一层。
            QueryItem item = QueryItem.facts("parent", new TargetSet(clauses, Inheritance.SELF,
                TypeFallback.ALLOW, null), Evaluation.full(), OutputSpec.minimal());
            parent = new RunState.ParentExecution(run.nextParentEvidenceId(), item);
            run.parents().put(requirement, parent);
        }
        parent.affectedItemKeys.add(child.key());
        childState.parent = parent;
        if (unloaded) {
            Map<QueryItem, RunState.ItemExecution> executions = Map.of(parent.item, parent.execution);
            Map<TypeOperation, ResolvedOperation> operations = prepareOperations(run, List.of(parent.item));
            processTypeGrantStage(run, operations, executions);
            processInstanceStage(run, operations, executions);
        }
        return parent;
    }

    private static List<GrantFact> bind(List<GrantFact> candidates, Set<Long> parentIds) {
        return candidates.stream().filter(f -> f.dependOn() == null || parentIds.contains(f.dependOn())).toList();
    }

    private static ParentRequirement parentRequirement(Selection selection) {
        if (selection instanceof TargetSet target) return target.parent();
        if (selection instanceof GrantList list) return list.requiredParent();
        return null;
    }

    private static void recordEvaluation(RunState run, QueryItem item, RunState.ItemExecution state,
                                         Stage stage, List<CandidateSelector.Clause> clauses, List<GrantFact> raw) {
        run.budget().checkpoint();
        Set<Long> parentIds = state.parent == null ? Set.of() : state.parent.matchedPermissionIds();
        var evaluated = run.evaluator().evaluate(item, stage, clauses, raw, parentIds);
        run.budget().checkpoint();
        run.budget().evidence(evaluated.triggeredRules().size());
        StageFacts.Status status = !evaluated.retained().isEmpty() ? StageFacts.Status.PRESENT
            : raw.isEmpty() ? StageFacts.Status.NO_MATCH : StageFacts.Status.FILTERED_EMPTY;
        state.stages.put(stage, new StageFacts(stage, raw, evaluated.retained(), status));
        state.mutexHits.put(stage, evaluated.triggeredRules());
        state.mutexCandidate |= evaluated.mutexCandidate();
        state.candidateEvaluationComplete &= evaluated.complete();
    }

    private ItemResult complete(QueryItem item, RunState run, ResultDetails details) {
        RunState.ItemExecution state = run.items().get(item);
        Map<Stage, SkipReason> skipped = state.parentDenied ? Map.of(Stage.GRANT_LIST, SkipReason.PARENT_DENIED)
            : state.shortCircuited ? Map.of(Stage.INSTANCE, SkipReason.SUFFICIENT_DECISION) : Map.of();
        emitStageMetrics(item, skipped);
        ConditionCoverage condition = !state.hadRaw() ? ConditionCoverage.NO_CANDIDATE
            : item.evaluation().conditionMode() == ConditionMode.EVALUATE ? ConditionCoverage.EVALUATED : ConditionCoverage.PRESERVED;
        boolean admission = item.selection() instanceof OperationAdmission;
        MutexCoverage mutex = admission ? MutexCoverage.SKIPPED : !state.mutexCandidate ? MutexCoverage.NO_CANDIDATE
            : item.evaluation().mutexMode() == MutexMode.ENFORCE ? MutexCoverage.EVALUATED : MutexCoverage.SKIPPED;
        ParentCheckCoverage parentCheck = admission && state.stages.values().stream()
            .flatMap(s -> s.rawAfterContext().stream()).anyMatch(f -> f.dependOn() != null)
            ? ParentCheckCoverage.RUNTIME_DEFERRED : state.parent != null
            ? state.parent.execution.retained() ? ParentCheckCoverage.PASSED : ParentCheckCoverage.FAILED
            : parentRequirement(item.selection()) == null ? ParentCheckCoverage.NOT_REQUIRED : ParentCheckCoverage.NOT_TRIGGERED;
        EvaluationCoverage coverage = new EvaluationCoverage(run.subjectResolution(), condition, mutex,
            parentCheck, state.stages.keySet(), skipped,
            !state.shortCircuited && !state.parentDenied && state.candidateEvaluationComplete, authorizationStage(item));
        if (item.resultForm() == ResultForm.FACTS) {
            GrantSetResult.CollectionStatus status = state.parentDenied ? GrantSetResult.CollectionStatus.PARENT_DENIED
                : state.retained() ? GrantSetResult.CollectionStatus.PRESENT
                : state.hadRaw() ? GrantSetResult.CollectionStatus.FILTERED_EMPTY : GrantSetResult.CollectionStatus.NO_MATCH;
            return new GrantSetResult(item.key(), status, coverage, details);
        }
        if (admission) {
            return state.retained() ? AdmissionResult.mayEnter(item.key(), coverage, details)
                : AdmissionResult.deny(item.key(), state.hadRaw() ? AdmissionResult.Reason.CONDITION_NOT_MET
                    : AdmissionResult.Reason.NO_CANDIDATE, coverage, details);
        }
        if (state.retained()) return DecisionResult.allow(item.key(), coverage, details);
        boolean conflict = state.mutexHits.values().stream().anyMatch(hits -> !hits.isEmpty());
        DecisionResult.Reason reason = state.hadRaw()
            ? conflict ? DecisionResult.Reason.PERMISSION_CONFLICT : DecisionResult.Reason.CONDITION_NOT_MET
            : state.associationExcluded ? DecisionResult.Reason.RESOURCE_NOT_IN_PARENT_CONTEXT
            : state.dependentExcluded ? DecisionResult.Reason.DEPENDENT_NOT_IN_PARENT_CONTEXT : DecisionResult.Reason.NO_PERMISSION;
        return DecisionResult.deny(item.key(), reason, coverage, details);
    }

    private QueryResult noRoleResults(RunState run, Map<QueryItem, ResultDetails> projected) {
        List<ItemResult> results = run.request().items().stream().map(item -> {
            Map<Stage, SkipReason> skipped = new EnumMap<>(Stage.class);
            applicableStages(item.selection()).forEach(stage -> skipped.put(stage, SkipReason.NO_ROLE));
            emitStageMetrics(item, skipped);
            boolean parentRequired = item.selection() instanceof TargetSet t && t.parent() != null
                || item.selection() instanceof GrantList g && g.requiredParent() != null;
            EvaluationCoverage coverage = new EvaluationCoverage(run.subjectResolution(), ConditionCoverage.NO_CANDIDATE,
                MutexCoverage.NO_CANDIDATE, parentRequired ? ParentCheckCoverage.NOT_TRIGGERED : ParentCheckCoverage.NOT_REQUIRED,
                Set.of(), skipped, false, authorizationStage(item));
            ResultDetails details = projected.get(item);
            return switch (item.resultForm()) {
                case DECISION -> (ItemResult) DecisionResult.deny(item.key(), DecisionResult.Reason.NO_ROLE, coverage, details);
                case FACTS -> new GrantSetResult(item.key(), GrantSetResult.CollectionStatus.NO_ROLE, coverage, details);
                case ADMISSION -> AdmissionResult.deny(item.key(), AdmissionResult.Reason.NO_ROLE, coverage, details);
            };
        }).toList();
        return new QueryResult(run.executionId(), run.evaluatedAt(), results);
    }

    /** 阶段终态打点：维度全部为固定枚举（§6.1 低基数——无任何目标标识进入标签）；
     * 打点集合=applicableStages，实际执行与短路由 skipped 对齐（跳过即不记 COMPLETED）。 */
    private void emitStageMetrics(QueryItem item, Map<Stage, SkipReason> skipped) {
        QueryEngineMetrics.SelectionKind selection = selectionKind(item.selection());
        applicableStages(item.selection()).forEach(stage -> metrics.itemStage(selection, stage,
            skipped.containsKey(stage) ? stageOutcome(skipped.get(stage)) : QueryEngineMetrics.StageOutcome.COMPLETED));
    }

    private static QueryEngineMetrics.StageOutcome stageOutcome(SkipReason reason) {
        return switch (reason) {
            case NO_ROLE -> QueryEngineMetrics.StageOutcome.SKIPPED_NO_ROLE;
            case SUFFICIENT_DECISION -> QueryEngineMetrics.StageOutcome.SKIPPED_SUFFICIENT_DECISION;
            case PARENT_DENIED -> QueryEngineMetrics.StageOutcome.SKIPPED_PARENT_DENIED;
        };
    }

    private static QueryEngineMetrics.SelectionKind selectionKind(Selection selection) {
        return switch (selection) {
            case TypeLevel ignored -> QueryEngineMetrics.SelectionKind.TYPE_LEVEL;
            case TargetSet ignored -> QueryEngineMetrics.SelectionKind.TARGET_SET;
            case GrantList ignored -> QueryEngineMetrics.SelectionKind.GRANT_LIST;
            case OperationAdmission ignored -> QueryEngineMetrics.SelectionKind.OPERATION_ADMISSION;
        };
    }

    private static Set<Stage> applicableStages(Selection selection) {
        return switch (selection) {
            case TypeLevel ignored -> EnumSet.of(Stage.TYPE_GRANT);
            case TargetSet t -> t.typeFallback() == TypeFallback.ALLOW
                ? EnumSet.of(Stage.TYPE_GRANT, Stage.INSTANCE) : EnumSet.of(Stage.INSTANCE);
            case GrantList ignored -> EnumSet.of(Stage.GRANT_LIST);
            case OperationAdmission ignored -> EnumSet.of(Stage.ADMISSION_CANDIDATES);
        };
    }

    private static AuthorizationStage authorizationStage(QueryItem item) {
        if (item.selection() instanceof OperationAdmission) return AuthorizationStage.OPERATION_ADMISSION;
        return switch (item.resultForm()) {
            case DECISION -> AuthorizationStage.FINAL_DECISION;
            case FACTS -> AuthorizationStage.FACT_COLLECTION;
            case ADMISSION -> AuthorizationStage.OPERATION_ADMISSION;
        };
    }

    record ResolvedSubject(Set<Long> roles, SubjectResolution resolution) {}
    private record ResolvedOperation(int type, long mask) {}
}
