package cn.ac.fage.accessmesh.access.grant.mapper;

import cn.ac.fage.accessmesh.access.grant.service.domain.RoleResourcePermissionDomainService.AssociationGrant;

import com.mybatisflex.core.BaseMapper;
import cn.ac.fage.accessmesh.access.grant.entity.RoleResourcePermission;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

/**
 * 角色资源权限数据访问接口
 * <p>
 * 提供角色资源权限表的基础CRUD操作和自定义查询方法。
 * 角色资源权限记录了角色对资源的操作权限，是权限系统的核心关联表。
 * 支持批量软删除、级联删除等操作。
 * </p>
 */
public interface RoleResourcePermissionMapper extends BaseMapper<RoleResourcePermission> {
    List<AssociationGrant> selectAssociationGrants(
        @Param("tenantId") Long tenantId, @Param("resourceIds") List<Long> resourceIds, @Param("includeDirect") boolean includeDirect);
    boolean hasBusinessGrantHistoryForTypes(@Param("tenantId") Long tenantId, @Param("resourceTypes") Set<Integer> resourceTypes);

    /**
     * 查询指定ID列表中属于指定角色和租户的有效权限
     *
     * @param tenantId     租户ID
     * @param roleId       角色ID
     * @param permissionIds 权限ID列表
     * @return 权限列表
     */
    List<RoleResourcePermission> selectValidByIds(@Param("tenantId") Long tenantId,
                                                  @Param("roleId") Long roleId,
                                                  @Param("permissionIds") List<Long> permissionIds);

    /**
     * 根据ID查询有效权限（可选角色过滤）
     *
     * @param tenantId     租户ID
     * @param roleId       角色ID（可为null）
     * @param permissionId 权限ID
     * @return 权限实体
     */
    RoleResourcePermission selectValidById(@Param("tenantId") Long tenantId,
                                          @Param("roleId") Long roleId,
                                          @Param("permissionId") Long permissionId);

    /**
     * 查询指定资源ID列表的有效权限ID
     *
     * @param tenantId 租户ID
     * @param resourceIds 资源ID列表
     * @return 权限ID列表
     */
    List<Long> selectValidPermIdsByResourceIds(@Param("tenantId") Long tenantId,
                                               @Param("resourceIds") List<Long> resourceIds);

    /**
     * 查询挂在指定主权限行下的有效子权限行 ID（depend_on 引用）。
     * <p>
     * T-ACCESS-170：目标侧授权级联软删时，主权限行被删后其 depend_on 子权限行失去依附，
     * 须同批软删；子权限可能跨资源类型，不能按 resource_entity_id 直接查到。
     * </p>
     *
     * @param tenantId  租户ID
     * @param parentIds 主权限行ID列表
     * @return 子权限行ID列表（不含入参自身）
     */
    List<Long> selectValidChildPermIdsByDependOnIds(@Param("tenantId") Long tenantId,
                                                    @Param("parentIds") List<Long> parentIds);

    /**
     * 查询指定资源ID集合涉及的受影响角色ID集合（资源软删场景登记 ROLE_PERM_SNAPSHOT 失效）。
     * <p>
     * T-PERM-018：deleteResources 软删 role_resource_permission 前，查出受影响 roleIds 并 markRoles，
     * afterCommit 由 @PermissionChange AOP evictBatch ROLE_PERM_SNAPSHOT。
     * </p>
     *
     * @param tenantId    租户ID
     * @param resourceIds 资源ID集合
     * @return 受影响角色ID集合
     */
    Set<Long> selectRoleIdsByResourceIds(@Param("tenantId") Long tenantId,
                                         @Param("resourceIds") List<Long> resourceIds);

    /**
     * 查询授权行 ID 集合所属的角色 ID 集合（仅有效行；在软删这些行之前调用）。
     * <p>
     * T-ACCESS-171：授权事实门面软删授权行时，按归属角色同事务递增授权版本。
     * </p>
     *
     * @param tenantId      租户ID
     * @param permissionIds 授权行ID列表
     * @return 角色 ID 集合（去重）
     */
    Set<Long> selectRoleIdsByPermIds(@Param("tenantId") Long tenantId,
                                     @Param("permissionIds") List<Long> permissionIds);

    /**
     * 租户内持有任意有效授权行的角色全集（T-PERM-073 自动授权对账扫描入口）。
     *
     * @param tenantId 租户ID
     * @return 角色ID集合（去重）
     */
    Set<Long> selectValidRoleIds(@Param("tenantId") Long tenantId);

    /**
     * 按条件ID集合反查受影响的服务编码集合（条件变更场景登记 serviceCodes 失效）。
     * <p>
     * T-ACCESS-060（N19）安全超集反查：「引用条件的授权类型 → 该类型所需操作 → 映射服务」。
     * 旧 T-PERM-017 按 {@code rrp.resource_entity_id = m.resource_entity_id} 联接沿
     * 「授权资源=API 资源」旧模型，新映射模型（T-ACCESS-058）下映射行引用 API 登记实体、
     * 准入候选来自业务类型授权，旧联接结果普遍为空——本方法按授权行 {@code resource_type}
     * （全行 NOT NULL，含实例行）超集反查，供 {@code PermissionChangeAspect} flush 统一调用
     * {@code markServiceCodes} 进入广播事件载荷（管理页/内联/回收全部走 markConditions 通道自动覆盖）。
     * </p>
     *
     * @param tenantId     租户ID
     * @param conditionIds 条件ID集合（不可为空）
     * @return 受影响的服务编码集合（去重）；无引用返回空集合
     */
    Set<String> selectServiceCodesByConditionGrantTypes(@Param("tenantId") Long tenantId,
                                                         @Param("conditionIds") Set<Long> conditionIds);

    /**
     * 按权限行 id 集合查询其非空 condition_id（T-PERM-048 内联回收：级联删除授权行前收集候选，
     * 与 {@link #selectReferencedConditionIds} 互为反向——本方法按行取条件、彼方法按条件查行）。
     *
     * @param tenantId      租户ID
     * @param permissionIds 权限行ID集合（不可为空）
     * @return 非空 condition_id 去重集合
     */
    java.util.Set<Long> selectConditionIdsByPermIds(@Param("tenantId") Long tenantId,
                                                     @Param("permissionIds") java.util.List<Long> permissionIds);

    /**
     * 查询条件ID集合中仍被有效授权行引用的 condition_id（T-PERM-048 条件删除引用守卫/内联回收共用）。
     * <p>
     * 仅按 {@code condition_id + delete_flag=0} 过滤，同时覆盖类型级（scope_all）与实例级两形态行。
     * 与 {@link #selectServiceCodesByConditionGrantTypes}（按授权类型超集查广播面）语义不同——本方法只判存在性。
     * </p>
     *
     * @param tenantId     租户ID
     * @param conditionIds 条件ID集合（不可为空）
     * @return 仍被引用的 condition_id 集合（候选中未被引用的不在结果中）
     */
    Set<Long> selectReferencedConditionIds(@Param("tenantId") Long tenantId,
                                            @Param("conditionIds") Set<Long> conditionIds);

    /**
     * 批量软删除角色资源权限
     *
     * @param tenantId  租户ID
     * @param ids       待删除的权限ID列表
     * @param deletedAt 删除时间戳
     * @return 更新的行数
     */
    int softDeleteBatch(@Param("tenantId") Long tenantId,
                        @Param("ids") List<Long> ids,
                        @Param("deletedAt") LocalDateTime deletedAt);

    /**
     * 级联软删除子权限
     *
     * @param tenantId  租户ID
     * @param parentIds 父权限ID列表
     * @param deletedAt 删除时间戳
     * @return 更新的行数
     */
    int cascadeSoftDeleteChildren(@Param("tenantId") Long tenantId,
                                   @Param("parentIds") List<Long> parentIds,
                                   @Param("deletedAt") LocalDateTime deletedAt);

    /**
     * 按租户、角色和记录ID更新授权可变属性；conditionId 允许显式写 null。
     */
    int updateGrantAttributes(@Param("tenantId") Long tenantId,
                              @Param("roleId") Long roleId,
                              @Param("permissionId") Long permissionId,
                              @Param("canGrant") Boolean canGrant,
                              @Param("conditionId") Long conditionId,
                              @Param("updatedAt") LocalDateTime updatedAt);

    /**
     * 查询指定资源类型下被有效 MANUAL/AUTO_DEP/BOOTSTRAP_SEED 授权行直接引用的操作位集合
     * （T-PERM-072 操作生命周期守卫：binaryBit 变更/操作删除前判定；
     * granted_bits 等值命中，AUTHORITY_ROOT 基座行不算用户引用——按 T-PERM-062 既有迁移/级联处理）。
     *
     * @param tenantId      租户ID
     * @param resourceType  资源类型内部值
     * @param operationBits 候选操作位集合
     * @return 被引用的操作位集合（候选中未被引用的不在结果中）
     */
    Set<Long> selectReferencedOperationBits(@Param("tenantId") Long tenantId,
                                            @Param("resourceType") Integer resourceType,
                                            @Param("operationBits") Set<Long> operationBits);

    /**
     * 根据角色ID集合查询有效的权限记录
     *
     * @param tenantId 租户ID
     * @param roleIds  角色ID集合
     * @return 权限记录列表
     */
    List<RoleResourcePermission> selectValidByRoleIds(@Param("tenantId") Long tenantId,
                                                       @Param("roleIds") Set<Long> roleIds);

    /**
     * 根据角色ID集合查询软删权限历史（delete_flag != 0 行）。
     * <p>
     * T-ACCESS-029 bootstrap 墓碑三分判定专用诊断查询（经 BootstrapSeedWriter 暴露，
     * 禁止业务调用方用作通用「查历史软删」查询面）。scopeAll 行 resource_entity_id 为
     * NULL，身份键匹配在调用方内存完成——SQL 等值条件 {@code = NULL} 恒不命中。
     * </p>
     *
     * @param tenantId 租户ID
     * @param roleIds  角色ID集合
     * @return 软删历史权限记录列表
     */
    List<RoleResourcePermission> selectSoftDeletedByRoleIds(@Param("tenantId") Long tenantId,
                                                             @Param("roleIds") Set<Long> roleIds);

    /**
     * 根据角色ID和依赖权限ID集合查询有效的权限记录
     *
     * @param tenantId  租户ID
     * @param roleId    角色ID
     * @param dependIds 依赖权限ID集合
     * @return 权限记录列表
     */
    List<RoleResourcePermission> selectValidByRoleIdAndDependIds(@Param("tenantId") Long tenantId,
                                                                  @Param("roleId") Long roleId,
                                                                  @Param("dependIds") Set<Long> dependIds);

    /**
     * 查询指定资源类型值集合的有效权限ID（resource_type 删除级联场景）。
     * <p>
     * T-PERM-050：deleteTypesByIds 级联软删被删 resource_type 下的有效授权行前取行 ID——
     * 正常流仅剩 scope_all 类型级行（资源行已被行数守卫拒绝、实例级授权随资源删除级联），
     * 防御性含引用已软删资源行的残留实例行。仅限 typeKey=resource_type 的类型值调用
     * （type_value 仅 tenant+type_key 内唯一，其他 typeKey 同值不得误入）。
     * </p>
     *
     * @param tenantId     租户ID
     * @param resourceTypes 资源类型值集合
     * @return 权限ID列表
     */
    List<Long> selectValidPermIdsByResourceTypes(@Param("tenantId") Long tenantId,
                                                  @Param("resourceTypes") Set<Integer> resourceTypes);

    /**
     * 查询指定资源类型值集合的有效角色ID集合（resource_type 删除级联场景，
     * 登记 ROLE_PERM_SNAPSHOT 失效，与 {@link #selectRoleIdsByResourceIds} 同口径）。
     *
     * @param tenantId     租户ID
     * @param resourceTypes 资源类型值集合
     * @return 受影响角色ID集合
     */
    Set<Long> selectRoleIdsByResourceTypes(@Param("tenantId") Long tenantId,
                                            @Param("resourceTypes") Set<Integer> resourceTypes);

    /**
     * 查询指定资源类型值集合的有效授权根种子行（T-PERM-062 所有者变更迁移：先清后种
     * 重整化——软删前取行（角色面 + 行 id）供受影响角色登记与批量清理；仅限
     * typeKey=resource_type 的类型值调用，同 {@link #selectValidPermIdsByResourceTypes} 口径）。
     *
     * @param tenantId     租户ID
     * @param resourceTypes 资源类型值集合
     * @return grant_source=AUTHORITY_ROOT 的有效行
     */
    List<RoleResourcePermission> selectValidAuthorityRootsByTypes(@Param("tenantId") Long tenantId,
                                                                   @Param("resourceTypes") Set<Integer> resourceTypes);

    /**
     * 查询指定资源类型值集合的可转授覆盖候选行（T-PERM-062 20040 reason 细分：
     * 判定目标类型在租户内是否存在任一 canGrant=true 且无条件的覆盖行——失败路径专用，
     * scopeAll 行覆盖两类键、实例行仅覆盖对应实例键）。
     *
     * @param tenantId         租户ID
     * @param resourceTypes    资源类型值集合
     * @param resourceEntityIds 失败实例键解析出的资源实体ID集合（可为 null/空=仅 scopeAll 行）
     * @return 候选行（覆盖判定在调用方内存完成）
     */
    List<RoleResourcePermission> selectGrantableCoveringCandidates(
        @Param("tenantId") Long tenantId,
        @Param("resourceTypes") Set<Integer> resourceTypes,
        @Param("resourceEntityIds") Set<Long> resourceEntityIds);

    /**
     * 根据角色ID和资源实体ID查询有效的权限记录
     *
     * @param tenantId         租户ID
     * @param roleId           角色ID
     * @param resourceEntityId 资源实体ID
     * @return 权限记录列表
     */
    List<RoleResourcePermission> selectValidByRoleIdAndResourceId(@Param("tenantId") Long tenantId,
                                                                    @Param("roleId") Long roleId,
                                                                    @Param("resourceEntityId") Long resourceEntityId);

    /**
     * 按角色与资源类型查询有效主权限（授权矩阵类型过滤，depend_on IS NULL）
     *
     * @param tenantId       租户ID
     * @param abstractRoleId 抽象角色ID
     * @param resourceType   资源类型内部值
     * @return 该类型主权限列表
     */
    List<RoleResourcePermission> selectValidMainByRoleIdAndResourceType(
        @Param("tenantId") Long tenantId,
        @Param("abstractRoleId") Long abstractRoleId,
        @Param("resourceType") Integer resourceType);

    /**
     * 根据租户ID和角色ID查询角色资源权限列表
     * <p>
     * 用于角色权限快照构建场景（engine ROLE_PERM_SNAPSHOT 读路径）。
     * </p>
     *
     * @param tenantId        租户ID
     * @param abstractRoleId 抽象角色ID
     * @return 角色资源权限列表
     */
    List<RoleResourcePermission> selectValidByRoleId(
        @Param("tenantId") Long tenantId,
        @Param("abstractRoleId") Long abstractRoleId);

    /**
     * 根据租户ID和资源实体ID查询有效的权限记录列表
     *
     * @param tenantId         租户ID
     * @param resourceEntityId 资源实体ID
     * @return 权限记录列表
     */
    List<RoleResourcePermission> selectValidByResourceEntityId(@Param("tenantId") Long tenantId,
                                                                @Param("resourceEntityId") Long resourceEntityId);

    /**
     * 根据角色ID统计权限记录数
     *
     * @param tenantId 租户ID
     * @param roleId   角色ID
     * @return 记录数
     */
    long countByRoleId(@Param("tenantId") Long tenantId,
                       @Param("roleId") Long roleId);

    /**
     * 批量按位掩码查询类型级权限（单次SQL，多资源类型）
     * <p>
     * 使用 OR 条件合并多个 resourceType 的 bitMask，避免多次SQL调用。
     * SQL: AND ((resource_type = #{entry.resourceType} AND (granted_bits & #{entry.bitMask}) != 0) OR ...)
     * </p>
     *
     * @param tenantId  租户ID
     * @param roleIds   角色ID集合
     * @param bitMasks  位掩码条目列表（resourceType + bitMask）
     * @return 权限记录列表
     */
    List<RoleResourcePermission> selectScopeAllPermsByBitsBatch(
        @Param("tenantId") Long tenantId,
        @Param("roleIds") Set<Long> roleIds,
        @Param("bitMasks") List<BitMaskEntry> bitMasks);

    /**
     * 批量按位掩码查询实例级权限（单次SQL，多资源类型）
     * <p>
     * 使用 OR 条件合并多个 resourceType 的 bitMask，避免多次SQL调用。
     * SQL: AND ((resource_type = #{entry.resourceType} AND (granted_bits & #{entry.bitMask}) != 0) OR ...)
     * </p>
     *
     * @param tenantId          租户ID
     * @param roleIds           角色ID集合
     * @param resourceEntityIds 资源实体ID集合
     * @param bitMasks          位掩码条目列表（resourceType + bitMask）
     * @return 权限记录列表
     */
    List<RoleResourcePermission> selectInstancePermsByBitsBatch(
        @Param("tenantId") Long tenantId,
        @Param("roleIds") Set<Long> roleIds,
        @Param("resourceEntityIds") Set<Long> resourceEntityIds,
        @Param("bitMasks") List<BitMaskEntry> bitMasks);

    /** 准入专用：类型与掩码均必填，同时读取 ALL 和实例原行，不展开资源树。 */
    List<RoleResourcePermission> selectAdmissionCandidatesByTypeMasks(
        @Param("tenantId") Long tenantId, @Param("roleIds") Set<Long> roleIds,
        @Param("bitMasks") List<BitMaskEntry> bitMasks);

    /** 准入子行的父结构批量读取；不评父条件、不按子操作过滤父行。 */
    List<RoleResourcePermission> selectAdmissionParentsByIds(
        @Param("tenantId") Long tenantId, @Param("permissionIds") Set<Long> permissionIds);

    /**
     * 位掩码条目（用于批量位操作查询）
     */
    record BitMaskEntry(Integer resourceType, Long bitMask) {}
}
