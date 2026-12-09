package cn.ac.fage.accessmesh.access.engine.executor;

import java.time.LocalDateTime;

/**
 * 在线操作准入结果。
 *
 * @param executionId 本次执行标识
 * @param evaluatedAt 固定评估时刻
 * @param mayEnter    是否可进入该操作
 * @param reason      不可进入的原因；可进入时为 null
 */
public record AdmissionCheckResult(String executionId, LocalDateTime evaluatedAt, boolean mayEnter, Reason reason) {

    public AdmissionCheckResult {
        if (mayEnter && reason != null) {
            throw new IllegalArgumentException("可进入结果不携带拒绝原因");
        }
        if (!mayEnter && reason == null) {
            throw new IllegalArgumentException("不可进入结果必须携带原因");
        }
    }

    /** 不可进入的原因（线格式取枚举名）。 */
    public enum Reason {

        /** 主体无有效角色。 */
        NO_ROLE,

        /** 没有任何结构有效的候选授权。 */
        NO_CANDIDATE,

        /** 有候选授权，但其条件在当前环境下都不通过（或条件规则不可用）。 */
        CONDITION_NOT_MET
    }
}
