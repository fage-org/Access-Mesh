package cn.ac.fage.accessmesh.access.type.service.domain.impl;

import cn.ac.fage.accessmesh.access.engine.kernel.OperationCatalog;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.infrastructure.util.SqlBatches;
import cn.ac.fage.accessmesh.access.type.entity.OperationImplication;
import cn.ac.fage.accessmesh.access.type.entity.OperationPermission;
import cn.ac.fage.accessmesh.access.type.mapper.OperationImplicationMapper;
import cn.ac.fage.accessmesh.access.type.service.domain.OperationImplicationDomainService;
import cn.ac.fage.accessmesh.common.exception.BizException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 操作蕴含边领域服务实现（T-ACCESS-172）。
 * <p>
 * 禁环判定与引擎闭包共用同一份出边邻接表口径：在该类型全部现有边上追加 parent → implied 后，
 * implied 能沿出边到达 parent 即成环（含双向互相覆盖与自环）。
 * </p>
 */
@Service
public class OperationImplicationDomainServiceImpl implements OperationImplicationDomainService {

    private final OperationImplicationMapper operationImplicationMapper;

    public OperationImplicationDomainServiceImpl(OperationImplicationMapper operationImplicationMapper) {
        this.operationImplicationMapper = operationImplicationMapper;
    }

    @Override
    public List<OperationImplication> selectByResourceTypes(Long tenantId, Set<Integer> resourceTypes) {
        if (resourceTypes == null || resourceTypes.isEmpty()) {
            return List.of();
        }
        List<OperationImplication> result = new ArrayList<>();
        SqlBatches.forEach(List.copyOf(resourceTypes), batch -> result.addAll(
            operationImplicationMapper.selectByTenantAndResourceTypes(tenantId, new LinkedHashSet<>(batch))));
        return result;
    }

    @Override
    public List<OperationImplication> selectByTenantId(Long tenantId) {
        return operationImplicationMapper.selectByTenantId(tenantId);
    }

    @Override
    public List<OperationImplication> selectByOperationIds(Long tenantId, Set<Long> operationIds) {
        if (operationIds == null || operationIds.isEmpty()) {
            return List.of();
        }
        List<OperationImplication> result = new ArrayList<>();
        SqlBatches.forEach(List.copyOf(operationIds), batch -> result.addAll(
            operationImplicationMapper.selectByOperationIds(tenantId, new LinkedHashSet<>(batch))));
        return result;
    }

    @Override
    public OperationImplication addImplication(Long tenantId, OperationPermission parent, OperationPermission implied,
                                               Long operatorId) {
        if (!Objects.equals(parent.getResourceType(), implied.getResourceType())) {
            throw new BizException(AccessErrorCode.PERM_INVALID_PARAM.getCode(),
                "操作蕴含边两端须属于同一资源类型: " + parent.getResourceType() + " / " + implied.getResourceType());
        }
        Integer resourceType = parent.getResourceType();
        Map<Long, Set<Long>> adjacency = OperationImplicationDomainService.adjacency(operationImplicationMapper
            .selectByTenantAndResourceTypes(tenantId, Set.of(resourceType)));
        if (adjacency.getOrDefault(parent.getId(), Set.of()).contains(implied.getId())) {
            throw new BizException(AccessErrorCode.OPERATION_IMPLICATION_DUPLICATE.getCode(),
                AccessErrorCode.OPERATION_IMPLICATION_DUPLICATE.getMessage()
                    + " (" + parent.getCode() + " -> " + implied.getCode() + ")");
        }
        // 自环与双向互相覆盖同按成环拒绝（wouldFormCycle 对 parent == implied 恒真），与库内
        // CHECK (parent_op_id <> implied_op_id) 同一不变量
        if (OperationCatalog.wouldFormCycle(adjacency, parent.getId(), implied.getId())) {
            throw new BizException(AccessErrorCode.OPERATION_IMPLICATION_CYCLE.getCode(),
                AccessErrorCode.OPERATION_IMPLICATION_CYCLE.getMessage()
                    + " (" + parent.getCode() + " -> " + implied.getCode() + ")");
        }
        OperationImplication edge = new OperationImplication();
        edge.setTenantId(tenantId);
        edge.setResourceType(resourceType);
        edge.setParentOpId(parent.getId());
        edge.setImpliedOpId(implied.getId());
        edge.setCreatedAt(LocalDateTime.now());
        edge.setCreatedBy(operatorId);
        operationImplicationMapper.insert(edge);
        return edge;
    }

    @Override
    public boolean removeImplication(Long tenantId, Integer resourceType, Long parentOpId, Long impliedOpId) {
        // 自环被库内 CHECK 永久禁止：两端同一操作时这条边必然不存在，按未命中处理（幂等）
        if (Objects.equals(parentOpId, impliedOpId)) {
            return false;
        }
        return operationImplicationMapper.deleteEdge(tenantId, resourceType, parentOpId, impliedOpId) > 0;
    }

    @Override
    public void insertImplications(List<OperationImplication> edges) {
        if (edges == null || edges.isEmpty()) {
            return;
        }
        if (operationImplicationMapper.insertBatch(edges) != edges.size()) {
            throw new IllegalStateException("operation implication insert count mismatch");
        }
    }

    @Override
    public void removeByResourceTypes(Long tenantId, Set<Integer> resourceTypes) {
        if (resourceTypes == null || resourceTypes.isEmpty()) {
            return;
        }
        SqlBatches.forEach(List.copyOf(resourceTypes), batch ->
            operationImplicationMapper.deleteByResourceTypes(tenantId, new LinkedHashSet<>(batch)));
    }
}
