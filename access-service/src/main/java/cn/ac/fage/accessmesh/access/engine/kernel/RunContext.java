package cn.ac.fage.accessmesh.access.engine.kernel;

import cn.ac.fage.accessmesh.access.engine.core.BatchPermMutexEvaluator.MutexRuleRef;
import cn.ac.fage.accessmesh.access.engine.kernel.EngineLimits.Budget;
import cn.ac.fage.accessmesh.access.resource.dto.req.ResourceResolveKey;
import cn.ac.fage.accessmesh.access.resource.entity.ResourceEntity;
import cn.ac.fage.accessmesh.access.role.entity.AbstractRole;
import cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConflictDomainService.RolePairRef;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceAssociationRuntime;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * 单次执行的运行态（重构方案 §3.1 共享内核）。
 * <p>
 * 一次执行一个实例：固定评估时刻（注入时钟）、主体解析结果、读取记忆、共享求值器与证据的宿主。
 * 禁止单例字段、ThreadLocal、跨请求或跨写复用——同一事务先写后再次执行必须创建新的运行态。
 * 执行结束由 {@link EngineKernel} 释放，证据输出先于释放。
 * </p>
 */
public final class RunContext {

    /** 主体解析方式。 */
    public enum SubjectResolution {

        /** User 主体：有效角色叠加角色互斥过滤。 */
        USER_EFFECTIVE_WITH_MUTEX,

        /** Roles 主体：显式角色视角，原样采用、不解析用户。 */
        EXPLICIT_ROLES
    }

    /** 授权阶段（证据日志与执行归属用）。 */
    public enum AuthorizationStage {

        /** 普通最终判定。 */
        FINAL_DECISION,

        /** 授权事实收集。 */
        FACT_COLLECTION,

        /** 操作准入。 */
        OPERATION_ADMISSION
    }

    /**
     * 互斥证据的归属。{@code affectedRootKeys} 在输出时取值：父判定被多个根项共享时，
     * 一条父证据关联全部受影响根项。
     */
    public interface EvidenceRef {

        /** 判定单元标识（根项 key 或父判定的内部标识）。 */
        String unitId();

        /** 受影响的根项 key。 */
        Collection<String> affectedRootKeys();
    }

    /** 一次实际执行的父判定及其证据标识；同值父要求在一次执行内只判定一次。 */
    public static final class ParentTrace implements EvidenceRef {
        private final String unitId;
        private final Set<String> affectedRootKeys = new LinkedHashSet<>();

        ParentTrace(String unitId) {
            this.unitId = unitId;
        }

        /** 登记一个引用本次父判定的根项。 */
        public void affect(String rootKey) {
            affectedRootKeys.add(rootKey);
        }

        @Override
        public String unitId() {
            return unitId;
        }

        @Override
        public Collection<String> affectedRootKeys() {
            return Collections.unmodifiableSet(affectedRootKeys);
        }
    }

    /** 一条权限互斥命中证据：归属单元 + 命中阶段 + 规则引用。 */
    record MutexEvidence(EvidenceRef ref, Stage stage, MutexRuleRef hit) {}

    /** 读取记忆只属于本次执行；key 不存在=未读取，Optional.empty=已读取但无值。 */
    static final class Memory {
        // ===== 关联过滤（AssociationFilter）=====
        final Set<Integer> associationTypesLoaded = new LinkedHashSet<>();
        final Map<Integer, ResourceAssociationRuntime.TypeRule> associationRules = new LinkedHashMap<>();
        final Map<ParentRequirement, ResourceAssociationRuntime.Context> associationContexts = new LinkedHashMap<>();
        final Map<ParentRequirement, Integer> associationContextRuleCounts = new LinkedHashMap<>();
        final Map<ParentRequirement, Set<Long>> associationResourcesLoaded = new LinkedHashMap<>();
        final Map<ParentRequirement, Map<Long, ResourceEntity>> associationResources = new LinkedHashMap<>();
        final Map<ParentRequirement, Map<Integer, List<ResourceDescription>>> exclusiveScopes = new LinkedHashMap<>();

        // ===== 身份与事实读取（FactStore）=====
        final Map<String, Optional<Integer>> typeValues = new LinkedHashMap<>();
        final Map<Integer, Optional<String>> typeCodes = new LinkedHashMap<>();
        final Map<Integer, OperationCatalog> catalogs = new LinkedHashMap<>();
        final Map<TypeOperation, Optional<OperationDefinition>> operationKeys = new LinkedHashMap<>();
        final Map<ResourceResolveKey, Optional<Long>> resourceIds = new LinkedHashMap<>();
        final Map<Long, Optional<ResourceEntity>> resourceDescriptions = new LinkedHashMap<>();
        final Map<Long, Optional<AbstractRole>> roleDescriptions = new LinkedHashMap<>();
        final Map<ReadMode, Map<Long, List<GrantFact>>> listsByRole = new LinkedHashMap<>();
        final Map<Long, GrantFact> databaseFacts = new LinkedHashMap<>();
        final Map<Long, Optional<GrantFact>> admissionParents = new LinkedHashMap<>();
        final Map<FactStore.GrantLoad, List<GrantFact>> targetLoads = new LinkedHashMap<>();
        final Map<Long, Set<Long>> ancestorClosures = new LinkedHashMap<>();
        final Map<Long, Set<Long>> descendantClosures = new LinkedHashMap<>();
    }

    private final String executionId = UUID.randomUUID().toString();
    private final long tenantId;
    private final Subject subject;
    private final CallerContext caller;
    private final LocalDateTime evaluatedAt;
    private final Budget budget;
    private final ExecutionObserver observer;
    private final Map<ParentRequirement, ParentTrace> parents = new LinkedHashMap<>();
    final Map<ParentRequirement, DecisionCore.ParentVerdict> parentVerdicts = new LinkedHashMap<>();
    private List<String> rootKeys = List.of();
    private AuthorizationStage authorizationStage = AuthorizationStage.FACT_COLLECTION;
    final Memory memory = new Memory();
    private Supplier<PolicyEvaluator> policyFactory;
    private PolicyEvaluator policies;
    private Supplier<DecisionCore> decisionFactory;
    private DecisionCore decisions;
    private Set<Long> roles = Set.of();
    private SubjectResolution subjectResolution;
    private List<RolePairRef> roleHits = List.of();
    private final List<MutexEvidence> mutexEvidence = new ArrayList<>();
    private Throwable executionFailure;
    private boolean evidenceSubmitted;
    private boolean released;
    private int parentSequence;

    RunContext(long tenantId, Subject subject, CallerContext caller, ExecutionObserver observer, Budget budget) {
        this.tenantId = tenantId;
        this.subject = subject;
        this.caller = caller;
        this.observer = observer;
        this.budget = budget;
        this.evaluatedAt = observer.now();
    }

    public String executionId() {
        return executionId;
    }

    public long tenantId() {
        return tenantId;
    }

    public Subject subject() {
        return subject;
    }

    /** User 主体的用户 ID；Roles 视角返回 null。 */
    public Long userId() {
        return subject instanceof User user ? user.userId() : null;
    }

    /** 固定评估时刻：全部判定、父判定与条件评估共用同一时刻。 */
    public LocalDateTime evaluatedAt() {
        return evaluatedAt;
    }

    public CallerContext caller() {
        return caller;
    }

    /** 互斥过滤后的角色集；主体解析前为空集。 */
    public Set<Long> roles() {
        return roles;
    }

    public SubjectResolution subjectResolution() {
        return subjectResolution;
    }

    /**
     * 条件求值环境（CEL 变量绑定的输入）：可信客户端 IP + 固定评估时刻 + 调用方业务属性 +
     * 主体用户 + 本次求值的被访问资源。
     *
     * @param resource 被访问资源（resource.* 的绑定值）
     */
    public ConditionEnvironment conditionEnvironment(ResourceContext resource) {
        return new ConditionEnvironment(caller.clientIp(), evaluatedAt, caller.attributes(), userId(), resource);
    }

    public Budget budget() {
        return budget;
    }

    /** 本次执行的条件与权限互斥求值器（惰性创建，一次执行内复用同一份规则快照）。 */
    public PolicyEvaluator policies() {
        ensureOpen();
        if (policies == null) {
            policies = policyFactory.get();
        }
        return policies;
    }

    /** 本次执行的目标判定核心（与父判定记忆同生命周期）。 */
    public DecisionCore decisions() {
        ensureOpen();
        if (decisions == null) {
            decisions = decisionFactory.get();
        }
        return decisions;
    }

    void bindFactories(Supplier<PolicyEvaluator> policyFactory, Supplier<DecisionCore> decisionFactory) {
        this.policyFactory = policyFactory;
        this.decisionFactory = decisionFactory;
    }

    /** 登记一条权限互斥命中证据；输出由根级统一完成，这里只收集。 */
    public void recordMutexEvidence(EvidenceRef ref, Stage stage, List<MutexRuleRef> hits) {
        hits.forEach(hit -> mutexEvidence.add(new MutexEvidence(ref, stage, hit)));
        budget.evidence(hits.size());
    }

    /** 根项自身的证据归属。 */
    public static EvidenceRef rootEvidence(String key) {
        return new EvidenceRef() {
            @Override public String unitId() { return key; }
            @Override public Collection<String> affectedRootKeys() { return List.of(key); }
        };
    }

    /** 取得或创建父判定的证据归属；父判定不占调用方 key 空间，序号在本次执行内唯一。 */
    public ParentTrace parentTrace(ParentRequirement requirement) {
        ensureOpen();
        return parents.computeIfAbsent(requirement, ignored -> new ParentTrace("parent#" + ++parentSequence));
    }

    /** 阶段终态打点；打点失败由观察器吞掉，不影响查询结果。 */
    public void stage(QueryEngineMetrics.SelectionKind selection, Stage stage,
                      QueryEngineMetrics.StageOutcome outcome) {
        observer.stage(selection, stage, outcome);
    }

    /** 登记本次执行的全部根项 key（主体解析阶段的角色互斥证据关联全部根项）。 */
    public void registerRoots(Collection<String> keys) {
        this.rootKeys = List.copyOf(keys);
    }

    /** 标明本次执行所属的授权阶段（证据日志用）。 */
    public void authorizationStage(AuthorizationStage stage) {
        this.authorizationStage = Objects.requireNonNull(stage);
    }

    // ===== 内核内部 =====

    private void ensureOpen() {
        if (released) {
            throw new IllegalStateException("RunContext 已释放");
        }
    }

    Memory memory() {
        ensureOpen();
        return memory;
    }

    /** 记录主体解析结果（每请求一次；Roles 视角原样采用）。 */
    void resolveSubject(Set<Long> resolved, SubjectResolution resolution) {
        Set<Long> copy = new LinkedHashSet<>(resolved);
        copy.forEach(Objects::requireNonNull);
        this.roles = Collections.unmodifiableSet(copy);
        this.subjectResolution = resolution;
    }

    /** 主体解析阶段被角色互斥剔除的角色对（诊断轨迹用，按解析顺序）。 */
    public List<ConflictEvidence.RolePair> roleMutexHits() {
        return roleHits.stream()
            .map(pair -> new ConflictEvidence.RolePair(pair.firstRoleId(), pair.secondRoleId())).toList();
    }

    List<RolePairRef> roleHits() {
        return roleHits;
    }

    void roleHits(List<RolePairRef> hits) {
        budget.evidence(hits.size());
        this.roleHits = List.copyOf(hits);
    }

    List<MutexEvidence> mutexEvidence() {
        return mutexEvidence;
    }

    /** 记录执行中途技术失败：证据按「已确认阶段后出错」提交，主异常不被覆盖。 */
    void recordExecutionFailure(Throwable error) {
        if (executionFailure == null) {
            executionFailure = error;
        }
    }

    boolean executionFailed() {
        return executionFailure != null;
    }

    /** 首个技术失败（指标终态细分用：保留边界超限与技术故障分开）。 */
    Throwable executionFailure() {
        return executionFailure;
    }

    /** 根级受控输出幂等闸（一次执行至多输出一次证据）。 */
    boolean markEvidenceSubmitted() {
        if (evidenceSubmitted) {
            return false;
        }
        evidenceSubmitted = true;
        return true;
    }

    List<String> rootKeys() {
        return rootKeys;
    }

    AuthorizationStage authorizationStage() {
        return authorizationStage;
    }

    /** 释放可清理引用；运行态不跨请求存活。 */
    void release() {
        roles = Set.of();
        subjectResolution = null;
        policyFactory = null;
        policies = null;
        decisionFactory = null;
        decisions = null;
        parents.clear();
        parentVerdicts.clear();
        rootKeys = List.of();
        roleHits = List.of();
        mutexEvidence.clear();
        executionFailure = null;
        evidenceSubmitted = true;
        released = true;
    }
}
