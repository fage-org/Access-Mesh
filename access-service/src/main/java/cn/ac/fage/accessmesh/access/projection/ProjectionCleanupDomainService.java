package cn.ac.fage.accessmesh.access.projection;

import java.util.Set;

/**
 * 本地投影实体软删的统一级联清理（T-ACCESS-170，重构方案 §4.1）。
 * <p>
 * 凡软删 {@code USER}、{@code ORG}、{@code ROLE} 投影实体（本地投影实体、外部主体的 USER 投影行，以及
 * 经同步通道删除的外部角色的 ROLE 投影行，T-ACCESS-171），调用方在同一事务内、持有入口所需的
 * 树写锁（含 RESOURCE_ENTITY——回收授权行前取得）后调用本服务，统一执行：
 * </p>
 * <ol>
 *   <li>回收指向投影资源行（{@code resource_entity.id}）的足迹：软删指向它的 API 映射行与目标侧
 *       授权行及其 {@code depend_on} 子权限——这段序列经统一资源删除入口的共享方法
 *       {@code ResourceDeletionDomainService.recycleResourceFootprint} 执行，先于投影行软删
 *       （T-ACCESS-178，重构方案 §4.1）；</li>
 *   <li>删角色时软删指向它的 {@code user_role} 绑定行与它持有的全部 {@code role_resource_permission} 行；</li>
 *   <li>登记受影响角色、用户的缓存失效（afterCommit 由 {@code @PermissionChange} AOP 处理）。</li>
 * </ol>
 * <p>
 * 事务边界在调用方 AppService；本服务不声明独立事务。持有目标侧授权行的受影响角色，其授权乐观锁版本
 * （{@code role_grant_version}）由授权事实门面在同一事务递增（T-ACCESS-171）。
 * </p>
 */
public interface ProjectionCleanupDomainService {

    /**
     * 软删本地用户投影：回收指向 {@code resource_entity(USER)} 行的足迹（API 映射行与目标侧授权行及其子权限），
     * 再软删主体、{@code user_role} 绑定与投影行。
     *
     * @param tenantId   租户ID
     * @param sysUserIds 被删的 sys_user.id 集合
     */
    void cleanupUserProjections(Long tenantId, Set<Long> sysUserIds);

    /**
     * 软删外部主体（非 LOCAL_USER 的 {@code abstract_user}，经管理入口或外部同步写入）的 USER 投影：
     * 回收指向 {@code resource_entity(USER)} 行的足迹（API 映射行与目标侧授权行及其子权限），再软删投影行。
     * 主体行与 {@code user_role} 绑定行的软删由调用方负责（同 {@link #cleanupRoleProjections} 的分工）。
     *
     * @param tenantId       租户ID
     * @param subjectUserIds 被删的 abstract_user.id 集合（USER 投影行 code 与之同值）
     */
    void cleanupSubjectUserProjections(Long tenantId, Set<Long> subjectUserIds);

    /**
     * 软删组织投影：回收容器角色（ORG/POSITION）持有的授权与指向 {@code resource_entity(ORG)} 行的足迹
     * （API 映射行与目标侧授权行及其子权限），再软删容器角色与投影行。成员的 {@code user_role} 投影由调用方在删除前解绑。
     *
     * @param tenantId 租户ID
     * @param sysOrgId 被删的 sys_org.id
     * @param orgType  组织类型
     */
    void cleanupOrgProjection(Long tenantId, Long sysOrgId, Integer orgType);

    /**
     * 软删角色投影（本地功能角色与外部角色）：软删指向被删角色的 {@code user_role} 绑定行、被删角色持有的授权与指向
     * {@code resource_entity(ROLE)} 行的足迹（API 映射行与目标侧授权行及其子权限），再软删投影行。角色事实行的软删由调用方负责。
     *
     * @param tenantId 租户ID
     * @param roleIds  被删角色 ID 集合（含级联子孙）
     */
    void cleanupRoleProjections(Long tenantId, Set<Long> roleIds);
}
