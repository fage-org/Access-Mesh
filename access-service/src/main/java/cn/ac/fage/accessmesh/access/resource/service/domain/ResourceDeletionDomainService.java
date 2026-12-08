package cn.ac.fage.accessmesh.access.resource.service.domain;

import java.util.Set;

/**
 * 统一资源删除入口（T-ACCESS-171，重构方案 §5.1）。
 * <p>
 * 管理面删除、外部同步单条 DELETE、全量同步漂移删除、接口同步 FULL 孤儿清理与删除
 * ServiceConfig 的资源级联一律经本服务执行：展开波及集 -> 软删资源行、指向它们的 API 映射行
 * 与关系行 -> 回收指向被删资源的授权行及其 {@code depend_on} 子权限 -> 收缩依赖声明与编译图并
 * 重算受影响角色的 AUTO_DEP -> 登记缓存失效范围。各路径此前清理动作不一致（同步删除与服务删除
 * 留下指向已删资源的授权行，管理面删除不收缩依赖图），收口后同一资源删除在任一通道产生同一业务结果。
 * </p>
 * <p>
 * 授权版本不在这里单独递增：授权行经授权事实门面软删、AUTO_DEP 行经自动授权物化增删，
 * 两处已在同事务内递增受影响角色的版本。
 * </p>
 * <p>
 * 调用方约定：已声明事务；入口先取 {@code RESOURCE_ENTITY} 树写锁再读取（与调用方同持一把
 * 可重入锁）。路径专属的写前校验（如管理面的 SYNC 类型级联守卫）由调用方完成——需要波及集
 * 时先调 {@link #expandDeletionScope}。不声明事务（REQUIRED 跟随调用方）。
 * </p>
 */
public interface ResourceDeletionDomainService {

    /**
     * 展开删除波及集（只读，不动数据）：子孙节点 ∪ EXCLUSIVE 专属子资源，迭代展开至不再增长。
     *
     * @param tenantId  租户ID
     * @param targetIds 调用方请求删除的资源ID集合
     * @return 波及集全集（含入参）
     */
    Set<Long> expandDeletionScope(Long tenantId, Set<Long> targetIds);

    /**
     * 删除资源及其波及集。
     *
     * @param tenantId  租户ID
     * @param targetIds 请求删除的资源ID集合
     * @param actorId   操作者ID，同步通道无操作者时为 null
     * @return 实际软删的资源ID全集（含波及展开）
     */
    Set<Long> deleteResources(Long tenantId, Set<Long> targetIds, Long actorId);

    /**
     * 删除服务时清理其依赖发布足迹：{@code permission_dependency_declaration}、
     * {@code resource_dependency} 编译图贡献与 {@code service_manifest_sync} 状态行，
     * 并重算受影响角色的 AUTO_DEP。应在该服务的资源删除（{@link #deleteResources}）之后调用。
     *
     * @param tenantId    租户ID
     * @param serviceCodes 被删服务编码集合
     * @return AUTO_DEP 行发生真实增删的角色
     */
    Set<Long> deleteServiceDependencies(Long tenantId, Set<String> serviceCodes);
}
