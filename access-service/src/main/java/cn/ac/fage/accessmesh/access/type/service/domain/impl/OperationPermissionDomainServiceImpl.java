package cn.ac.fage.accessmesh.access.type.service.domain.impl;

import cn.ac.fage.accessmesh.access.engine.kernel.OperationCatalog;
import cn.ac.fage.accessmesh.access.engine.kernel.OperationDefinition;
import cn.ac.fage.accessmesh.access.type.entity.OperationPermission;
import cn.ac.fage.accessmesh.access.type.mapper.OperationImplicationMapper;
import cn.ac.fage.accessmesh.access.type.mapper.OperationPermissionMapper;
import cn.ac.fage.accessmesh.access.type.service.domain.OperationPermissionDomainService;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 操作定义事实领域服务实现（Q-009 收敛产物，T-ACCESS-045）。
 * <p>
 * 硬契约见接口 javadoc：mapper-only 依赖、无缓存直读（按类型读取与新鲜读面均不接缓存）、
 * 不声明事务（REQUIRED 跟随调用方）。
 * </p>
 */
@Service
public class OperationPermissionDomainServiceImpl implements OperationPermissionDomainService {

    private final OperationPermissionMapper operationPermissionMapper;
    private final OperationImplicationMapper operationImplicationMapper;

    public OperationPermissionDomainServiceImpl(OperationPermissionMapper operationPermissionMapper,
                                                OperationImplicationMapper operationImplicationMapper) {
        this.operationPermissionMapper = operationPermissionMapper;
        this.operationImplicationMapper = operationImplicationMapper;
    }

    @Override
    public List<OperationPermission> selectByTenantAndResourceTypes(Long tenantId, Set<Integer> resourceTypes) {
        if (resourceTypes == null || resourceTypes.isEmpty()) {
            return Collections.emptyList();
        }
        return operationPermissionMapper.selectByTenantAndResourceTypes(tenantId, resourceTypes);
    }

    @Override
    public List<OperationPermission> selectByTenantResourceTypesAndOpCodes(Long tenantId,
                                                                           Set<Integer> resourceTypeValues,
                                                                           Set<String> operationCodes) {
        if (resourceTypeValues == null || resourceTypeValues.isEmpty()
            || operationCodes == null || operationCodes.isEmpty()) {
            return Collections.emptyList();
        }
        return operationPermissionMapper.selectByTenantResourceTypesAndOpCodes(
            tenantId, resourceTypeValues, operationCodes);
    }

    @Override
    public List<OperationPermission> selectValidByIds(Long tenantId, Set<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return Collections.emptyList();
        }
        return operationPermissionMapper.selectValidByIds(tenantId, ids);
    }

    @Override
    public Map<Integer, OperationCatalog> selectCatalogsByResourceTypes(Long tenantId, Set<Integer> resourceTypes) {
        if (resourceTypes == null || resourceTypes.isEmpty()) {
            return Map.of();
        }
        List<OperationPermission> operations = operationPermissionMapper.selectByTenantAndResourceTypes(tenantId, resourceTypes);
        if (operations.isEmpty()) {
            return Map.of();
        }
        // 一次读取这些类型的全部蕴含边，按覆盖方分组后并入各操作定义
        Map<Long, Set<Long>> impliedByParent = new LinkedHashMap<>();
        operationImplicationMapper.selectByTenantAndResourceTypes(tenantId, resourceTypes).forEach(edge ->
            impliedByParent.computeIfAbsent(edge.getParentOpId(), ignored -> new LinkedHashSet<>()).add(edge.getImpliedOpId()));
        List<OperationDefinition> definitions = new ArrayList<>(operations.size());
        for (OperationPermission operation : operations) {
            definitions.add(OperationDefinition.of(operation, impliedByParent.getOrDefault(operation.getId(), Set.of())));
        }
        return OperationCatalog.byType(definitions);
    }
}
