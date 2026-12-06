package cn.ac.fage.accessmesh.access.tenant.mapper;

import cn.ac.fage.accessmesh.access.tenant.entity.SysTenant;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import java.util.List;

/** 平台主数据显式 SQL，不消费请求租户；语句见 mapper/tenant/TenantMapper.xml。 */
@Mapper
public interface TenantMapper {
    SysTenant findById(@Param("id") long id);
    SysTenant findByCode(@Param("code") String code);
    /** 门禁回源事实读（status/session_epoch/gate_revision），不进会话缓存。 */
    SysTenant findGateFact(@Param("id") long id);
    long countCode(@Param("code") String code);
    Long lock(@Param("id") long id);
    List<Long> lockBatch(@Param("ids") List<Long> ids);
    List<SysTenant> findBatch(@Param("ids") List<Long> ids);
    List<SysTenant> scan(@Param("afterId") long afterId, @Param("limit") int limit);
    List<SysTenant> page(@Param("keyword") String keyword, @Param("offset") int offset, @Param("limit") int limit);
    long count(@Param("keyword") String keyword);
    int insert(SysTenant tenant);
    int attachAdmin(@Param("id") long id, @Param("adminId") long adminId);
    int updateName(@Param("id") long id, @Param("name") String name, @Param("actorId") long actorId);
    int updateStatus(@Param("id") long id, @Param("status") int status, @Param("actorId") long actorId);
}
