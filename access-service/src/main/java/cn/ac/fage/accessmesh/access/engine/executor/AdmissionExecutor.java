package cn.ac.fage.accessmesh.access.engine.executor;

import cn.ac.fage.accessmesh.access.engine.executor.AdmissionCheckResult.Reason;
import cn.ac.fage.accessmesh.access.engine.kernel.AdmissionConfigurationException;
import cn.ac.fage.accessmesh.access.engine.kernel.CandidateSelector.Clause;
import cn.ac.fage.accessmesh.access.engine.kernel.CallerContext;
import cn.ac.fage.accessmesh.access.engine.kernel.DecisionCore;
import cn.ac.fage.accessmesh.access.engine.kernel.EngineKernel;
import cn.ac.fage.accessmesh.access.engine.kernel.FactStore;
import cn.ac.fage.accessmesh.access.engine.kernel.GrantFact;
import cn.ac.fage.accessmesh.access.engine.kernel.OperationCatalog;
import cn.ac.fage.accessmesh.access.engine.kernel.OperationDefinition;
import cn.ac.fage.accessmesh.access.engine.kernel.PolicyEvaluator;
import cn.ac.fage.accessmesh.access.engine.kernel.QueryEngineMetrics.SelectionKind;
import cn.ac.fage.accessmesh.access.engine.kernel.QueryEngineMetrics.StageOutcome;
import cn.ac.fage.accessmesh.access.engine.kernel.ResourceContext;
import cn.ac.fage.accessmesh.access.engine.kernel.RunContext;
import cn.ac.fage.accessmesh.access.engine.kernel.RunContext.AuthorizationStage;
import cn.ac.fage.accessmesh.access.engine.kernel.Stage;
import cn.ac.fage.accessmesh.access.engine.kernel.TypeOperation;
import cn.ac.fage.accessmesh.perm.common.cel.CompiledCelCondition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 操作准入执行器：薄语义层，只回答「主体能否进入某个操作」。
 * <p>
 * 两个入口共用同一套候选口径：准入要求的操作定义不存在即配置故障（{@link AdmissionConfigurationException}，
 * 对外 20071），且该校验先于「无角色」短路；候选按角色的整类与实例原行一次装载、直查数据库不读快照；
 * 结构核查后只保留有效行。不执行权限互斥，也不做资源树闭包。数据读取全部经 {@link FactStore}，
 * 条件规则只经 {@link PolicyEvaluator}。
 * </p>
 */
public final class AdmissionExecutor {
    private static final Logger log = LoggerFactory.getLogger(AdmissionExecutor.class);
    private static final String ADMISSION_ROOT = "admission";

    private final EngineKernel kernel;
    private final FactStore facts;

    public AdmissionExecutor(EngineKernel kernel) {
        this.kernel = Objects.requireNonNull(kernel);
        this.facts = kernel.facts();
    }

    /**
     * 在线准入判定（服务在线 {@code interfaceAdmission}）：候选条件按当前环境评估，
     * 遇到第一条通过的即结束。
     *
     * @param request 在线准入请求
     * @return 可进入，或不可进入的原因
     */
    public AdmissionCheckResult checkAdmission(AdmissionCheckRequest request) {
        ExecutorRequests.require(request, "request 不能为空");
        return kernel.execute(request.tenantId(), request.subject(), request.callerContext(), run -> {
            run.authorizationStage(AuthorizationStage.OPERATION_ADMISSION);
            run.registerRoots(List.of(ADMISSION_ROOT));
            run.budget().input(1, 1);
            Map<TypeOperation, Clause> clauses = requirementClauses(run, Set.of(request.requirement()));
            if (run.roles().isEmpty()) {
                run.stage(SelectionKind.OPERATION_ADMISSION, Stage.ADMISSION_CANDIDATES, StageOutcome.SKIPPED_NO_ROLE);
                return denied(run, Reason.NO_ROLE);
            }
            List<GrantFact> selected = select(run, clauses).get(request.requirement());
            PolicyEvaluator policies = run.policies();
            policies.preload(selected);
            // 准入只问「能否进入操作」，未定位实例：条件 resource.* 只绑定类型码
            PolicyEvaluator.Verdict verdict = policies.evaluateAdmission(selected, true,
                new ResourceContext(request.requirement().resourceTypeCode(), null));
            run.stage(SelectionKind.OPERATION_ADMISSION, Stage.ADMISSION_CANDIDATES, StageOutcome.COMPLETED);
            if (!verdict.retained().isEmpty()) {
                return new AdmissionCheckResult(run.executionId(), run.evaluatedAt(), true, null);
            }
            return denied(run, selected.isEmpty() ? Reason.NO_CANDIDATE : Reason.CONDITION_NOT_MET);
        });
    }

    /**
     * 准入候选收集（网关快照构建）：全部要求一次装载，候选按条件身份完整保留、不按当前环境评估。
     *
     * @param request 候选收集请求
     * @return 每个要求对应的候选授权（没有候选的要求对应空列表）
     */
    public AdmissionCandidatesResult collectCandidates(AdmissionCandidatesRequest request) {
        ExecutorRequests.require(request, "request 不能为空");
        return kernel.execute(request.tenantId(), request.subject(), CallerContext.of(null), run -> {
            run.authorizationStage(AuthorizationStage.OPERATION_ADMISSION);
            run.registerRoots(request.requirements().stream().map(Objects::toString).toList());
            run.budget().input(request.requirements().size(), request.requirements().size());
            // 配置完整性校验先于主体短路：任一要求的操作定义缺失即配置故障
            Map<TypeOperation, Clause> clauses = requirementClauses(run, request.requirements());
            if (run.roles().isEmpty()) {
                run.stage(SelectionKind.OPERATION_ADMISSION, Stage.ADMISSION_CANDIDATES, StageOutcome.SKIPPED_NO_ROLE);
                return new AdmissionCandidatesResult(run.executionId(), run.evaluatedAt(), Map.of(), Map.of());
            }
            Map<TypeOperation, List<GrantFact>> selected = select(run, clauses);
            PolicyEvaluator policies = run.policies();
            // 全部准入要求的条件 ID 合并一次预载，避免按路由要求循环 N+1 读缓存/查库
            policies.preloadAll(selected.values());
            Map<TypeOperation, List<GrantFact>> candidates = new LinkedHashMap<>();
            Map<Long, CompiledCelCondition> conditions = new LinkedHashMap<>();
            selected.forEach((requirement, raw) -> {
                List<GrantFact> retained = policies.evaluateAdmission(raw, false,
                    new ResourceContext(requirement.resourceTypeCode(), null)).retained();
                candidates.put(requirement, retained);
                // 带条件候选的生效条件（已在准入求值核过可用）随候选交给快照投影，零额外 I/O
                for (GrantFact fact : retained) {
                    CompiledCelCondition condition = policies.compiledCondition(fact);
                    if (condition != null) {
                        conditions.put(fact.permissionId(), condition);
                    }
                }
            });
            run.stage(SelectionKind.OPERATION_ADMISSION, Stage.ADMISSION_CANDIDATES, StageOutcome.COMPLETED);
            return new AdmissionCandidatesResult(run.executionId(), run.evaluatedAt(), candidates, conditions);
        });
    }

    private static AdmissionCheckResult denied(RunContext run, Reason reason) {
        return new AdmissionCheckResult(run.executionId(), run.evaluatedAt(), false, reason);
    }

    /**
     * 准入要求 → 候选配对（资源类型 + 能命中该操作的授权操作 ID 集合，按蕴含边闭包展开）。
     * 操作定义不存在或类型目录为空属配置故障，直接抛出。
     */
    private Map<TypeOperation, Clause> requirementClauses(RunContext run, Set<TypeOperation> requirements) {
        Map<TypeOperation, OperationDefinition> targets = facts.resolveOperations(run, requirements);
        Set<Integer> types = new LinkedHashSet<>();
        targets.values().forEach(target -> types.add(target.resourceType()));
        Map<Integer, OperationCatalog> catalogs = facts.catalogs(run, types);
        Map<TypeOperation, Clause> clauses = new LinkedHashMap<>();
        for (TypeOperation requirement : requirements) {
            OperationDefinition target = targets.get(requirement);
            OperationCatalog catalog = target == null ? null : catalogs.get(target.resourceType());
            if (target == null || catalog == null) {
                throw new AdmissionConfigurationException("准入要求不存在或损坏: " + requirement);
            }
            clauses.put(requirement, new Clause(target.resourceType(), catalog.covering(target.id()), Set.of()));
        }
        return clauses;
    }

    /**
     * 结构核查后的候选选择：逐要求从同一次装载的候选超集里按配对还原。
     * 无效行只告警剔除，不放大为配置故障——其余有效候选仍可进入。
     */
    private Map<TypeOperation, List<GrantFact>> select(RunContext run, Map<TypeOperation, Clause> clauses) {
        Map<Integer, Set<Long>> operationIds = new LinkedHashMap<>();
        clauses.values().forEach(clause ->
            operationIds.computeIfAbsent(clause.type(), ignored -> new LinkedHashSet<>()).addAll(clause.operationIds()));
        List<GrantFact> loaded = facts.admissionGrants(run, operationIds);
        Set<Long> parentIds = new LinkedHashSet<>();
        loaded.stream().map(GrantFact::dependOn).filter(Objects::nonNull).forEach(parentIds::add);
        Map<Long, GrantFact> parents = facts.admissionParents(run, parentIds);
        List<GrantFact> structured = new ArrayList<>();
        for (GrantFact fact : loaded) {
            if (validStructure(fact, parents.get(fact.dependOn()))) {
                structured.add(fact);
            } else {
                log.warn("Admission invalid grant structure: tenantId={}, permissionId={}, dependOn={}",
                    run.tenantId(), fact.permissionId(), fact.dependOn());
            }
        }
        DecisionCore.StageCandidates candidates = new DecisionCore.StageCandidates(Stage.ADMISSION_CANDIDATES,
            structured, kernel.candidateIndexEnabled(), clauses.values().stream().map(List::of).toList());
        Map<TypeOperation, List<GrantFact>> selected = new LinkedHashMap<>();
        clauses.forEach((requirement, clause) -> {
            run.budget().checkpoint();
            List<GrantFact> matched = candidates.select(List.of(clause));
            run.budget().candidates(matched.size());
            selected.put(requirement, matched);
        });
        return selected;
    }

    /**
     * 候选行结构有效性：整类行不带实体、实例行必须带实体；依赖父权限的子行要求父行存在、
     * 父行自身是主授权、同一角色，且子行不挂条件（公共或内联）、不可转授。
     */
    private static boolean validStructure(GrantFact fact, GrantFact parent) {
        if (!validScope(fact)) return false;
        return fact.dependOn() == null
            || parent != null && parent.dependOn() == null && validScope(parent)
            && Objects.equals(parent.roleId(), fact.roleId())
            && !fact.hasCondition() && !Boolean.TRUE.equals(fact.canGrant());
    }

    private static boolean validScope(GrantFact fact) {
        return Boolean.TRUE.equals(fact.scopeAll()) ? fact.resourceEntityId() == null
            : Boolean.FALSE.equals(fact.scopeAll()) && fact.resourceEntityId() != null;
    }
}
