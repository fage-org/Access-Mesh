package cn.ac.fage.accessmesh.access.engine.kernel;

/**
 * 执行阶段：阶段事实、冲突证据日志与阶段指标共用的词汇。
 * <p>
 * 类型级阶段与实例阶段由判定核心调度（判定执行器与范围查询的主资源权限判定共用），
 * 授权清单阶段与准入候选阶段各由其执行器调度。
 * </p>
 */
public enum Stage {

    /** 类型级主授权阶段：只消费整类授权行（scope_all）。 */
    TYPE_GRANT,

    /** 实例阶段：按「类型—操作 × 资源实体（自身或同类型祖先链）」消费实例授权行。 */
    INSTANCE,

    /** 授权清单阶段：主体整份授权事实的收集。 */
    GRANT_LIST,

    /** 操作准入候选阶段。 */
    ADMISSION_CANDIDATES
}
