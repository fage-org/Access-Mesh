package cn.ac.fage.accessmesh.access.engine.kernel;

import cn.ac.fage.accessmesh.access.engine.core.BatchConditionEvaluator.RuleStatus;
import cn.ac.fage.accessmesh.access.engine.core.BatchPermMutexEvaluator;
import cn.ac.fage.accessmesh.access.engine.core.BatchPermMutexEvaluator.MutexRuleRef;
import cn.ac.fage.accessmesh.access.engine.util.RolePermEntryMapper;
import cn.ac.fage.accessmesh.access.engine.vo.RolePermEntry;
import cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConflictDomainService;
import cn.ac.fage.accessmesh.perm.common.cel.CompiledCelCondition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 共享内核组件④：条件与权限互斥的求值器（一次执行一个实例）。
 * <p>
 * 求值序固定为「先条件、后互斥」：条件先摘掉一端时，不再因剩下的另一端产生互斥命中。
 * 条件经 {@link ConditionEvaluator} 端口求值（CEL，按 {@link ConditionEnvironment} 绑定
 * request/subject/resource 变量）；权限互斥按共同候选集合判定——规则两端同时在场才冲突，
 * 且两端全部剔除。本类只返回结论，不输出证据日志：互斥命中由调用方登记到 {@link RunContext}，
 * 根级统一输出。
 * </p>
 * <p>
 * 资源上下文（T-ACCESS-175）：{@code resource.*} 取被访问资源。判定目标给出显式的被访问资源
 * （{@link #evaluate(List, ResourceContext)}，或一个单元内多个资源经 {@link #evaluateGroups}）；
 * 没有单一被访问资源的清单收集/范围查询按「授权行自身资源」绑定（{@link #evaluate(List)}）。
 * </p>
 */
public final class PolicyEvaluator {

    private static final Logger log = LoggerFactory.getLogger(PolicyEvaluator.class);

    /**
     * 一次求值的结论。
     *
     * @param retained       求值后保留的授权事实
     * @param triggeredRules 实际命中的权限互斥规则（条件剔除后两端仍在场的规则）
     */
    public record Verdict(List<GrantFact> retained, List<MutexRuleRef> triggeredRules) {}

    /**
     * 一个资源上下文下的原始候选。
     *
     * @param resource 被访问资源；null 表示该组不带条件，无需绑定
     * @param raw      进入求值的原始候选
     */
    public record ScopedFacts(ResourceContext resource, List<GrantFact> raw) {}

    private final RunContext run;
    private final ConditionEvaluator.Session conditions;
    private final BatchPermMutexEvaluator mutex;
    private final RolePermEntryMapper entries;
    private final FactStore facts;

    PolicyEvaluator(RunContext run, ConditionEvaluator conditionEvaluator,
                    PermissionConflictDomainService conflicts, RolePermEntryMapper entries, FactStore facts) {
        this.run = run;
        this.conditions = conditionEvaluator.open(run.tenantId());
        this.mutex = conflicts.openBatchMutexEvaluator(run.tenantId());
        this.entries = Objects.requireNonNull(entries);
        this.facts = Objects.requireNonNull(facts);
    }

    /** 预载一批事实引用的公共条件；评估面与准入在求值前调用，随后求值零 I/O。 */
    public void preload(List<GrantFact> raw) {
        preloadAll(List.of(raw));
    }

    /** 合并预载多批事实引用的公共条件（并集一次装载，避免逐目标/逐要求循环预载）。 */
    public void preloadAll(Collection<List<GrantFact>> batches) {
        Set<Long> ids = new LinkedHashSet<>();
        batches.forEach(raw -> raw.stream().filter(f -> f.hasCondition() && f.conditionId() != null)
            .map(GrantFact::conditionId).forEach(ids::add));
        preloadByIds(ids);
    }

    /** 预载指定的公共条件（多批候选的并集一次装载）。 */
    public void preloadByIds(Set<Long> conditionIds) {
        conditions.preload(conditionIds);
    }

    /**
     * 按授权行自身资源求值（清单收集、范围查询——没有单一的被访问资源）。
     * <p>
     * 带条件的行按自身「类型 + 实例」分组，各组的 {@code resource.typeCode}/{@code code} 取该行
     * 所授权的资源（整类授权行只有类型码）；不带条件的行不经条件求值。
     * </p>
     */
    public Verdict evaluate(List<GrantFact> raw) {
        return evaluateScoped(selfResourceGroups(raw));
    }

    /**
     * 一个判定单元内多个被访问资源分组求值：条件逐组按各自的资源上下文评估，
     * 任一组通过的候选即保留；权限互斥在全部组通过条件的候选并集上判定（集合语义不变）。
     */
    public Verdict evaluateGroups(List<ScopedFacts> groups) {
        return evaluateScoped(groups);
    }

    /**
     * 按当前可信环境评估：先条件、后权限互斥。
     * <p>
     * 条件引用不一致的行（hasCondition 与公共/内联条件列不同步）在评估面直接剔除并记错误日志。
     * </p>
     */
    private Verdict evaluateScoped(List<ScopedFacts> groups) {
        List<GrantFact> raw = distinctFacts(groups);
        if (raw.isEmpty()) return new Verdict(List.of(), List.of());
        diagnose(run.tenantId(), raw);
        List<RolePermEntry> eligible = new ArrayList<>();
        for (ScopedFacts group : groups) {
            List<GrantFact> consistent = group.raw().stream().filter(GrantFact::conditionConsistent).toList();
            if (!consistent.isEmpty()) {
                eligible.addAll(conditions.evaluate(consistent.stream().map(entries::toEntry).toList(),
                    run.conditionEnvironment(group.resource())));
            }
        }
        List<MutexRuleRef> triggeredRules = List.of();
        if (!eligible.isEmpty()) {
            var computed = mutex.compute(eligible);
            eligible = computed.filtered();
            // 规则引用复用请求级已装载的互斥规则，零额外读取
            triggeredRules = mutex.describeRules(computed.triggeredRuleIds());
        }
        return verdict(raw, eligible, triggeredRules);
    }

    /** 同一事实可被多个资源分组选中（整类授权行），求值面按授权行 ID 去重并保持装载顺序。 */
    private static List<GrantFact> distinctFacts(List<ScopedFacts> groups) {
        Set<Long> seen = new LinkedHashSet<>();
        List<GrantFact> raw = new ArrayList<>();
        for (ScopedFacts group : groups) {
            for (GrantFact fact : group.raw()) {
                if (seen.add(fact.permissionId())) {
                    raw.add(fact);
                }
            }
        }
        return raw;
    }

    /**
     * 按授权行自身资源分组：不带条件的行归入无需绑定的一组；带条件的行按「类型值 + 实例 ID」分组，
     * 类型码与实例编码批量解析（仅存在带条件的行时才读取）。
     */
    private List<ScopedFacts> selfResourceGroups(List<GrantFact> raw) {
        List<GrantFact> unconditioned = new ArrayList<>();
        Map<OwnResource, List<GrantFact>> conditioned = new LinkedHashMap<>();
        for (GrantFact fact : raw) {
            if (fact.hasCondition()) {
                conditioned.computeIfAbsent(new OwnResource(fact.resourceType(), fact.resourceEntityId()),
                    ignored -> new ArrayList<>()).add(fact);
            } else {
                unconditioned.add(fact);
            }
        }
        List<ScopedFacts> groups = new ArrayList<>();
        if (!unconditioned.isEmpty()) {
            groups.add(new ScopedFacts(null, unconditioned));
        }
        if (conditioned.isEmpty()) {
            return groups;
        }
        Set<Integer> types = new LinkedHashSet<>();
        Set<Long> entityIds = new LinkedHashSet<>();
        conditioned.keySet().forEach(key -> {
            if (key.type() != null) types.add(key.type());
            if (key.entityId() != null) entityIds.add(key.entityId());
        });
        Map<Integer, String> typeCodes = types.isEmpty() ? Map.of() : facts.typeCodes(run, types);
        Map<Long, ResourceDescription> descriptions = entityIds.isEmpty() ? Map.of() : facts.resourceDescriptions(run, entityIds);
        conditioned.forEach((key, factsOfKey) -> {
            ResourceDescription description = key.entityId() == null ? null : descriptions.get(key.entityId());
            groups.add(new ScopedFacts(
                new ResourceContext(typeCodes.get(key.type()), description == null ? null : description.code()),
                factsOfKey));
        });
        return groups;
    }

    /** 授权行自身资源的分组键：类型值 + 实例 ID（整类授权行实例为空）。 */
    private record OwnResource(Integer type, Long entityId) {}

    /**
     * 准入求值：不执行权限互斥，也不做资源树闭包。
     * <p>
     * 先核结构——条件引用不一致的行剔除并记错误日志；引用公共条件的行要求条件可用，
     * 不可用（缺失/禁用/编译失败）的行剔除并记告警，内联条件编译失败的行同样剔除，不得降级成无条件分支。
     * {@code online=true} 时再按当前环境评估本行条件，遇到第一条通过的即结束；
     * {@code online=false}（快照候选收集）不按当前环境过滤，完整保留可用分支的条件身份。
     * </p>
     *
     * @param online   是否按当前环境评估条件
     * @param accessed 准入要求所属的资源上下文（类型码；未定位实例时 code 为空）
     */
    public Verdict evaluateAdmission(List<GrantFact> raw, boolean online, ResourceContext accessed) {
        ConditionEnvironment environment = run.conditionEnvironment(accessed);
        List<GrantFact> retained = new ArrayList<>();
        for (GrantFact fact : raw) {
            if (!fact.conditionConsistent()) {
                log.error("Admission invalid condition reference: tenantId={}, permissionId={}",
                    run.tenantId(), fact.permissionId());
                continue;
            }
            if (fact.conditionId() != null) {
                var status = conditions.ruleStatus(fact.conditionId());
                if (status != RuleStatus.OK) {
                    log.warn("Admission unavailable condition: tenantId={}, permissionId={}, conditionId={}, status={}",
                        run.tenantId(), fact.permissionId(), fact.conditionId(), status);
                    continue;
                }
            } else if (fact.inlineCondition() != null) {
                var status = conditions.inlineStatus(fact.inlineCondition());
                if (status != RuleStatus.OK) {
                    log.warn("Admission invalid inline condition: tenantId={}, permissionId={}, status={}",
                        run.tenantId(), fact.permissionId(), status);
                    continue;
                }
            }
            if (!online || !conditions.evaluate(List.of(entries.toEntry(fact)), environment).isEmpty()) {
                retained.add(fact);
                if (online) {
                    return new Verdict(List.copyOf(retained), List.of());
                }
            }
        }
        return new Verdict(List.copyOf(retained), List.of());
    }

    /**
     * 候选行生效条件的编译结果（规范化文本、哈希、可下发属性），零 I/O：公共条件取请求级预载快照，
     * 内联条件取行上表达式并编译；无条件行、条件不可用或编译失败返回 null。准入快照投影据此下发
     * 可本地求值的条件文本——可下发与否取表达式自身的静态分析结果，不读授权行上的置位。
     */
    public CompiledCelCondition compiledCondition(GrantFact fact) {
        if (fact.conditionId() != null) {
            return conditions.compiledRule(fact.conditionId());
        }
        return fact.inlineCondition() == null ? null : conditions.compiledInline(fact.inlineCondition());
    }

    /**
     * 条件引用不一致（hasCondition 与公共/内联条件列不同步）属存储损坏：只记错误日志，由各口径决定是否剔除。
     * 不打开任何求值器，未评估的原始行读取同样可以调用。
     */
    public static void diagnose(Long tenantId, List<GrantFact> raw) {
        raw.stream().filter(f -> !f.conditionConsistent()).forEach(f ->
            log.error("Inconsistent condition reference: tenantId={}, permissionId={}", tenantId, f.permissionId()));
    }

    private static Verdict verdict(List<GrantFact> raw, List<RolePermEntry> adapted, List<MutexRuleRef> triggeredRules) {
        Set<Long> retainedIds = new LinkedHashSet<>();
        adapted.forEach(e -> retainedIds.add(e.permissionId()));
        return new Verdict(raw.stream().filter(f -> retainedIds.contains(f.permissionId())).toList(), triggeredRules);
    }
}
