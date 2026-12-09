package cn.ac.fage.accessmesh.access.engine.kernel;

/**
 * 一次授权事实收集的聚合状态，按声明顺序取第一个成立的：
 * 无角色 → 有保留事实 → 有候选但全被剔除 → 无任何候选。
 */
public enum CollectionStatus {

    /** 主体无有效角色。 */
    NO_ROLE,

    /** 有保留事实（评估面：条件与权限互斥求值后仍有保留；原始行读取：有授权行）。 */
    PRESENT,

    /** 有候选事实，但全部被条件或权限互斥剔除。 */
    FILTERED_EMPTY,

    /** 没有任何候选事实。 */
    NO_MATCH
}
