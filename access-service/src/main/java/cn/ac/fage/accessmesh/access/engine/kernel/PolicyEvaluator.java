package cn.ac.fage.accessmesh.access.engine.kernel;

import cn.ac.fage.accessmesh.access.engine.core.BatchConditionEvaluator.RuleStatus;
import cn.ac.fage.accessmesh.access.engine.core.BatchPermMutexEvaluator;
import cn.ac.fage.accessmesh.access.engine.core.BatchPermMutexEvaluator.MutexRuleRef;
import cn.ac.fage.accessmesh.access.engine.util.RolePermEntryMapper;
import cn.ac.fage.accessmesh.access.engine.vo.RolePermEntry;
import cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConflictDomainService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 共享内核组件④：条件与权限互斥的求值器（一次执行一个实例）。
 * <p>
 * 求值序固定为「先条件、后互斥」：条件先摘掉一端时，不再因剩下的另一端产生互斥命中。
 * 条件经 {@link ConditionEvaluator} 端口求值（{@code CONDITION_RULES} 缓存的查询侧消费点）；
 * 权限互斥按共同候选集合判定——规则两端同时在场才冲突，且两端全部剔除。
 * 本类只返回结论，不输出证据日志：互斥命中由调用方登记到 {@link RunContext}，根级统一输出。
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

    private final RunContext run;
    private final ConditionEvaluator.Session conditions;
    private final BatchPermMutexEvaluator mutex;
    private final RolePermEntryMapper entries;

    PolicyEvaluator(RunContext run, ConditionEvaluator conditionEvaluator,
                    PermissionConflictDomainService conflicts, RolePermEntryMapper entries) {
        this.run = run;
        this.conditions = conditionEvaluator.open(run.tenantId());
        this.mutex = conflicts.openBatchMutexEvaluator(run.tenantId());
        this.entries = Objects.requireNonNull(entries);
    }

    /** 预载一批事实引用的条件规则；评估面与准入在求值前调用，随后求值零 I/O。 */
    public void preload(List<GrantFact> raw) {
        preloadAll(List.of(raw));
    }

    /** 合并预载多批事实引用的条件规则（并集一次装载，避免逐目标/逐要求循环预载）。 */
    public void preloadAll(Collection<List<GrantFact>> batches) {
        Set<Long> ids = new LinkedHashSet<>();
        batches.forEach(raw -> raw.stream().filter(f -> f.hasCondition() && f.conditionId() != null)
            .map(GrantFact::conditionId).forEach(ids::add));
        preloadByIds(ids);
    }

    /** 预载指定的条件规则（多批候选的并集一次装载）。 */
    public void preloadByIds(Set<Long> conditionIds) {
        conditions.preload(conditionIds);
    }

    /**
     * 按当前可信环境评估：先条件、后权限互斥。
     * <p>
     * 条件引用不一致的行（hasCondition 与 conditionId 不同步）在评估面直接剔除并记错误日志。
     * </p>
     */
    public Verdict evaluate(List<GrantFact> raw) {
        if (raw.isEmpty()) return new Verdict(List.of(), List.of());
        diagnose(run.tenantId(), raw);
        List<GrantFact> eligible = raw.stream().filter(f -> f.hasCondition() == (f.conditionId() != null)).toList();
        List<RolePermEntry> adapted = eligible.stream().map(entries::toEntry).toList();
        if (!adapted.isEmpty()) {
            adapted = conditions.evaluate(adapted, run.evalContext());
        }
        List<MutexRuleRef> triggeredRules = List.of();
        if (!adapted.isEmpty()) {
            var computed = mutex.compute(adapted);
            adapted = computed.filtered();
            // 规则引用复用请求级已装载的互斥规则，零额外读取
            triggeredRules = mutex.describeRules(computed.triggeredRuleIds());
        }
        return verdict(raw, adapted, triggeredRules);
    }

    /**
     * 条件引用不一致（hasCondition 与 conditionId 不同步）属存储损坏：只记错误日志，由各口径决定是否剔除。
     * 不打开任何求值器，未评估的原始行读取同样可以调用。
     */
    public static void diagnose(Long tenantId, List<GrantFact> raw) {
        raw.stream().filter(f -> f.hasCondition() != (f.conditionId() != null)).forEach(f ->
            log.error("Inconsistent condition reference: tenantId={}, permissionId={}", tenantId, f.permissionId()));
    }

    /**
     * 准入求值：不执行权限互斥，也不做资源树闭包。
     * <p>
     * 先核结构——条件引用不一致的行剔除并记错误日志；带条件的行要求规则可用，
     * 不可用（缺失/禁用/解析失败）的行剔除并记告警，不得降级成无条件分支。
     * {@code online=true} 时再按当前环境评估本行条件，遇到第一条通过的即结束；
     * {@code online=false}（快照候选收集）不按当前环境过滤，完整保留可用分支的条件身份。
     * </p>
     *
     * @param online 是否按当前环境评估条件
     */
    public Verdict evaluateAdmission(List<GrantFact> raw, boolean online) {
        Map<String, Object> evalContext = online ? run.evalContext() : Map.of();
        List<GrantFact> retained = new ArrayList<>();
        for (GrantFact fact : raw) {
            if (fact.hasCondition() != (fact.conditionId() != null)) {
                log.error("Admission invalid condition reference: tenantId={}, permissionId={}",
                    run.tenantId(), fact.permissionId());
                continue;
            }
            if (fact.hasCondition()) {
                var status = conditions.ruleStatus(fact.conditionId());
                if (status != RuleStatus.OK) {
                    log.warn("Admission unavailable condition: tenantId={}, permissionId={}, conditionId={}, status={}",
                        run.tenantId(), fact.permissionId(), fact.conditionId(), status);
                    continue;
                }
            }
            if (!online || !conditions.evaluate(List.of(entries.toEntry(fact)), evalContext).isEmpty()) {
                retained.add(fact);
                if (online) {
                    return new Verdict(List.copyOf(retained), List.of());
                }
            }
        }
        return new Verdict(List.copyOf(retained), List.of());
    }

    private static Verdict verdict(List<GrantFact> raw, List<RolePermEntry> adapted, List<MutexRuleRef> triggeredRules) {
        Set<Long> retainedIds = new LinkedHashSet<>();
        adapted.forEach(e -> retainedIds.add(e.permissionId()));
        return new Verdict(raw.stream().filter(f -> retainedIds.contains(f.permissionId())).toList(), triggeredRules);
    }
}
