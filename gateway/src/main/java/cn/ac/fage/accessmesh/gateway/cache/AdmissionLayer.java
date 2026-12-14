package cn.ac.fage.accessmesh.gateway.cache;

/**
 * 操作准入两层缓存的层标识（T-ACCESS-181）。
 * <p>
 * 失效标记按「租户 × 层」分片，两层各有独立的代际：角色/授权变更只作废候选层的在途回源，
 * 不牵连在途的路由表回源；反过来亦然。
 * </p>
 */
public enum AdmissionLayer {
    /** 服务路由表：与主体无关，同服务所有用户共享一份。 */
    ROUTES,
    /** 用户准入候选：该主体在该服务命中的候选分支。 */
    CANDIDATES
}
