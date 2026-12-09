package cn.ac.fage.accessmesh.access.engine.kernel;

import cn.ac.fage.accessmesh.access.engine.core.BatchConditionEvaluator;
import cn.ac.fage.accessmesh.access.engine.core.BatchConditionEvaluator.RuleStatus;
import cn.ac.fage.accessmesh.access.engine.vo.RolePermEntry;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 条件求值端口：{@link PolicyEvaluator} 对条件存储的唯一依赖边界（T-ACCESS-173 过渡边界）。
 * <p>
 * 执行器只经由 {@link PolicyEvaluator} 消费条件结论，不直接接触条件规则的结构与存储。
 * 当前实现对接既有 JSON 条件存储接口；里程碑 2C 接入 Google CEL 时只替换本端口的实现，
 * {@code PolicyEvaluator} 的「先条件、后互斥」求值序与各执行器不变。
 * </p>
 */
public interface ConditionEvaluator {

    /** 打开一次执行的条件求值器：规则快照为请求级增量，同一条规则在一次执行内至多回源一次。 */
    Session open(Long tenantId);

    /** 请求级条件求值器。 */
    interface Session {

        /** 增量预载条件规则；已在快照中的 ID（含失败态）跳过，空集无操作。 */
        void preload(Set<Long> conditionIds);

        /**
         * 已预载规则的可用状态：零 I/O，不评当前环境。必须在 {@link #preload} 之后读取。
         * 禁用、缺失或解析失败的规则都不是 {@code OK}。
         */
        RuleStatus ruleStatus(Long conditionId);

        /**
         * 按当前可信环境评估条目的条件，返回通过的条目。无条件条目通过；
         * 规则不可用的条目拒绝（失败即不放行）。
         *
         * @param entries    待评估条目（携带 conditionId 与 hasCondition）
         * @param evalContext 评估上下文（请求级唯一）
         */
        List<RolePermEntry> evaluate(List<RolePermEntry> entries, Map<String, Object> evalContext);
    }
}
