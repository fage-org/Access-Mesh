package cn.ac.fage.accessmesh.access.engine.kernel;

import cn.ac.fage.accessmesh.access.engine.core.BatchConditionEvaluator;
import cn.ac.fage.accessmesh.access.engine.core.BatchConditionEvaluator.RuleStatus;
import cn.ac.fage.accessmesh.access.engine.vo.RolePermEntry;
import cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConditionDomainService;
import cn.ac.fage.accessmesh.perm.common.cel.CompiledCelCondition;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * {@link ConditionEvaluator} 的实现：对接 CEL 条件存储接口
 * （{@link PermissionConditionDomainService#openBatchEvaluator}，公共条件经 {@code CONDITION_RULES}
 * 缓存读取，仅可用条件入正缓存，失败态评估时拒绝；内联条件表达式随授权行）。
 */
public final class DomainConditionEvaluator implements ConditionEvaluator {

    private final PermissionConditionDomainService conditions;

    public DomainConditionEvaluator(PermissionConditionDomainService conditions) {
        this.conditions = Objects.requireNonNull(conditions);
    }

    @Override
    public Session open(Long tenantId) {
        BatchConditionEvaluator batch = conditions.openBatchEvaluator(tenantId);
        return new Session() {
            @Override
            public void preload(Set<Long> conditionIds) {
                batch.preload(tenantId, conditionIds);
            }

            @Override
            public RuleStatus ruleStatus(Long conditionId) {
                return batch.ruleStatus(conditionId);
            }

            @Override
            public RuleStatus inlineStatus(String expression) {
                return batch.inlineStatus(expression);
            }

            @Override
            public CompiledCelCondition compiledRule(Long conditionId) {
                return batch.compiledRule(conditionId);
            }

            @Override
            public CompiledCelCondition compiledInline(String expression) {
                return batch.compiledInline(expression);
            }

            @Override
            public List<RolePermEntry> evaluate(List<RolePermEntry> entries, ConditionEnvironment environment) {
                return batch.evaluate(tenantId, entries, environment);
            }
        };
    }
}
