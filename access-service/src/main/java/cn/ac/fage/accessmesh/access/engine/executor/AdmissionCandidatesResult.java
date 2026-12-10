package cn.ac.fage.accessmesh.access.engine.executor;

import cn.ac.fage.accessmesh.access.engine.kernel.GrantFact;
import cn.ac.fage.accessmesh.access.engine.kernel.TypeOperation;
import cn.ac.fage.accessmesh.perm.common.cel.CompiledCelCondition;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 准入候选收集结果：每个要求对应结构有效、条件规则可用的候选授权（未按当前环境评估）。
 * <p>
 * 候选保留条件身份与类别（整类 / 实例 / 依赖父权限的子授权）；子授权类别不代表父权限已通过，
 * 网关侧不做父权限判定。带条件候选的生效条件另按授权行 ID 给出编译结果，供快照投影下发。
 * </p>
 *
 * @param executionId 本次执行标识
 * @param evaluatedAt 固定评估时刻
 * @param candidates  准入要求 → 候选授权，保持请求顺序（消费方按该顺序输出）；没有候选的要求对应空列表
 * @param conditions  带条件候选的生效条件（授权行 ID → 编译结果）；无条件候选不在表中
 */
public record AdmissionCandidatesResult(String executionId, LocalDateTime evaluatedAt,
                                        Map<TypeOperation, List<GrantFact>> candidates,
                                        Map<Long, CompiledCelCondition> conditions) {

    public AdmissionCandidatesResult {
        Map<TypeOperation, List<GrantFact>> copy = new LinkedHashMap<>();
        if (candidates != null) {
            candidates.forEach((requirement, facts) -> copy.put(requirement, facts == null ? List.of() : List.copyOf(facts)));
        }
        candidates = Collections.unmodifiableMap(copy);
        conditions = conditions == null ? Map.of() : Map.copyOf(conditions);
    }
}
