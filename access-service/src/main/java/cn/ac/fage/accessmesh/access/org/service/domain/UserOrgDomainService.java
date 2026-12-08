package cn.ac.fage.accessmesh.access.org.service.domain;

import cn.ac.fage.accessmesh.access.org.entity.SysUserOrg;
import cn.ac.fage.accessmesh.access.user.dto.resp.UserPageItemResp;

import java.util.List;

/**
 * 用户组织关联领域服务接口
 * <p>
 * 封装用户与组织关联的核心领域逻辑，提供关联查询、管理、批量操作等。
 * 支持用户多组织归属和主组织设置。
 * 用于用户数据范围权限控制和组织归属管理。
 * 所有方法均遵循租户隔离原则，确保多租户数据安全。
 * </p>
 */
public interface UserOrgDomainService {

    /**
     * 查询用户的所有组织关联
     * <p>
     * 获取用户所属的所有组织关联记录，包括主组织和非主组织。
     * 用于用户组织列表查询和数据范围权限计算。
     * </p>
     *
     * @param tenantId 租户ID，用于多租户隔离
     * @param userId   用户ID
     * @return 用户组织关联列表
     */
    List<SysUserOrg> findByUserId(Long tenantId, Long userId);

    /**
     * 按用户 ID 集合批量查询组织关联，禁止循环单条查询。
     */
    List<SysUserOrg> findByUserIds(Long tenantId, List<Long> userIds);

    /**
     * 按组织 ID 集合批量查询成员关联。
     */
    List<SysUserOrg> findByOrgIds(Long tenantId, List<Long> orgIds);

    /**
     * 查询指定组织树下持有超过 1 条非岗位组织归属的用户 ID 集合（排除岗位 org_type = 2）。
     * 用于组织树配置 {@code single_assoc: false -> true} 收紧时的存量守卫。
     */
    java.util.Set<Long> findUsersWithMultipleNonPositionOrgsInTree(Long tenantId, Long treeConfigId);

    /**
     * 删除用户的指定组织关联
     * <p>
     * 删除用户与特定组织的关联记录。
     * 用于用户调离组织或组织归属变更场景。
     * </p>
     *
     * @param tenantId 租户ID，用于多租户隔离
     * @param userId   用户ID
     * @param orgId    组织ID
     */
    void deleteByUserIdAndOrgId(Long tenantId, Long userId, Long orgId);

    /**
     * 批量删除用户的所有组织关联（删除用户路径批量 N+1 消除，单条 SQL）。
     */
    void deleteByUserIds(Long tenantId, java.util.Set<Long> userIds);

    /**
     * 批量删除多个用户与指定组织的关联（删除组织路径批量 N+1 消除，单条 SQL）。
     */
    void deleteByUserIdsAndOrgId(Long tenantId, java.util.Set<Long> userIds, Long orgId);

    /**
     * 批量插入用户组织关联
     * <p>
     * 批量创建用户与组织的关联记录。
     * 用于用户批量分配组织或新员工入职场景。
     * </p>
     *
     * @param userOrgs 用户组织关联列表
     */
    void insertBatch(List<SysUserOrg> userOrgs);

    /**
     * 将用户在指定组织树内的 {@code (userId, orgId)} 关系设为主组织，同树其他关系置为非主；
     * 其他组织树的 {@code is_primary} 不受影响（T-ACCESS-170：按 {@code tree_config_id} 维度维护）。
     * <p>
     * 先清同树旧主再置新主；目标关系不存在（置新主更新 0 行）时抛
     * {@code BizException(USER_ORG_RELATION_NOT_FOUND)}，避免只清不置造成主归属静默丢失。
     * </p>
     *
     * @param tenantId     租户ID，用于多租户隔离
     * @param userId       用户ID
     * @param orgId        主组织ID
     * @param treeConfigId orgId 所属组织树配置ID（{@code sys_user_org.tree_config_id}）
     */
    void setPrimaryOrgInTree(Long tenantId, Long userId, Long orgId, Long treeConfigId);

    /**
     * 清除用户在指定组织树内的主标记（其他树不受影响）；无主标记时为空操作。
     * 新增主归属关系行之前调用，避免与默认树主组织唯一部分索引冲突。
     *
     * @param tenantId     租户ID
     * @param userId       用户ID
     * @param treeConfigId 组织树配置ID
     */
    void clearPrimaryInTree(Long tenantId, Long userId, Long treeConfigId);

    /**
     * 获取用户的组织简要信息列表
     * <p>
     * 查询用户所属组织的简要信息，包括组织名称、类型等。
     * 用于用户详情页展示组织归属信息。
     * </p>
     *
     * @param tenantId 租户ID，用于多租户隔离
     * @param userId   用户ID
     * @return 组织简要信息列表
     */
    List<UserPageItemResp.OrgBrief> getUserOrgBriefs(Long tenantId, Long userId);
}
