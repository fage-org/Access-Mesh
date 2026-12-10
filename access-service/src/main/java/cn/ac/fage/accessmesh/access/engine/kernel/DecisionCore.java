package cn.ac.fage.accessmesh.access.engine.kernel;

import cn.ac.fage.accessmesh.access.engine.core.BatchPermMutexEvaluator.MutexRuleRef;
import cn.ac.fage.accessmesh.access.engine.kernel.RunContext.EvidenceRef;
import cn.ac.fage.accessmesh.access.engine.kernel.RunContext.ParentTrace;
import cn.ac.fage.accessmesh.access.resource.dto.req.ResourceResolveKey;
import cn.ac.fage.accessmesh.access.resource.dto.req.ResourceResolveRequest;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 目标判定核心：判定执行器与范围查询的主资源权限判定共用的阶段算法。
 * <p>
 * 一个判定单元按「类型级阶段（TYPE_GRANT）→ 实例阶段（INSTANCE）」推进：类型级阶段只消费
 * scope_all 行；实例阶段按目标自身或其同类型祖先链消费实例行。每个阶段依次做
 * 候选选择 → 子权限的父绑定 → 条件与权限互斥求值（{@link PolicyEvaluator}，先条件后互斥）。
 * 判定目标在类型级阶段已有保留事实时跳过实例阶段；父判定（主资源权限判定）不跳过，
 * 两个阶段全部收集，使 scope_all 主授权与挂在具体主资源上的子权限互不遮蔽。
 * </p>
 * <p>
 * 子权限（depend_on 非空）只有在其父授权于当前主资源上下文中实际通过时才参与判定；
 * 没有主资源上下文时一律不计入。父判定按值在一次执行内只做一次。
 * </p>
 */
public final class DecisionCore {

    private final RunContext run;
    private final FactStore facts;

    DecisionCore(RunContext run, FactStore facts) {
        this.run = run;
        this.facts = facts;
    }

    /** 首次求值才打开条件与互斥求值器：无角色短路等不产生候选的执行不触发任何规则读取。 */
    private PolicyEvaluator policies() {
        return run.policies();
    }

    /** 父判定结论：是否通过、实际通过的主授权 ID、被这些主授权覆盖的父操作码。 */
    public record ParentVerdict(boolean passed, Set<Long> matchedPermissionIds, List<String> matchedOperationCodes) {

        /** 未通过：没有任何主授权在实际通过集合内。 */
        public static final ParentVerdict FAILED = new ParentVerdict(false, Set.of(), List.of());
    }

    /** 父判定的候选来源：调用方决定读哪里（点查精确查库；范围查询取与范围授权同一份清单）。 */
    @FunctionalInterface
    public interface ParentPools {

        /**
         * @param scopeAll       true 取类型级行，false 取实例行
         * @param parentEntityId 主资源实体 ID（未解析到时为 null，此时实例行必为空）
         * @param operationIds   资源类型 → 能命中父操作的授权操作 ID 集合
         */
        List<GrantFact> load(boolean scopeAll, Long parentEntityId, Map<Integer, Set<Long>> operationIds);
    }

    /** 子判定单元需要的父判定供给。 */
    @FunctionalInterface
    public interface ParentResolver {
        ParentVerdict resolve(ParentRequirement requirement);
    }

    /** 一个阶段的候选选择器：对同一装载批的全部判定单元复用（小批扫描、大批建索引）。 */
    public static final class StageCandidates {
        private final Stage stage;
        private final List<GrantFact> loaded;
        private final CandidateSelector indexed;

        public StageCandidates(Stage stage, List<GrantFact> loaded, boolean indexEnabled,
                               Collection<List<CandidateSelector.Clause>> clauseLists) {
            this.stage = stage;
            this.loaded = loaded;
            this.indexed = indexEnabled ? CandidateSelector.prepare(loaded, stage, clauseLists) : null;
        }

        /** 按配对从装载超集中还原本单元的候选（按装载顺序去重）。 */
        public List<GrantFact> select(List<CandidateSelector.Clause> clauses) {
            return indexed == null ? CandidateSelector.select(loaded, clauses, stage) : indexed.select(clauses);
        }
    }

    /**
     * 一个判定单元的执行状态。
     *
     * @param instanceTarget 是否定位实例（false=仅类型级，只执行类型级阶段）
     * @param shortCircuit   类型级阶段已有保留事实时是否跳过实例阶段
     * @param requirement    子权限所依赖的主资源上下文，可空
     * @param evidence       互斥证据归属
     */
    public final class Evaluation {
        private final boolean instanceTarget;
        private final boolean shortCircuit;
        private final ParentRequirement requirement;
        private final EvidenceRef evidence;
        private final Map<Stage, StageFacts> stages = new LinkedHashMap<>();
        private final Map<Stage, List<MutexRuleRef>> mutexHits = new LinkedHashMap<>();
        private boolean dependentExcluded;
        private boolean associationExcluded;
        private boolean shortCircuited;
        private ParentVerdict parent;
        private boolean parentResolved;
        private ParentTrace parentTrace;

        private Evaluation(boolean instanceTarget, boolean shortCircuit, ParentRequirement requirement,
                           EvidenceRef evidence) {
            this.instanceTarget = instanceTarget;
            this.shortCircuit = shortCircuit;
            this.requirement = requirement;
            this.evidence = evidence;
        }

        /** 类型级阶段是否已足以给出最终判定（此时实例阶段不再执行）。 */
        public boolean shortCircuited() {
            return shortCircuited;
        }

        public boolean retained() {
            return stages.values().stream().anyMatch(s -> !s.retainedAfterEvaluation().isEmpty());
        }

        public boolean hadRaw() {
            return stages.values().stream().anyMatch(s -> !s.rawAfterContext().isEmpty());
        }

        /** 拒绝原因；允许时为 null。 */
        public DenyReason reason() {
            if (retained()) return null;
            boolean conflict = mutexHits.values().stream().anyMatch(hits -> !hits.isEmpty());
            return hadRaw() ? (conflict ? DenyReason.PERMISSION_CONFLICT : DenyReason.CONDITION_NOT_MET)
                : associationExcluded ? DenyReason.RESOURCE_NOT_IN_PARENT_CONTEXT
                : dependentExcluded ? DenyReason.DEPENDENT_NOT_IN_PARENT_CONTEXT : DenyReason.NO_PERMISSION;
        }

        /** 候选事实里是否出现过条件（无论最终允许或拒绝）。 */
        public boolean conditionEvaluated() {
            return stages.values().stream().flatMap(s -> s.rawAfterContext().stream()).anyMatch(GrantFact::hasCondition);
        }

        /** 保留事实涉及的角色 ID（按阶段与装载顺序去重）；拒绝时为空。 */
        public List<Long> matchedRoleIds() {
            Set<Long> ids = new LinkedHashSet<>();
            stages.values().forEach(stage -> stage.retainedAfterEvaluation().forEach(f -> ids.add(f.roleId())));
            return List.copyOf(ids);
        }

        /** 保留事实的授权行 ID（按阶段与装载顺序去重）；拒绝时为空。 */
        public List<Long> matchedPermissionIds() {
            Set<Long> ids = new LinkedHashSet<>();
            stages.values().forEach(stage -> stage.retainedAfterEvaluation().forEach(f -> ids.add(f.permissionId())));
            return List.copyOf(ids);
        }

        /** 已执行阶段的不可变事实（绑定后原始事实 + 求值后保留事实）。 */
        public List<StageFacts> stageFacts() {
            return List.copyOf(stages.values());
        }

        /** 各阶段实际命中的权限互斥规则。 */
        public Map<Stage, List<MutexRuleRef>> mutexHits() {
            return Collections.unmodifiableMap(mutexHits);
        }

        /** 本次单元引用的父判定结论；未触发父判定时为 null。 */
        public ParentVerdict parent() {
            return parent;
        }

        public boolean dependentExcluded() {
            return dependentExcluded;
        }

        public boolean associationExcluded() {
            return associationExcluded;
        }

        /** 登记因关系适用性而被整条排除的目标子句。 */
        public void markAssociationExcluded() {
            this.associationExcluded = true;
        }

        /** 本次单元引用的父判定证据归属（含受影响根项）；未触发父判定时为 null。 */
        public ParentTrace parentTrace() {
            return parentTrace;
        }

        /**
         * 阶段第一步：登记候选规模、按需取得父判定结论、做子权限的父绑定，返回进入求值的原始候选。
         * <p>
         * 把一批单元的全部 {@code prepare} 排在全部 {@link #commitScoped} 之前，调用方就能按原始候选的并集
         * 一次预载条件规则（{@link #preload}），候选规模增大不增加规则装载次数。
         * </p>
         *
         * @param stage      阶段
         * @param selected   按配对选出的候选
         * @param applicable 其中通过关系适用性过滤的候选（无主资源上下文时与 selected 相同）
         * @param resolver   子权限候选出现时用于取得父判定结论
         */
        public List<GrantFact> prepare(Stage stage, List<GrantFact> selected, List<GrantFact> applicable,
                                       ParentResolver resolver) {
            run.budget().checkpoint();
            run.budget().candidates(selected.size());
            associationExcluded |= applicable.size() < selected.size();
            boolean hasDependent = applicable.stream().anyMatch(f -> f.dependOn() != null);
            // 父判定惰性：只有出现子权限候选时才需要父上下文，纯主授权候选不触发
            if (requirement != null && hasDependent && !parentResolved) {
                parentTrace = run.parentTrace(requirement);
                parentTrace.affect(evidence.unitId());
                parent = resolver.resolve(requirement);
                parentResolved = true;
            }
            Set<Long> parentIds = parent == null ? Set.of() : parent.matchedPermissionIds();
            List<GrantFact> raw = bind(applicable, parentIds);
            // 仅类型级的单元里，子行本来就不属于有效选择；只有定位实例的单元才把排除解释为父上下文不匹配
            if (instanceTarget && raw.size() < applicable.size()) {
                dependentExcluded = true;
            }
            return raw;
        }

        /**
         * 阶段第二步（按被访问资源分组）：各组条件按各自的资源上下文评估，权限互斥在并集上判定；
         * 阶段事实取各组原始候选的并集（按授权行 ID 去重）。调用方须已对整批候选完成条件规则预载，
         * 这里不再触发规则装载以外的 I/O。
         *
         * @param stage  阶段
         * @param groups 被访问资源 → 该资源下 {@link #prepare} 返回的原始候选
         */
        public void commitScoped(Stage stage, List<PolicyEvaluator.ScopedFacts> groups) {
            run.budget().checkpoint();
            List<GrantFact> raw = new ArrayList<>();
            Set<Long> seen = new LinkedHashSet<>();
            groups.forEach(group -> group.raw().forEach(fact -> {
                if (seen.add(fact.permissionId())) {
                    raw.add(fact);
                }
            }));
            finish(stage, raw, policies().evaluateGroups(groups));
        }

        private void finish(Stage stage, List<GrantFact> raw, PolicyEvaluator.Verdict verdict) {
            run.budget().checkpoint();
            run.recordMutexEvidence(evidence, stage, verdict.triggeredRules());
            StageFacts.Status status = !verdict.retained().isEmpty() ? StageFacts.Status.PRESENT
                : raw.isEmpty() ? StageFacts.Status.NO_MATCH : StageFacts.Status.FILTERED_EMPTY;
            stages.put(stage, new StageFacts(stage, raw, verdict.retained(), status));
            mutexHits.put(stage, verdict.triggeredRules());
            if (shortCircuit && stage == Stage.TYPE_GRANT && !verdict.retained().isEmpty()) {
                shortCircuited = true;
            }
        }
    }

    /** 新建一个判定单元。 */
    public Evaluation evaluation(boolean instanceTarget, boolean shortCircuit, ParentRequirement requirement,
                                 EvidenceRef evidence) {
        return new Evaluation(instanceTarget, shortCircuit, requirement, evidence);
    }

    /** 一批候选的条件规则合并预载：各单元引用的条件 ID 并集一次装载，随后求值零 I/O。 */
    public void preload(Collection<List<GrantFact>> rawUnits) {
        policies().preloadAll(rawUnits);
    }

    /**
     * 主资源权限判定（一次执行内按父要求值只判定一次）。
     * <p>
     * 父目标 = 父资源上的全部父操作，只看目标自身（不沿祖先链）、不带更上层的父上下文；
     * 两个阶段全部收集，保留事实的并集即「当前主资源上下文中实际通过的主授权」。
     * 父操作在该类型下不存在时判定不通过。
     * </p>
     */
    public ParentVerdict parent(ParentRequirement requirement, ParentPools pools) {
        ParentVerdict known = run.parentVerdicts.get(requirement);
        if (known != null) {
            return known;
        }
        ParentTrace trace = run.parentTrace(requirement);
        Set<TypeOperation> requested = requirement.operationCodes().stream()
            .map(code -> new TypeOperation(requirement.resourceTypeCode(), code)).collect(Collectors.toCollection(LinkedHashSet::new));
        Map<TypeOperation, OperationDefinition> definitions = facts.resolveOperations(run, requested);
        Map<Integer, Set<Long>> operationIds = new LinkedHashMap<>();
        definitions.values().forEach(op -> operationIds
            .computeIfAbsent(op.resourceType(), ignored -> new LinkedHashSet<>())
            .addAll(facts.catalogs(run, Set.of(op.resourceType())).get(op.resourceType()).covering(op.id())));
        if (operationIds.isEmpty()) {
            return remember(requirement, ParentVerdict.FAILED);
        }
        Long parentEntityId = parentId(requirement);
        List<GrantFact> scopePool = pools.load(true, parentEntityId, operationIds);
        List<GrantFact> instancePool = parentEntityId == null ? List.of() : pools.load(false, parentEntityId, operationIds);
        Evaluation evaluation = new Evaluation(true, false, null, trace);
        List<CandidateSelector.Clause> typeClauses = new ArrayList<>();
        List<CandidateSelector.Clause> instanceClauses = new ArrayList<>();
        operationIds.forEach((type, ids) -> {
            typeClauses.add(new CandidateSelector.Clause(type, ids, Set.of()));
            if (parentEntityId != null) {
                instanceClauses.add(new CandidateSelector.Clause(type, ids, Set.of(parentEntityId)));
            }
        });
        List<GrantFact> typeSelected = new StageCandidates(Stage.TYPE_GRANT, scopePool, false, List.of()).select(typeClauses);
        List<GrantFact> instanceSelected = new StageCandidates(Stage.INSTANCE, instancePool, false, List.of()).select(instanceClauses);
        List<GrantFact> typeRaw = evaluation.prepare(Stage.TYPE_GRANT, typeSelected, typeSelected, ignored -> ParentVerdict.FAILED);
        List<GrantFact> instanceRaw = evaluation.prepare(Stage.INSTANCE, instanceSelected, instanceSelected, ignored -> ParentVerdict.FAILED);
        preload(List.of(typeRaw, instanceRaw));
        // 父目标自身没有更上层的主资源上下文：子权限行一律不计入。
        // 被访问资源 = 主资源（条件 resource.* 的绑定值）；主资源未定位到实体时只有类型码
        ResourceContext accessed = new ResourceContext(requirement.resourceTypeCode(),
            parentEntityCode(parentEntityId, typeRaw, instanceRaw));
        evaluation.commitScoped(Stage.TYPE_GRANT, List.of(new PolicyEvaluator.ScopedFacts(accessed, typeRaw)));
        evaluation.commitScoped(Stage.INSTANCE, List.of(new PolicyEvaluator.ScopedFacts(accessed, instanceRaw)));
        if (!evaluation.retained()) {
            return remember(requirement, ParentVerdict.FAILED);
        }
        List<GrantFact> retained = evaluation.stageFacts().stream()
            .flatMap(stage -> stage.retainedAfterEvaluation().stream()).toList();
        List<String> matched = definitions.entrySet().stream().filter(entry -> {
            OperationDefinition requestedOp = entry.getValue();
            OperationCatalog catalog = facts.catalogs(run, Set.of(requestedOp.resourceType())).get(requestedOp.resourceType());
            return retained.stream().filter(fact -> Objects.equals(fact.resourceType(), requestedOp.resourceType()))
                .anyMatch(fact -> catalog.covers(fact.operationPermissionId(), requestedOp.id()));
        }).map(entry -> entry.getKey().operationCode()).distinct().sorted().toList();
        Set<Long> matchedIds = new LinkedHashSet<>();
        retained.forEach(fact -> matchedIds.add(fact.permissionId()));
        return remember(requirement, new ParentVerdict(true, Set.copyOf(matchedIds), matched));
    }

    /** 主资源的业务编码：主资源定位到实体、且候选里出现条件（需要绑定 resource.code）时才读描述。 */
    private String parentEntityCode(Long parentEntityId, List<GrantFact> typeRaw, List<GrantFact> instanceRaw) {
        if (parentEntityId == null) {
            return null;
        }
        boolean conditioned = Stream.of(typeRaw, instanceRaw).flatMap(List::stream).anyMatch(GrantFact::hasCondition);
        if (!conditioned) {
            return null;
        }
        ResourceDescription description = facts.resourceDescriptions(run, Set.of(parentEntityId)).get(parentEntityId);
        return description == null ? null : description.code();
    }

    private ParentVerdict remember(ParentRequirement requirement, ParentVerdict verdict) {
        run.parentVerdicts.put(requirement, verdict);
        return verdict;
    }

    private Long parentId(ParentRequirement requirement) {
        if (requirement.resource() instanceof ByEntityId entity) {
            return entity.entityId();
        }
        if (requirement.resource() instanceof ByCode code) {
            var request = new ResourceResolveRequest(requirement.resourceTypeCode(), code.code(), code.codeType(), code.domainCode());
            ResourceResolveKey key = request.toKey();
            return facts.resolveResources(run, List.of(request)).get(key);
        }
        return null;
    }

    /** 只保留主授权行，以及父授权在实际通过集合内的子权限行。 */
    public static List<GrantFact> bind(List<GrantFact> candidates, Set<Long> parentIds) {
        return candidates.stream().filter(f -> f.dependOn() == null || parentIds.contains(f.dependOn())).toList();
    }
}
