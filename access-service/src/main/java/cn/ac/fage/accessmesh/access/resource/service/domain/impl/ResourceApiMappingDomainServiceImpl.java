package cn.ac.fage.accessmesh.access.resource.service.domain.impl;

import cn.ac.fage.accessmesh.access.infrastructure.util.SqlBatches;
import cn.ac.fage.accessmesh.access.resource.entity.ResourceApiMapping;
import cn.ac.fage.accessmesh.access.resource.mapper.ResourceApiMappingMapper;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.ac.fage.accessmesh.access.resource.mapper.ServiceConfigMapper;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceApiMappingDomainService;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 资源 API 映射事实领域服务实现（Q-009 收敛产物，T-ACCESS-045）。
 * <p>
 * 硬契约见接口 javadoc：mapper-only 依赖、无缓存直读、不声明事务。
 * </p>
 */
@Service
public class ResourceApiMappingDomainServiceImpl implements ResourceApiMappingDomainService {

    private final ResourceApiMappingMapper resourceApiMappingMapper;
    private final ServiceConfigMapper serviceConfigMapper;

    public ResourceApiMappingDomainServiceImpl(ResourceApiMappingMapper resourceApiMappingMapper,
                                               ServiceConfigMapper serviceConfigMapper) {
        this.resourceApiMappingMapper = resourceApiMappingMapper;
        this.serviceConfigMapper = serviceConfigMapper;
    }

    @Override
    public void assertOperationsUnreferenced(Long tenantId, Set<Long> operationIds) {
        if (operationIds == null || operationIds.isEmpty()) {
            return;
        }
        List<Long> referencing = resourceApiMappingMapper.selectByRequiredOperationIds(tenantId, operationIds).stream()
            .map(ResourceApiMapping::getRequiredOperationId).filter(Objects::nonNull).distinct().sorted().toList();
        if (!referencing.isEmpty()) {
            throw new BizException(AccessErrorCode.OPERATION_REFERENCED.getCode(),
                AccessErrorCode.OPERATION_REFERENCED.getMessage() + " (api mappings require operations=" + referencing
                    + "；请先改绑或删除映射)");
        }
    }

    @Override
    public Set<String> selectServiceCodesByRequiredOperationTypes(Long tenantId, Set<Integer> resourceTypes) {
        return resourceTypes.isEmpty() ? Set.of()
            : resourceApiMappingMapper.selectServiceCodesByRequiredOperationTypes(tenantId, resourceTypes);
    }

    @Override
    public List<ResourceApiMapping> selectByResourceEntityIds(Long tenantId, Set<Long> resourceEntityIds) {
        if (resourceEntityIds == null || resourceEntityIds.isEmpty()) {
            return Collections.emptyList();
        }
        return resourceApiMappingMapper.selectByResourceEntityIds(tenantId, resourceEntityIds);
    }

    @Override
    public int softDeleteWithResources(Long tenantId, List<ResourceApiMapping> mappings, LocalDateTime deletedAt) {
        if (mappings == null || mappings.isEmpty()) {
            return 0;
        }
        List<Long> ids = new ArrayList<>(mappings.size());
        Set<String> serviceCodes = new LinkedHashSet<>();
        for (ResourceApiMapping mapping : mappings) {
            ids.add(mapping.getId());
            String serviceCode = mapping.getServiceCode();
            if (serviceCode != null && !serviceCode.isBlank()) {
                serviceCodes.add(serviceCode);
            }
        }
        int[] affected = {0};
        SqlBatches.forEach(ids,
            batch -> affected[0] += resourceApiMappingMapper.softDeleteBatch(tenantId, batch, deletedAt));
        if (affected[0] == 0) {
            // 入参全是已软删行（幂等重放）：路由集没有变化，不触发多余的快照重建
            return 0;
        }
        for (String serviceCode : serviceCodes) {
            serviceConfigMapper.incrementConfigGeneration(tenantId, serviceCode);
        }
        return affected[0];
    }
}
