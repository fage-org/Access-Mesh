package cn.ac.fage.accessmesh.access.grant.service.domain.impl;

import cn.ac.fage.accessmesh.access.infrastructure.util.SqlBatches;

import cn.ac.fage.accessmesh.access.grant.mapper.RoleGrantVersionMapper;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.grant.mapper.RoleResourcePermissionMapper;
import cn.ac.fage.accessmesh.access.grant.service.domain.RoleResourcePermissionDomainService;
import cn.ac.fage.accessmesh.common.exception.BizException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * 角色资源授权事实领域服务实现（Q-009 收敛产物，T-ACCESS-044）。
 * <p>
 * 硬契约见接口 javadoc：mapper-only 依赖、无缓存直读直写、不声明事务
 * （REQUIRED 跟随调用方——级联删除与内联回收全部运行在 AppService 声明的单事务内，
 * {@code selectReferencedConditionIds} 的同事务写后读语义依赖本类不加缓存与独立事务）。
 * </p>
 */
@Service
public class RoleResourcePermissionDomainServiceImpl implements RoleResourcePermissionDomainService {

    @Override
    public List<AssociationGrant> selectAssociationGrants(Long tenantId, Set<Long> resourceIds, boolean includeDirect) {
        java.util.Map<Long, AssociationGrant> rows = new java.util.LinkedHashMap<>();
        SqlBatches.forEach(new java.util.ArrayList<>(resourceIds), ids ->
            roleResourcePermissionMapper.selectAssociationGrants(tenantId, ids, includeDirect).forEach(row -> rows.put(row.id(), row)));
        return List.copyOf(rows.values());
    }

    private final RoleResourcePermissionMapper roleResourcePermissionMapper;
    /** 授权版本表访问：软删授权行后同事务递增归属角色的版本（T-ACCESS-171）。 */
    private final RoleGrantVersionMapper roleGrantVersionMapper;

    public RoleResourcePermissionDomainServiceImpl(RoleResourcePermissionMapper roleResourcePermissionMapper,
                                                   RoleGrantVersionMapper roleGrantVersionMapper) {
        this.roleResourcePermissionMapper = roleResourcePermissionMapper;
        this.roleGrantVersionMapper = roleGrantVersionMapper;
    }

    @Override
    public boolean hasBusinessGrantHistoryForTypes(Long tenantId, Set<Integer> resourceTypes) {
        return !resourceTypes.isEmpty() && roleResourcePermissionMapper.hasBusinessGrantHistoryForTypes(tenantId, resourceTypes);
    }

    @Override
    public List<Long> selectValidPermIdsByResourceIds(Long tenantId, List<Long> resourceIds) {
        if (resourceIds == null || resourceIds.isEmpty()) {
            return Collections.emptyList();
        }
        return roleResourcePermissionMapper.selectValidPermIdsByResourceIds(tenantId, resourceIds);
    }

    @Override
    public List<Long> selectValidChildPermIdsByDependOnIds(Long tenantId, List<Long> parentIds) {
        if (parentIds == null || parentIds.isEmpty()) {
            return Collections.emptyList();
        }
        List<Long> childIds = new java.util.ArrayList<>();
        SqlBatches.forEach(parentIds, batch -> childIds.addAll(
            roleResourcePermissionMapper.selectValidChildPermIdsByDependOnIds(tenantId, batch)));
        return childIds;
    }

    @Override
    public Set<Long> selectRoleIdsByResourceIds(Long tenantId, List<Long> resourceIds) {
        if (resourceIds == null || resourceIds.isEmpty()) {
            return Collections.emptySet();
        }
        return roleResourcePermissionMapper.selectRoleIdsByResourceIds(tenantId, resourceIds);
    }

    @Override
    public List<Long> selectValidPermIdsByResourceTypes(Long tenantId, Set<Integer> resourceTypes) {
        if (resourceTypes == null || resourceTypes.isEmpty()) {
            return Collections.emptyList();
        }
        return roleResourcePermissionMapper.selectValidPermIdsByResourceTypes(tenantId, resourceTypes);
    }

    @Override
    public Set<Long> selectRoleIdsByResourceTypes(Long tenantId, Set<Integer> resourceTypes) {
        if (resourceTypes == null || resourceTypes.isEmpty()) {
            return Collections.emptySet();
        }
        return roleResourcePermissionMapper.selectRoleIdsByResourceTypes(tenantId, resourceTypes);
    }

    @Override
    public Set<Long> selectConditionIdsByPermIds(Long tenantId, List<Long> permissionIds) {
        if (permissionIds == null || permissionIds.isEmpty()) {
            return Collections.emptySet();
        }
        return roleResourcePermissionMapper.selectConditionIdsByPermIds(tenantId, permissionIds);
    }

    @Override
    public Set<Long> selectReferencedOperationBits(Long tenantId, Integer resourceType, Set<Long> operationBits) {
        if (operationBits == null || operationBits.isEmpty()) {
            return Collections.emptySet();
        }
        return roleResourcePermissionMapper.selectReferencedOperationBits(tenantId, resourceType, operationBits);
    }

    @Override
    public Set<Long> selectReferencedConditionIds(Long tenantId, Set<Long> conditionIds) {
        if (conditionIds == null || conditionIds.isEmpty()) {
            return Collections.emptySet();
        }
        return roleResourcePermissionMapper.selectReferencedConditionIds(tenantId, conditionIds);
    }

    @Override
    public Set<String> selectServiceCodesByConditionGrantTypes(Long tenantId, Set<Long> conditionIds) {
        if (conditionIds == null || conditionIds.isEmpty()) {
            return Collections.emptySet();
        }
        return roleResourcePermissionMapper.selectServiceCodesByConditionGrantTypes(tenantId, conditionIds);
    }

    @Override
    public int softDeleteBatch(Long tenantId, List<Long> ids, LocalDateTime deletedAt) {
        if (ids == null || ids.isEmpty()) {
            return 0;
        }
        // 归属角色必须在软删前盘点：行软删后 delete_flag != 0，事后盘点得到空集
        Set<Long> roleIds = new java.util.TreeSet<>();
        int[] affected = {0};
        SqlBatches.forEach(ids, batch -> {
            roleIds.addAll(roleResourcePermissionMapper.selectRoleIdsByPermIds(tenantId, batch));
            affected[0] += roleResourcePermissionMapper.softDeleteBatch(tenantId, batch, deletedAt);
        });
        // 经本门面软删授权行的删除路径（资源删除、类型删除级联、投影清理、关联关系变更）
        // 由这里统一递增归属角色的授权版本，调用方无需各自补递增；入参全是已软删行时盘点为空
        List<Long> orderedRoleIds = new java.util.ArrayList<>(roleIds);
        SqlBatches.forEach(orderedRoleIds,
            batch -> roleGrantVersionMapper.incrementBatch(tenantId, batch, deletedAt));
        return affected[0];
    }

    @Override
    public GrantRecycleResult recycleGrantsOnResources(Long tenantId, List<Long> resourceIds) {
        if (resourceIds == null || resourceIds.isEmpty()) {
            return new GrantRecycleResult(Set.of(), Set.of());
        }
        // 盘点先于授权行软删：行软删后 delete_flag != 0，事后盘点得到空集
        Set<Long> holderRoleIds = new java.util.TreeSet<>();
        Set<Long> permIds = new java.util.LinkedHashSet<>();
        SqlBatches.forEach(resourceIds, batch -> {
            holderRoleIds.addAll(roleResourcePermissionMapper.selectRoleIdsByResourceIds(tenantId, batch));
            permIds.addAll(roleResourcePermissionMapper.selectValidPermIdsByResourceIds(tenantId, batch));
        });
        // 子权限只能挂在顶层主权限下：按 depend_on 展开一层即完整；与主权限同资源的行经 Set 去重
        List<Long> direct = new java.util.ArrayList<>(permIds);
        SqlBatches.forEach(direct, batch ->
            permIds.addAll(roleResourcePermissionMapper.selectValidChildPermIdsByDependOnIds(tenantId, batch)));
        List<Long> all = new java.util.ArrayList<>(permIds);
        Set<Long> conditionIds = new java.util.LinkedHashSet<>();
        SqlBatches.forEach(all, batch ->
            conditionIds.addAll(roleResourcePermissionMapper.selectConditionIdsByPermIds(tenantId, batch)));
        if (!all.isEmpty()) {
            int affected = softDeleteBatch(tenantId, all, LocalDateTime.now());
            if (affected != all.size()) {
                // 盘点与软删之间行被改动：并发冲突而非参数问题，整体回滚
                throw new BizException(AccessErrorCode.PERMISSION_NOT_FOUND.getCode(),
                    "授权行在回收期间被并发改动，请重试");
            }
        }
        return new GrantRecycleResult(holderRoleIds, conditionIds);
    }
}
