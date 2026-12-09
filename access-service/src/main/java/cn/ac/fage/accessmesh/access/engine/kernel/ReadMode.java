package cn.ac.fage.accessmesh.access.engine.kernel;

/**
 * 授权清单的读取来源（T-ACCESS-173，重构方案 §3.3）。
 * <p>
 * 只对清单类读取有意义（{@code ScopeAndResourceExecutor}）；点查与准入始终精确查库。
 * 一次请求内只选一种：同一请求里需要读多份授权事实的步骤（如范围查询的主资源权限判定
 * 与范围授权）必须共用同一个 {@code ReadMode}，不得各读各的来源。
 * </p>
 */
public enum ReadMode {

    /** 读 {@code ROLE_PERM_SNAPSHOT} 缓存；未命中时批量回源数据库，并按读取起点的剩余 TTL 回填。 */
    CACHED_SNAPSHOT,

    /** 数据库直读：不读、不回填角色授权快照。 */
    FRESH_DB
}
