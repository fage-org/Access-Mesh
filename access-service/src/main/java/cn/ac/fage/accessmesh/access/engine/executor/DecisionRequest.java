package cn.ac.fage.accessmesh.access.engine.executor;

import cn.ac.fage.accessmesh.access.engine.kernel.QueryValidationException;
import cn.ac.fage.accessmesh.access.engine.kernel.CallerContext;
import cn.ac.fage.accessmesh.access.engine.kernel.Subject;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 判定请求（服务 {@code QueryGate}、{@code auth/check}、{@code auth/batch-check}）。
 * <p>
 * 单目标与批量目标同一入口：一次请求内的全部目标共享主体解析、类型与操作解析、授权行装载与
 * 条件规则装载。请求里没有清单、准入、跳过评估之类的参数——这些组合在类型层就不存在，
 * 因此不再需要运行时的合法组合校验。不同目标可携带不同主资源上下文（关联资源的请求内记忆
 * 按主资源上下文隔离，同值父要求只判定一次）。
 * </p>
 *
 * @param tenantId      可信租户上下文 ID，正数
 * @param subject       评估主体（User 或内部 Roles）
 * @param callerContext 可信调用上下文
 * @param targets       有序目标；同一目标可带不同 key 多次出现，各自返回结果
 */
public record DecisionRequest(long tenantId, Subject subject, CallerContext callerContext,
                              List<DecisionTarget> targets) {

    public DecisionRequest {
        if (targets != null) {
            for (DecisionTarget target : targets) {
                if (target == null) {
                    throw new QueryValidationException("判定目标不能含 null");
                }
            }
        }
        targets = targets == null ? List.of() : List.copyOf(targets);
        Set<String> keys = new HashSet<>();
        for (DecisionTarget target : targets) {
            if (!keys.add(target.key())) {
                throw new QueryValidationException("重复目标 key: " + target.key());
            }
        }
    }
}
