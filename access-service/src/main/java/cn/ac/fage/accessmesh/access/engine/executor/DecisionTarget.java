package cn.ac.fage.accessmesh.access.engine.executor;

import cn.ac.fage.accessmesh.access.engine.kernel.QueryValidationException;
import cn.ac.fage.accessmesh.access.engine.kernel.ByCode;
import cn.ac.fage.accessmesh.access.engine.kernel.ByEntityId;
import cn.ac.fage.accessmesh.access.engine.kernel.ParentRequirement;
import cn.ac.fage.accessmesh.access.engine.kernel.ResourceRef;
import cn.ac.fage.accessmesh.access.engine.kernel.TargetClause;
import cn.ac.fage.accessmesh.access.engine.kernel.TypeOnly;
import cn.ac.fage.accessmesh.access.engine.kernel.TypeOperation;

import java.util.List;

/**
 * 一个判定目标：一组「类型—操作 × 资源引用」子句构成的共同候选集合。
 * <p>
 * 不是逐子句先求布尔再或/与——本目标的全部子句的候选合在一起评估，评估后有保留事实即允许。
 * 目标要么全部子句为类型级（{@link TypeOnly}，只判定类型级授权），要么全部定位实例
 * （{@link ByCode} / {@link ByEntityId}）；两种子句不得混在一个目标里。
 * 实例目标可以要求沿同类型祖先链取授权（授父覆盖子），并可以声明子权限所依赖的主资源上下文。
 * 结构错误在构造时以 {@link QueryValidationException} 拒绝（零权限 I/O）。
 * </p>
 *
 * @param key              目标键，非空；同一请求内唯一，结果按它取回
 * @param clauses          子句，非空
 * @param inheritAncestors 实例目标是否沿同类型祖先链取授权（类型级目标无意义）
 * @param parentContext    主资源上下文，可空；给出时子权限行只有在其父授权于该主资源上通过时才计入
 * @param includeExplain   是否在结果里附带诊断轨迹
 */
public record DecisionTarget(String key, List<TargetClause> clauses, boolean inheritAncestors,
                             ParentRequirement parentContext, boolean includeExplain) {

    public DecisionTarget {
        if (key == null || key.isBlank()) {
            throw new QueryValidationException("目标 key 不能为空");
        }
        if (clauses == null || clauses.isEmpty()) {
            throw new QueryValidationException("目标[" + key + "] clauses 不能为空");
        }
        for (TargetClause clause : clauses) {
            if (clause == null || clause.resource() == null) {
                throw new QueryValidationException("目标[" + key + "] 子句与资源引用均不能为空");
            }
            ExecutorRequests.requireOperation(clause.operation(), "目标[" + key + "] 类型码与操作码不能为空");
            ResourceRef.requireLocated(clause.resource(), "目标[" + key + "]");
        }
        clauses = List.copyOf(clauses);
        boolean typeOnly = clauses.getFirst().resource() instanceof TypeOnly;
        for (TargetClause clause : clauses) {
            if ((clause.resource() instanceof TypeOnly) != typeOnly) {
                throw new QueryValidationException("目标[" + key + "] 的子句必须同为类型级或同为实例引用，不得混用");
            }
        }
        if (typeOnly && parentContext != null) {
            throw new QueryValidationException("目标[" + key + "] 类型级目标不支持主资源上下文");
        }
    }

    /** 仅判定类型级授权（不定位任何实例）。 */
    public boolean typeOnly() {
        return clauses.getFirst().resource() instanceof TypeOnly;
    }

    /** 类型级目标：任一要求的类型级授权通过即允许。 */
    public static DecisionTarget typeLevel(String key, List<TypeOperation> requirements) {
        return new DecisionTarget(key, requirements.stream()
            .map(operation -> new TargetClause(operation, TypeOnly.INSTANCE)).toList(), false, null, false);
    }

    /** 实例目标：一个类型—操作配对对一个资源引用。 */
    public static DecisionTarget target(String key, TypeOperation operation, ResourceRef resource,
                                        boolean inheritAncestors) {
        return new DecisionTarget(key, List.of(new TargetClause(operation, resource)), inheritAncestors, null, false);
    }
}
