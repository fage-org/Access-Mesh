package cn.ac.fage.accessmesh.access.engine.kernel;

import cn.ac.fage.accessmesh.access.engine.vo.RolePermEntry;

/**
 * 不可变的原始授权事实；缓存载荷仅在读取边界转换，不携带展示派生字段。
 * <p>
 * 生效条件二选一（T-ACCESS-175）：{@code conditionId} 引用公共条件模板，或 {@code inlineCondition}
 * 携带授权行自己的 CEL 表达式。
 * </p>
 *
 * @param inlineCondition         内联条件表达式（规范化 CEL 文本），未带内联条件为 null
 * @param inlineGatewayEvaluable  内联条件是否仅引用 request.*（服务端编译期静态分析置位）
 */
public record GrantFact(Long permissionId, Long roleId, Integer resourceType, Long resourceEntityId,
                        Long operationPermissionId, Boolean scopeAll, Boolean canGrant, Long conditionId,
                        boolean hasCondition, Long dependOn, String grantSource,
                        String inlineCondition, Boolean inlineGatewayEvaluable) {

    /** 无内联条件的便捷形态（无条件或仅引用公共条件）。 */
    public GrantFact(Long permissionId, Long roleId, Integer resourceType, Long resourceEntityId,
                     Long operationPermissionId, Boolean scopeAll, Boolean canGrant, Long conditionId,
                     boolean hasCondition, Long dependOn, String grantSource) {
        this(permissionId, roleId, resourceType, resourceEntityId, operationPermissionId, scopeAll, canGrant,
            conditionId, hasCondition, dependOn, grantSource, null, null);
    }

    /** 仅供准入投影使用；子行类别优先于 ALL/实例，不代表父运行时已经通过。 */
    public AdmissionCandidateKind admissionCandidateKind() {
        return dependOn != null ? AdmissionCandidateKind.CONTEXT_DEFERRED
            : Boolean.TRUE.equals(scopeAll) ? AdmissionCandidateKind.ALL : AdmissionCandidateKind.INSTANCE;
    }

    /** 条件引用是否自洽：hasCondition 与公共/内联条件列同步（不一致属存储损坏，评估面剔除）。 */
    public boolean conditionConsistent() {
        return hasCondition == (conditionId != null || inlineCondition != null);
    }

    public enum AdmissionCandidateKind { ALL, INSTANCE, CONTEXT_DEFERRED }

    static GrantFact from(RolePermEntry entry) {
        return new GrantFact(entry.permissionId(), entry.roleId(), entry.resourceType(), entry.resourceEntityId(),
            entry.operationPermissionId(), entry.scopeAll(), entry.canGrant(), entry.conditionId(), entry.hasCondition(),
            entry.dependOn(), entry.grantSource(), entry.inlineCondition(), entry.inlineGatewayEvaluable());
    }
}
