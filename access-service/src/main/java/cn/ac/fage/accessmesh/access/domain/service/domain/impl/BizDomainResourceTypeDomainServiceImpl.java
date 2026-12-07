package cn.ac.fage.accessmesh.access.domain.service.domain.impl;

import cn.ac.fage.accessmesh.access.domain.mapper.BizDomainResourceTypeMapper;
import cn.ac.fage.accessmesh.access.domain.service.domain.BizDomainResourceTypeDomainService;
import cn.ac.fage.accessmesh.access.infrastructure.util.SqlBatches;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;

/**
 * {@link BizDomainResourceTypeDomainService} 实现。
 */
@Service
public class BizDomainResourceTypeDomainServiceImpl implements BizDomainResourceTypeDomainService {

    private final BizDomainResourceTypeMapper mappingMapper;

    public BizDomainResourceTypeDomainServiceImpl(BizDomainResourceTypeMapper mappingMapper) {
        this.mappingMapper = mappingMapper;
    }

    @Override
    public void deleteByResourceTypeIds(Long tenantId, Collection<Long> resourceTypeIds) {
        if (resourceTypeIds == null || resourceTypeIds.isEmpty()) {
            return;
        }
        SqlBatches.forEach(new ArrayList<>(new LinkedHashSet<>(resourceTypeIds)),
            batch -> mappingMapper.deleteByResourceTypeIds(tenantId, batch));
    }
}
