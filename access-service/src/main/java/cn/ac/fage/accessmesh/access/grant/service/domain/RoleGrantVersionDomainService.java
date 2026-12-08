package cn.ac.fage.accessmesh.access.grant.service.domain;

import java.util.Set;

/**
 * 角色授权版本领域服务（T-ACCESS-171，重构方案 §6.1）。
 * <p>
 * 版本存于独立表 {@code role_grant_version}，完全隶属 RESOURCE_ENTITY 锁域：调用方须已持有
 * 该锁，任何情况下都不得在锁内更新 {@code abstract_role} 行。无记录视为版本 0。
 * 全部改权入口在同一事务内递增受影响角色的版本；授权页提交时按期望版本条件递增，
 * 不匹配即并发冲突。
 * </p>
 */
public interface RoleGrantVersionDomainService {

    /** 读取角色当前授权版本；无记录视为 0。 */
    long currentVersion(Long tenantId, Long roleId);

    /**
     * 条件递增：仅当当前版本等于 expectedVersion 时加 1（无记录时以 0 起算）。
     *
     * @throws cn.ac.fage.accessmesh.common.exception.BizException 版本不匹配，GRANT_VERSION_CONFLICT
     */
    void incrementIfCurrent(Long tenantId, Long roleId, long expectedVersion);

    /** 批量递增：无记录的角色以 1 写入，已有记录加 1；空集合不做任何事。 */
    void incrementAll(Long tenantId, Set<Long> roleIds);
}
