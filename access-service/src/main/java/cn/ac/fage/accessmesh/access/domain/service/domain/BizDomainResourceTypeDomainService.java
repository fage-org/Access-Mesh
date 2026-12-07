package cn.ac.fage.accessmesh.access.domain.service.domain;

import java.util.Collection;

/**
 * 业务域-资源类型关联事实领域服务（供他能力包在类型删除等场景清理关联行，遵守能力包 Mapper 边界）。
 */
public interface BizDomainResourceTypeDomainService {

    void deleteByResourceTypeIds(Long tenantId, Collection<Long> resourceTypeIds);
}
