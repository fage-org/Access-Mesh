package cn.ac.fage.accessmesh.access.engine.util;

import cn.ac.fage.accessmesh.access.engine.dto.AuthCheckResp;
import cn.ac.fage.accessmesh.access.engine.executor.DecisionOutcome;

/**
 * 权限结果转换工具类
 * <p>
 * toAuthCheckResp 为判定结果 → 既有外部响应的纯转换（不经中间结果对象，设计 §9.1）。
 * </p>
 * <p>
 * T-API-002（2026-09-06）check 族响应内部 id 字段族裁剪已被 T-API-003（2026-09-09）
 * 推翻：check 族端点恢复结果记录全量回传（matchedRoleIds / matchedPermissionIds），
 * 本工具类恢复产出该字段族；需要 matched id 集合的内部场景直接消费引擎结果不经线格式中转。
 * </p>
 */
public final class PermResultUtils {

    /**
     * 私有构造函数
     * <p>
     * 工具类不允许实例化。
     * </p>
     */
    private PermResultUtils() {}

    // ===== DTO转换 =====

    /**
     * 转换判定结果为 AuthCheckResp
     * <p>
     * 将引擎单项最终判定转换为权限校验响应 DTO（纯转换）。拒绝原因取枚举 name；
     * 允许/拒绝的条件参与状态取自判定结果（评估前候选里是否出现过条件——条件失败与互斥会移除
     * 评估后事实，不能从保留集合判断）。拒绝命中 ID 恒为空。
     * </p>
     *
     * @param outcome 引擎单项最终判定结果
     * @return 权限校验响应
     */
    public static AuthCheckResp toAuthCheckResp(DecisionOutcome outcome) {
        if (!outcome.allowed()) {
            return AuthCheckResp.deny(outcome.reason().name(), outcome.conditionEvaluated());
        }
        return AuthCheckResp.allow(outcome.matchedRoleIds(), outcome.matchedPermissionIds(), outcome.conditionEvaluated());
    }

}
