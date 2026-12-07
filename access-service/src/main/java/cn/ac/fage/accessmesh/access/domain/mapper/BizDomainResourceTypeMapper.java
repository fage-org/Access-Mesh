package cn.ac.fage.accessmesh.access.domain.mapper;

import cn.ac.fage.accessmesh.access.domain.entity.BizDomainResourceType;
import com.mybatisflex.core.BaseMapper;
import org.apache.ibatis.annotations.Param;

import java.util.Collection;
import java.util.List;

/**
 * 业务域-资源类型关联数据访问接口。
 */
public interface BizDomainResourceTypeMapper extends BaseMapper<BizDomainResourceType> {

    List<BizDomainResourceType> selectByTenantId(@Param("tenantId") Long tenantId);

    List<BizDomainResourceType> selectByDomainIds(@Param("tenantId") Long tenantId,
                                                  @Param("domainIds") Collection<Long> domainIds);

    int deleteByDomainId(@Param("tenantId") Long tenantId,
                         @Param("bizDomainId") Long bizDomainId);

    int deleteByResourceTypeIds(@Param("tenantId") Long tenantId,
                                @Param("resourceTypeIds") Collection<Long> resourceTypeIds);

    int insertMappings(@Param("rows") List<BizDomainResourceType> rows);
}
