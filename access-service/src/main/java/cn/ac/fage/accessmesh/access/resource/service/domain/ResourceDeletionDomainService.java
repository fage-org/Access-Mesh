package cn.ac.fage.accessmesh.access.resource.service.domain;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

/**
 * 统一资源删除入口（T-ACCESS-171，重构方案 §5.1）。
 * <p>
 * 管理面删除、外部同步单条 DELETE、全量同步漂移删除、接口同步 FULL 孤儿清理与删除
 * ServiceConfig 的资源级联一律经本服务执行：展开波及集 -> 回收资源行足迹（API 映射行、
 * 授权行及 {@code depend_on} 子权限）-> 软删资源行与关系行 -> 收缩依赖声明与编译图并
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
     * 回收资源行足迹（不取锁、不登记失效）：盘点指向这些资源行的 API 映射行 -> 软删映射行（映射事实
     * 服务内同事务递增所属服务的准入快照配置代次）-> 经授权事实门面回收授权行及其 {@code depend_on}
     * 子权限（含 {@code role_grant_version} 递增与行数守卫）。资源删除、投影清理的目标侧回收与类型
     * 删除的 TYPE_DEFINITION 投影级联共用这一处实现（T-ACCESS-178，重构方案 §4.1 与 §5.1）；
     * 资源行本身的软删由各调用方执行。
     * <p>
     * 调用方约定：已持 {@code RESOURCE_ENTITY} 锁的事务内调用，并统一排在资源行软删之前——两处盘点
     * 只读映射表与授权表、不依赖资源行有效性，与资源行软删的先后不改变盘点结果。受影响角色与服务
     * 编码经返回值交给调用方登记 {@code PermissionChangeContext}：各路径还要并入别的角色来源（资源
     * 删除并入 AUTO_DEP 重算结果，类型删除并入类型级授权的持有角色），登记不在本方法内完成。
     * </p>
     *
     * @param tenantId    租户ID
     * @param resourceIds 资源行ID列表（方法内去重并按升序分批处理，忽略 null）
     * @param deletedAt   删除时间（映射行与授权行软删时间戳）
     * @return 受影响角色（授权版本已递增）与服务编码；入参为空时两集合为空
     */
    FootprintRecycleResult recycleResourceFootprint(Long tenantId, List<Long> resourceIds, LocalDateTime deletedAt);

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

    /** 资源行足迹回收的盘点结果：持有被回收授权行的角色（授权版本已递增）与随行软删的映射行所属服务编码。 */
    record FootprintRecycleResult(Set<Long> roleIds, Set<String> serviceCodes) {
        /** 入参为空时的返回值。 */
        public static final FootprintRecycleResult EMPTY = new FootprintRecycleResult(Set.of(), Set.of());
    }
}
