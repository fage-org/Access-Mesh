package cn.ac.fage.accessmesh.access.engine.kernel;

import cn.ac.fage.accessmesh.access.engine.core.BatchConditionEvaluator;
import cn.ac.fage.accessmesh.access.engine.core.BatchConditionEvaluator.RuleStatus;
import cn.ac.fage.accessmesh.access.engine.vo.RolePermEntry;
import cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConditionDomainService;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * {@link ConditionEvaluator} 的当前实现：对接既有 JSON 条件存储接口
 * （{@link PermissionConditionDomainService#openBatchEvaluator}，规则经 {@code CONDITION_RULES} 缓存读取，
 * 仅可用规则入正缓存，失败态评估时拒绝）。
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
            public List<RolePermEntry> evaluate(List<RolePermEntry> entries, Map<String, Object> evalContext) {
                return batch.evaluate(tenantId, entries, evalContext);
            }
        };
    }
}
