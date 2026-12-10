package cn.ac.fage.accessmesh.access.engine.kernel;

import cn.ac.fage.accessmesh.access.engine.core.BatchConditionEvaluator;
import cn.ac.fage.accessmesh.access.engine.core.BatchConditionEvaluator.RuleStatus;
import cn.ac.fage.accessmesh.access.engine.vo.RolePermEntry;
import cn.ac.fage.accessmesh.perm.common.cel.CompiledCelCondition;

import java.util.List;
import java.util.Set;

/**
 * 条件求值端口：{@link PolicyEvaluator} 对条件存储的唯一依赖边界（T-ACCESS-173 过渡边界）。
 * <p>
 * 执行器只经由 {@link PolicyEvaluator} 消费条件结论，不直接接触条件表达式的结构与存储。
 * 实现对接共享 CEL 运行时（里程碑 2C，T-ACCESS-175）：公共条件模板与授权行内联条件同一语法、
 * 同一变量集，按 {@link ConditionEnvironment} 绑定 request/subject/resource 三维变量；
 * {@code PolicyEvaluator} 的「先条件、后互斥」求值序与各执行器不变。
 * </p>
 */
public interface ConditionEvaluator {

    /** 打开一次执行的条件求值器：规则快照为请求级增量，同一条规则在一次执行内至多回源一次。 */
    Session open(Long tenantId);

    /** 请求级条件求值器。 */
    interface Session {

        /** 增量预载公共条件；已在快照中的 ID（含失败态）跳过，空集无操作。 */
        void preload(Set<Long> conditionIds);

        /**
         * 已预载公共条件的可用状态：零 I/O，不评当前环境。必须在 {@link #preload} 之后读取。
         * 禁用、缺失或编译失败的条件都不是 {@code OK}。
         */
        RuleStatus ruleStatus(Long conditionId);

        /**
         * 内联条件表达式的可用状态：零 I/O，不评当前环境；编译失败或空白返回 {@link RuleStatus#INVALID}。
         */
        RuleStatus inlineStatus(String expression);

        /**
         * 已预载且可用的公共条件的编译结果（规范化文本、哈希、可下发属性）：零 I/O，
         * 不可用或编译失败返回 null。准入快照投影据此下发可本地求值的公共条件文本。
         */
        CompiledCelCondition compiledRule(Long conditionId);

        /**
         * 内联条件表达式的编译结果：零 I/O，空白或编译失败返回 null。
         * 准入快照投影据此下发可本地求值的内联条件文本。
         */
        CompiledCelCondition compiledInline(String expression);

        /**
         * 按求值环境评估条目的条件，返回通过的条目。无条件条目通过；
         * 条件不可用或求值失败的条目拒绝（失败即不放行）。
         *
         * @param entries      待评估条目（携带公共条件 ID 或内联表达式）
         * @param environment  求值环境（请求级唯一；资源上下文取本次求值的被访问资源）
         */
        List<RolePermEntry> evaluate(List<RolePermEntry> entries, ConditionEnvironment environment);
    }
}
