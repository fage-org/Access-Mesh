package cn.ac.fage.accessmesh.access.role.mapper;

import com.mybatisflex.core.BaseMapper;
import cn.ac.fage.accessmesh.access.role.entity.UserRole;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

/**
 * 用户角色关联数据访问接口
 * <p>
 * 提供用户角色关联表的基础CRUD操作和自定义查询方法。
 * 用户角色关联定义用户与角色的绑定关系，是权限分配的核心关联表。
 * 支持批量软删除操作。
 * </p>
 */
public interface UserRoleMapper extends BaseMapper<UserRole> {

    /** 仅更新未删除、非本地投影且 relationId 为 null 的行，null 有效期显式写入；
     *  updated_at/updated_by 为整批统一值（请求级 now 与操作者），标量入参不入 rows CASE。 */
    int batchUpdateWindows(@Param("tenantId") Long tenantId,
                           @Param("rows") List<UserRole> rows,
                           @Param("operatorId") Long operatorId,
                           @Param("updatedAt") LocalDateTime updatedAt);

    /**
     * 批量软删除用户角色关联
     *
     * @param tenantId  租户ID
     * @param ids       待删除的用户角色关联ID列表
     * @param deletedAt 删除时间戳
     * @return 更新的行数
     */
    int softDeleteBatch(@Param("tenantId") Long tenantId,
                        @Param("ids") List<Long> ids,
                        @Param("deletedAt") LocalDateTime deletedAt);

    /**
     * 根据租户ID和用户ID集合查询有效用户角色关联（用于批量删除用户时查找关联）
     *
     * @param tenantId 租户ID
     * @param userIds  用户ID集合
     * @return 用户角色关联列表
     */
    List<UserRole> selectValidByUserIds(@Param("tenantId") Long tenantId,
                                         @Param("userIds") Set<Long> userIds);

    /**
     * 根据租户ID、用户ID集合、目标ID集合和目标类型查询有效用户角色关联（用于assignRole检查）
     *
     * @param tenantId  租户ID
     * @param userIds   用户ID集合
     * @param targetIds 目标ID集合
     * @param targetType 目标类型
     * @return 用户角色关联列表
     */
    List<UserRole> selectValidByUserIdsAndTargetIds(@Param("tenantId") Long tenantId,
                                                     @Param("userIds") Set<Long> userIds,
                                                     @Param("targetIds") Set<Long> targetIds,
                                                     @Param("targetType") String targetType);

    /**
     * 根据租户ID、用户ID集合、单个目标ID和目标类型查询有效用户角色关联（用于assignRolesBatch检查）
     *
     * @param tenantId  租户ID
     * @param userIds   用户ID集合
     * @param targetId  目标ID
     * @param targetType 目标类型
     * @return 用户角色关联列表
     */
    List<UserRole> selectValidByUserIdsAndTargetId(@Param("tenantId") Long tenantId,
                                                    @Param("userIds") Set<Long> userIds,
                                                    @Param("targetId") Long targetId,
                                                    @Param("targetType") String targetType);

    /**
     * 根据租户ID、用户ID集合、目标类型和目标ID集合查询有效用户角色关联（用于revokeRolesBatch）
     *
     * @param tenantId  租户ID
     * @param userIds   用户ID集合
     * @param targetType 目标类型
     * @param targetIds 目标ID集合
     * @return 用户角色关联列表
     */
    List<UserRole> selectValidByUserIdsTypeAndTargetIds(@Param("tenantId") Long tenantId,
                                                         @Param("userIds") Set<Long> userIds,
                                                         @Param("targetType") String targetType,
                                                         @Param("targetIds") Set<Long> targetIds);

    /**
     * 根据用户ID和租户ID查询有效的用户角色关联（含有效期过滤）
     *
     * @param userId   用户ID
     * @param tenantId 租户ID
     * @param now      当前时间
     * @return 用户角色关联列表
     */
    List<UserRole> selectValidByUserIdWithValidity(@Param("userId") Long userId,
                                                     @Param("tenantId") Long tenantId,
                                                     @Param("now") LocalDateTime now);

    /**
     * 批量查询多个用户的有效角色关联（含有效期过滤）
     *
     * @param tenantId 租户ID
     * @param userIds  用户ID集合
     * @param now      当前时间
     * @return 用户角色关联列表
     */
    List<UserRole> selectValidByUserIdsWithValidity(@Param("tenantId") Long tenantId,
                                                      @Param("userIds") Set<Long> userIds,
                                                      @Param("now") LocalDateTime now);

    /**
     * 批量查询多个用户的未过期持有（仅 valid_to 谓词，未来 valid_from 同入候选）
     * <p>
     * T-PERM-075 写守卫「原始持有候选」数据源：已过期行永不生效（改期通道在改写时重查），
     * 其余（当前有效 + 未来窗口）均可能参与后续互斥判定。
     * </p>
     *
     * @param tenantId 租户ID
     * @param userIds  用户ID集合
     * @param now      当前时间
     * @return 用户角色关联列表
     */
    List<UserRole> selectValidByUserIdsUnexpired(@Param("tenantId") Long tenantId,
                                                   @Param("userIds") Set<Long> userIds,
                                                   @Param("now") LocalDateTime now);

    /**
     * 查询指定角色和目标类型的有效用户角色关联
     *
     * @param tenantId   租户ID
     * @param targetId   目标ID
     * @param targetType 目标类型
     * @return 用户角色关联列表
     */
    List<UserRole> selectValidByTargetIdAndType(@Param("tenantId") Long tenantId,
                                                 @Param("targetId") Long targetId,
                                                 @Param("targetType") String targetType);

    /**
     * 查询指定角色集合的有效用户角色关联
     *
     * @param tenantId 租户ID
     * @param targetIds 目标ID集合
     * @param targetType 目标类型
     * @return 用户角色关联列表
     */
    List<UserRole> selectValidByTargetIdsAndType(@Param("tenantId") Long tenantId,
                                                   @Param("targetIds") Set<Long> targetIds,
                                                   @Param("targetType") String targetType);

    /**
     * 批量查询指定 (userId, targetId, relationId) 三元组的有效用户角色（同 targetType）。
     * <p>
     * 用于 user-role full-sync 阶段 B 一次性预加载所有 items 对应的 user_role 行，避免循环单条 select。
     * 入参 {@code userIds/targetIds/relationIds} 仅用于收窄候选集；调用方按三元组 in-memory 过滤。
     * </p>
     *
     * @param tenantId    租户 ID
     * @param userIds     候选用户 ID 集合
     * @param targetIds   候选 targetId 集合
     * @param relationIds 候选 relationId 集合
     * @param targetType  target 类型常量
     * @return 命中候选范围的用户角色列表
     */
    List<UserRole> selectValidByUserTargetRelation(@Param("tenantId") Long tenantId,
                                                    @Param("userIds") Set<Long> userIds,
                                                    @Param("targetIds") Set<Long> targetIds,
                                                    @Param("relationIds") Set<Long> relationIds,
                                                    @Param("targetType") String targetType);

    /**
     * 批量查询指定主键集合的有效用户角色（full-sync 差异删除前过滤本地投影行，单条 SQL）。
     *
     * @param tenantId 租户ID
     * @param ids      主键ID集合
     * @return 命中且未删除的用户角色列表
     */
    List<UserRole> selectValidByIds(@Param("tenantId") Long tenantId,
                                    @Param("ids") List<Long> ids);

    /**
     * 批量软删指定抽象用户的全部 user_role（删除用户级联路径，单条 SQL）。
     * <p>
     * 删除用户时在同一事务内清理其全部角色关系（含功能角色），不再依赖延迟补偿。
     * </p>
     *
     * @param tenantId  租户ID
     * @param userIds   抽象用户ID集合
     * @param deletedAt 删除时间戳
     * @return 更新的行数
     */
    int softDeleteByAbstractUserIds(@Param("tenantId") Long tenantId,
                                    @Param("userIds") Set<Long> userIds,
                                    @Param("deletedAt") LocalDateTime deletedAt);

    /**
     * 批量软删指向指定角色集合的有效 user_role 绑定行（删除角色级联路径）。
     * <p>
     * T-ACCESS-170：角色删除时同一事务内清理指向它的绑定行，不再留悬空的有效行。
     * </p>
     *
     * @param tenantId   租户ID
     * @param targetIds  目标角色ID集合
     * @param targetType 目标类型（写路径固定 ROLE）
     * @param deletedAt  删除时间戳
     * @return 更新的行数
     */
    int softDeleteByTargetIdsAndType(@Param("tenantId") Long tenantId,
                                     @Param("targetIds") Set<Long> targetIds,
                                     @Param("targetType") String targetType,
                                     @Param("deletedAt") LocalDateTime deletedAt);

    /**
     * 批量刷新已有绑定行的 owner/updatedAt（batchBind 已有行路径，单条 SQL 替代循环 update）。
     *
     * @param tenantId  租户ID
     * @param owner     所有者服务编码
     * @param ids       待刷新行ID集合
     * @param updatedAt 更新时间
     * @return 影响行数
     */
    int batchRefreshOwner(@Param("tenantId") Long tenantId,
                          @Param("owner") String owner,
                          @Param("ids") List<Long> ids,
                          @Param("updatedAt") LocalDateTime updatedAt);

    /**
     * 批量迁移成员 relation_id（岗位移动路径，单条 SQL 替代循环 update）。
     *
     * @param tenantId   租户ID
     * @param relationId 新 relation_id（新所属组织角色ID）
     * @param ids        待迁移成员行ID集合
     * @param updatedAt  更新时间
     * @return 影响行数
     */
    int batchUpdateRelationByIds(@Param("tenantId") Long tenantId,
                                 @Param("relationId") Long relationId,
                                 @Param("ids") List<Long> ids,
                                 @Param("updatedAt") LocalDateTime updatedAt);
}
