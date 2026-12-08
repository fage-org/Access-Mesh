package cn.ac.fage.accessmesh.access.grant.service.domain;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

/**
 * 角色资源授权事实领域服务（Q-009 收敛产物，T-ACCESS-044）。
 * <p>
 * 承接他能力包（type/resource/rule）对 {@code role_resource_permission} 的
 * 级联盘点读、引用守卫读与级联软删写——原冻结白名单 4 条入边的统一封装面。
 * 硬契约：仅依赖本包 mapper（不注入任何他能力包 bean，Spring 无环）；
 * 全部方法无缓存直读直写（保持同事务可见性——recycle 引用归零判定在调用方
 * 事务软删授权行之后执行，必须读到未提交状态）；不声明独立事务
 * （REQUIRED 跟随调用方，事务边界在 AppService）。
 * </p>
 */
public interface RoleResourcePermissionDomainService {
    record AssociationGrant(Long id, Long roleId, Long conditionId, Long primaryId, Integer resourceType) {}
    List<AssociationGrant> selectAssociationGrants(Long tenantId, Set<Long> resourceIds, boolean includeDirect);
    boolean hasBusinessGrantHistoryForTypes(Long tenantId, Set<Integer> resourceTypes);

    /**
     * 查询指定资源 ID 集合的有效权限行 ID（删除级联盘点）。
     *
     * @param tenantId    租户ID
     * @param resourceIds 资源ID集合
     * @return 权限行ID列表
     */
    List<Long> selectValidPermIdsByResourceIds(Long tenantId, List<Long> resourceIds);

    /**
     * 查询挂在指定主权限行下的有效子权限行 ID（depend_on 引用）。T-ACCESS-170 目标侧授权
     * 级联软删的子权限展开：主权限行被删后子权限行失去依附，须同批软删。
     *
     * @param tenantId  租户ID
     * @param parentIds 主权限行ID列表
     * @return 子权限行ID列表（不含入参自身）
     */
    List<Long> selectValidChildPermIdsByDependOnIds(Long tenantId, List<Long> parentIds);

    /**
     * 查询指定资源类型下被有效 MANUAL/AUTO_DEP/BOOTSTRAP_SEED 授权行直接引用的操作位集合
     * （T-PERM-072 操作生命周期守卫；AUTHORITY_ROOT 基座行不算用户引用）。
     *
     * @param tenantId      租户ID
     * @param resourceType  资源类型内部值
     * @param operationBits 候选操作位集合
     * @return 被引用的操作位集合（候选中未被引用的不在结果中）
     */
    Set<Long> selectReferencedOperationBits(Long tenantId, Integer resourceType, Set<Long> operationBits);

    /**
     * 查询指定资源 ID 集合涉及的受影响角色 ID 集合（软删前登记 ROLE_PERM_SNAPSHOT 失效）。
     *
     * @param tenantId    租户ID
     * @param resourceIds 资源ID集合
     * @return 受影响角色ID集合
     */
    Set<Long> selectRoleIdsByResourceIds(Long tenantId, List<Long> resourceIds);

    /**
     * 查询指定资源类型值集合的有效权限行 ID（类型删除级联盘点；仅限 typeKey=resource_type 类型值）。
     *
     * @param tenantId     租户ID
     * @param resourceTypes 资源类型值集合
     * @return 权限行ID列表
     */
    List<Long> selectValidPermIdsByResourceTypes(Long tenantId, Set<Integer> resourceTypes);

    /**
     * 查询指定资源类型值集合的有效授权行受影响角色 ID 集合（类型删除级联登记失效）。
     *
     * @param tenantId     租户ID
     * @param resourceTypes 资源类型值集合
     * @return 受影响角色ID集合
     */
    Set<Long> selectRoleIdsByResourceTypes(Long tenantId, Set<Integer> resourceTypes);

    /**
     * 按权限行 ID 集合查询其非空 condition_id（级联删授权行前收集内联条件回收候选）。
     *
     * @param tenantId      租户ID
     * @param permissionIds 权限行ID集合
     * @return 非空 condition_id 去重集合
     */
    Set<Long> selectConditionIdsByPermIds(Long tenantId, List<Long> permissionIds);

    /**
     * 查询条件 ID 集合中仍被有效授权行引用的 condition_id（条件删除引用守卫 / 内联回收归零判定共用；
     * 无缓存直读——调用方事务内软删授权行后必须读到未提交状态）。
     *
     * @param tenantId     租户ID
     * @param conditionIds 条件ID集合
     * @return 仍被引用的 condition_id 集合
     */
    Set<Long> selectReferencedConditionIds(Long tenantId, Set<Long> conditionIds);

    /**
     * 按条件 ID 集合反查受影响的服务编码集合（条件变更登记 serviceCodes 广播失效）。
     * <p>
     * T-ACCESS-060（N19）安全超集：「引用条件的授权类型 → 该类型所需操作 → 映射服务」；
     * 调用方为 {@code PermissionChangeAspect} flush（markConditions 通道统一反查）。
     * </p>
     *
     * @param tenantId     租户ID
     * @param conditionIds 条件ID集合
     * @return 受影响的服务编码集合
     */
    Set<String> selectServiceCodesByConditionGrantTypes(Long tenantId, Set<Long> conditionIds);

    /**
     * 批量软删授权行（删除级联本体；同事务内先盘点登记失效再调用）。
     * <p>
     * T-ACCESS-171：软删前按行盘点归属角色，软删后同事务递增这些角色的授权版本——
     * 经本门面的删除路径无需各自补递增；入参全是已软删行时不产生版本变更。
     * </p>
     * @param tenantId  租户ID
     * @param ids       待删除的权限行ID列表
     * @param deletedAt 删除时间戳
     * @return 更新的行数
     */
    int softDeleteBatch(Long tenantId, List<Long> ids, LocalDateTime deletedAt);

    /**
     * 资源侧授权回收（资源删除入口与投影实体删除共用，T-ACCESS-171）：回收指向给定资源行的全部有效授权行
     * 及其 {@code depend_on} 子权限。盘点先于授权行软删；软删行数与盘点不一致抛
     * {@code PERMISSION_NOT_FOUND}（并发改动，调用方事务整体回滚）。归属角色的授权版本随软删递增；
     * 行上内联条件的归零回收与缓存失效登记由调用方按返回值完成。
     *
     * @param tenantId    租户ID
     * @param resourceIds 资源行ID列表
     * @return 盘点到的持有角色与被回收行上绑定的条件ID（都没有时为空集）
     */
    GrantRecycleResult recycleGrantsOnResources(Long tenantId, List<Long> resourceIds);

    /** 资源侧授权回收的盘点结果：持有角色（授权版本已递增）与被回收行上绑定的条件ID。 */
    record GrantRecycleResult(Set<Long> holderRoleIds, Set<Long> conditionIds) {}
}
