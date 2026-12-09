package cn.ac.fage.accessmesh.access.engine.kernel;

/**
 * 判定拒绝原因。
 * <p>
 * 名称是对外拒绝原因字符串的来源（{@code auth/check}、{@code auth/batch-check} 的
 * {@code reason} 字段按 {@link #name()} 输出），不得改名或调整语义。
 * </p>
 */
public enum DenyReason {

    /** 无有效角色。 */
    NO_ROLE,

    /** 未命中任何适用授权（含合法未知目标）。 */
    NO_PERMISSION,

    /** 有候选授权，但都被条件评估剔除，未实际命中权限互斥。 */
    CONDITION_NOT_MET,

    /** 实际命中权限互斥并导致最终拒绝；优先于同一目标的条件失败。 */
    PERMISSION_CONFLICT,

    /** 只因子权限所依赖的父授权未通过而被剔除。 */
    DEPENDENT_NOT_IN_PARENT_CONTEXT,

    /** 目标不属于当前主资源的有效归属或整类引用范围。 */
    RESOURCE_NOT_IN_PARENT_CONTEXT
}
