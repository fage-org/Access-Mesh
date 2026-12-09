package cn.ac.fage.accessmesh.access.engine.executor;

import cn.ac.fage.accessmesh.access.engine.kernel.DenyReason;

import java.util.List;
import java.util.Objects;

/**
 * 一个目标的判定结果。
 *
 * @param key                 目标键
 * @param allowed             是否允许
 * @param reason              拒绝原因；允许时必须为 null，拒绝时必须非空
 * @param matchedRoleIds      保留事实涉及的角色 ID；拒绝时为空
 * @param matchedPermissionIds 保留事实的授权行 ID；拒绝时为空
 * @param conditionEvaluated  候选里是否出现过条件（允许与拒绝都如实反映）
 * @param explain             诊断轨迹；未请求时为 null
 */
public record DecisionOutcome(String key, boolean allowed, DenyReason reason, List<Long> matchedRoleIds,
                              List<Long> matchedPermissionIds, boolean conditionEvaluated, DecisionExplain explain) {

    public DecisionOutcome {
        Objects.requireNonNull(key, "key 不能为空");
        matchedRoleIds = matchedRoleIds == null ? List.of() : List.copyOf(matchedRoleIds);
        matchedPermissionIds = matchedPermissionIds == null ? List.of() : List.copyOf(matchedPermissionIds);
        if (allowed && reason != null) {
            throw new IllegalArgumentException("允许结果不携带拒绝原因");
        }
        if (!allowed && reason == null) {
            throw new IllegalArgumentException("拒绝结果必须携带拒绝原因");
        }
    }
}
