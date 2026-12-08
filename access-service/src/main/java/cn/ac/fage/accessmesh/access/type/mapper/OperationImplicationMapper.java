package cn.ac.fage.accessmesh.access.type.mapper;

import com.mybatisflex.core.BaseMapper;
import cn.ac.fage.accessmesh.access.type.entity.OperationImplication;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Set;

/**
 * 操作蕴含边数据访问接口
 * <p>
 * 只做数据访问：两端操作有效性、同类型一致与禁环由领域服务在写入口校验；
 * 边为物理删除，不走软删除。
 * </p>
 */
public interface OperationImplicationMapper extends BaseMapper<OperationImplication> {

    /**
     * 按资源类型值集合批量查询蕴含边（引擎按类型装载操作目录时使用）
     *
     * @param tenantId      租户ID
     * @param resourceTypes 资源类型值集合（不可为空）
     * @return 蕴含边列表
     */
    List<OperationImplication> selectByTenantAndResourceTypes(@Param("tenantId") Long tenantId,
                                                              @Param("resourceTypes") Set<Integer> resourceTypes);

    /**
     * 查询租户全部蕴含边，按 ID 升序（覆盖关系列表不带类型过滤时使用）
     *
     * @param tenantId 租户ID
     * @return 蕴含边列表
     */
    List<OperationImplication> selectByTenantId(@Param("tenantId") Long tenantId);

    /**
     * 按操作 ID 集合查询以其为任意一端的有效蕴含边（操作删除前的引用守卫）
     *
     * @param tenantId    租户ID
     * @param operationIds 操作 ID 集合（不可为空）
     * @return 蕴含边列表
     */
    List<OperationImplication> selectByOperationIds(@Param("tenantId") Long tenantId,
                                                    @Param("operationIds") Set<Long> operationIds);

    /**
     * 物理删除指定的单条有向蕴含边（按租户 + 资源类型 + 覆盖方 + 被覆盖方精确命中）
     *
     * @param tenantId     租户ID
     * @param resourceType 资源类型值
     * @param parentOpId   覆盖方操作 ID
     * @param impliedOpId  被覆盖操作 ID
     * @return 删除的行数（0 表示边不存在）
     */
    int deleteEdge(@Param("tenantId") Long tenantId,
                   @Param("resourceType") Integer resourceType,
                   @Param("parentOpId") Long parentOpId,
                   @Param("impliedOpId") Long impliedOpId);

    /**
     * 物理删除资源类型下的全部蕴含边（类型删除级联：两端操作随类型一并下线）
     *
     * @param tenantId      租户ID
     * @param resourceTypes 资源类型值集合（不可为空）
     * @return 删除的行数
     */
    int deleteByResourceTypes(@Param("tenantId") Long tenantId, @Param("resourceTypes") Set<Integer> resourceTypes);
}
