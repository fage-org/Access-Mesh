package cn.ac.fage.accessmesh.access.grant.mapper;

import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 角色授权版本数据访问接口（T-ACCESS-171）。
 * <p>
 * {@code role_grant_version} 以 (tenant_id, abstract_role_id) 为主键，只经显式 SQL 读写，
 * 不提供实体级 CRUD。语句见 {@code mapper/grant/RoleGrantVersionMapper.xml}。
 * </p>
 */
public interface RoleGrantVersionMapper {

    /**
     * 读取角色当前授权版本。
     *
     * @return 版本值；无记录返回 null（调用方视为 0）
     */
    Long selectVersion(@Param("tenantId") Long tenantId, @Param("roleId") Long roleId);

    /**
     * 首次写入：以版本 0 插入，已存在时不做任何事。
     *
     * @return 受影响行数（1=新插入，0=已存在）
     */
    int insertInitial(@Param("tenantId") Long tenantId, @Param("roleId") Long roleId,
                      @Param("now") LocalDateTime now);

    /**
     * 条件递增：仅当当前版本等于 expectedVersion 时加 1。
     *
     * @return 受影响行数（1=递增成功，0=版本不匹配）
     */
    int incrementWhereVersion(@Param("tenantId") Long tenantId, @Param("roleId") Long roleId,
                              @Param("expectedVersion") long expectedVersion,
                              @Param("now") LocalDateTime now);

    /**
     * 批量递增：无记录的角色以 1 写入，已有记录加 1。
     * <p>调用方保证 roleIds 非空、互不重复，并已按数据库单语句参数上限分批。</p>
     *
     * @return 受影响行数（等于 roleIds 条数）
     */
    int incrementBatch(@Param("tenantId") Long tenantId, @Param("roleIds") List<Long> roleIds,
                       @Param("now") LocalDateTime now);
}
