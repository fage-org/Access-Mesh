package cn.ac.fage.accessmesh.access.resource.service.domain.impl;

import cn.ac.fage.accessmesh.access.grant.service.domain.AutoGrantMaterializationDomainService;
import cn.ac.fage.accessmesh.access.grant.service.domain.RoleResourcePermissionDomainService;
import cn.ac.fage.accessmesh.access.infrastructure.PermissionChangeContext;
import cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport;
import cn.ac.fage.accessmesh.access.infrastructure.util.SqlBatches;
import cn.ac.fage.accessmesh.access.resource.entity.ResourceApiMapping;
import cn.ac.fage.accessmesh.access.resource.service.domain.DependencyCompilationDomainService;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceApiMappingDomainService;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceAssociationDomainService;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceDeletionDomainService;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceDeletionDomainService.FootprintRecycleResult;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceEntityDomainService;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * 统一资源删除入口实现（T-ACCESS-171，重构方案 §5.1）。
 * <p>
 * 硬契约见接口 javadoc：不声明事务、不碰缓存；入口先取 {@code RESOURCE_ENTITY} 树写锁再读取，
 * 映射行与服务编码的盘点先于首个写入（授权行盘点在门面内先于授权行软删）。授权行只经授权事实门面
 * 软删（版本随门面递增），AUTO_DEP 行只经自动授权物化增删（版本随物化递增），本类不直接写授权行；
 * 指向被删资源的 API 映射行经映射事实
 * 服务随行软删。映射行软删与授权行回收这段序列只在 {@link #recycleResourceFootprint} 一处编排，
 * 本类的 {@link #deleteResources} 与投影清理、类型删除共用（T-ACCESS-178，架构测试
 * {@code ResourceFootprintRecycleBoundaryTest} 锁定两个回收入口没有其他调用方）。
 * </p>
 */
@Service
public class ResourceDeletionDomainServiceImpl implements ResourceDeletionDomainService {

    private final ResourceEntityDomainService resourceEntities;
    private final ResourceAssociationDomainService associations;
    private final RoleResourcePermissionDomainService grants;
    private final DependencyCompilationDomainService compilation;
    private final AutoGrantMaterializationDomainService autoGrants;
    private final ResourceApiMappingDomainService apiMappings;
    private final TreeWriteLockSupport locks;

    public ResourceDeletionDomainServiceImpl(ResourceEntityDomainService resourceEntities,
                                             ResourceAssociationDomainService associations,
                                             RoleResourcePermissionDomainService grants,
                                             DependencyCompilationDomainService compilation,
                                             AutoGrantMaterializationDomainService autoGrants,
                                             ResourceApiMappingDomainService apiMappings,
                                             TreeWriteLockSupport locks) {
        this.resourceEntities = resourceEntities;
        this.associations = associations;
        this.grants = grants;
        this.compilation = compilation;
        this.autoGrants = autoGrants;
        this.apiMappings = apiMappings;
        this.locks = locks;
    }

    @Override
    public Set<Long> expandDeletionScope(Long tenantId, Set<Long> targetIds) {
        if (targetIds == null || targetIds.isEmpty()) {
            return Set.of();
        }
        locks.lockTreeWrites(tenantId, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        Set<Long> scope = new HashSet<>();
        // 待展开的种子：首轮 = 请求目标；其后 = 上一轮新发现的 EXCLUSIVE 专属子资源。
        // 子孙查询是递归 CTE，一次返回全部后代——树子孙不再逐层追问，迭代只沿专属子资源嵌套链前进
        Set<Long> seeds = new HashSet<>(targetIds);
        while (!seeds.isEmpty()) {
            Set<Long> branch = new HashSet<>(seeds);
            SqlBatches.forEach(ordered(seeds), batch ->
                branch.addAll(resourceEntities.batchGetDescendantIds(tenantId, new HashSet<>(batch)).values()
                    .stream().flatMap(List::stream).toList()));
            scope.addAll(branch);
            // 专属子资源可能挂在树子孙上，按「种子 ∪ 子孙」整支展开
            Set<Long> exclusive = new HashSet<>();
            SqlBatches.forEach(ordered(branch), batch ->
                exclusive.addAll(associations.expandResourceDeletion(tenantId, new HashSet<>(batch))));
            exclusive.removeAll(scope);
            seeds = exclusive;
        }
        return scope;
    }

    @Override
    public Set<Long> deleteResources(Long tenantId, Set<Long> targetIds, Long actorId) {
        if (targetIds == null || targetIds.isEmpty()) {
            return Set.of();
        }
        Set<Long> scope = expandDeletionScope(tenantId, targetIds);
        List<Long> resourceIds = ordered(scope);
        LocalDateTime now = LocalDateTime.now();

        // ---- 写入：足迹（映射行 → 授权行与子权限）→ 资源行 → 关系行 → 依赖收缩 → AUTO_DEP 重算 ----
        // 失效广播范围（资源 → API 映射的服务编码）与随资源失效的映射行在足迹回收内盘点，先于首个写入
        FootprintRecycleResult footprint = recycleResourceFootprint(tenantId, resourceIds, now);
        SqlBatches.forEach(resourceIds, batch -> resourceEntities.softDeleteBatch(tenantId, batch, now));
        Set<Long> affectedRoleIds = footprint.roleIds();
        // 关系行在其关联侧授权回收之后清理：上方已按被删资源整集回收授权行，这里的关联授权
        // 回收只兜住历史孤儿（父授权行早已软删的子权限），其角色重算随行生效
        associations.removeResourceAssociations(tenantId, scope, actorId);
        Set<Long> affectedEntities = compilation.resourcesDeleted(tenantId, resourceIds, now);
        Set<Long> changedRoles = new LinkedHashSet<>(autoGrants.recomputeByResourceEntities(tenantId, affectedEntities));
        // 删除前盘点到的持有角色集合同样交给物化服务重算（自动授权设计 §7 完整触发面）：种子行已随
        // 资源删除，受影响角色不能只靠删除后剩余的授权行反查
        Set<Long> holders = new LinkedHashSet<>(affectedRoleIds);
        holders.removeAll(changedRoles);
        if (!holders.isEmpty()) {
            changedRoles.addAll(autoGrants.recompute(tenantId, holders));
        }

        // ---- 登记失效：由调用方的 @PermissionChange 切面在提交后执行 ----
        Set<Long> roles = new LinkedHashSet<>(affectedRoleIds);
        roles.addAll(changedRoles);
        if (!roles.isEmpty()) {
            PermissionChangeContext.markRoles(tenantId, roles);
        }
        if (!footprint.serviceCodes().isEmpty()) {
            PermissionChangeContext.markServiceCodes(tenantId, footprint.serviceCodes());
        }
        return scope;
    }

    @Override
    public FootprintRecycleResult recycleResourceFootprint(Long tenantId, List<Long> resourceIds,
                                                           LocalDateTime deletedAt) {
        if (resourceIds == null || resourceIds.isEmpty()) {
            return FootprintRecycleResult.EMPTY;
        }
        // 入参先去重并升序：防止调用方传入跨批重复 ID 时同一映射行被收集多次
        Set<Long> unique = new TreeSet<>();
        for (Long id : resourceIds) {
            if (id != null) {
                unique.add(id);
            }
        }
        if (unique.isEmpty()) {
            return FootprintRecycleResult.EMPTY;
        }
        List<Long> uniqueIds = new ArrayList<>(unique);
        // ---- 盘点：指向这些资源行的有效映射行与随行失效的服务编码，先于映射行软删 ----
        List<ResourceApiMapping> deadMappings = new ArrayList<>();
        SqlBatches.forEach(uniqueIds, batch ->
            deadMappings.addAll(apiMappings.selectByResourceEntityIds(tenantId, new LinkedHashSet<>(batch))));
        Set<String> serviceCodes = new TreeSet<>();
        for (ResourceApiMapping mapping : deadMappings) {
            String code = mapping.getServiceCode();
            if (code != null && !code.isBlank()) {
                serviceCodes.add(code);
            }
        }

        // ---- 写入：映射行 → 授权行与子权限 ----
        // 指向资源行的映射行是已注销的路由，随资源行软删；所属服务的准入快照配置代次在映射事实服务内
        // 同事务递增
        if (!deadMappings.isEmpty()) {
            apiMappings.softDeleteWithResources(tenantId, deadMappings, deletedAt);
        }
        // 授权行盘点只读授权表（不依赖资源行有效性）；门面内盘点先于授权行软删，行数与盘点不一致抛
        // PERMISSION_NOT_FOUND 整体回滚
        Set<Long> roleIds = grants.recycleGrantsOnResources(tenantId, uniqueIds, deletedAt).holderRoleIds();
        return new FootprintRecycleResult(Collections.unmodifiableSet(roleIds),
            Collections.unmodifiableSet(serviceCodes));
    }

    @Override
    public Set<Long> deleteServiceDependencies(Long tenantId, Set<String> serviceCodes) {
        if (serviceCodes == null || serviceCodes.isEmpty()) {
            return Set.of();
        }
        locks.lockTreeWrites(tenantId, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        Set<Long> affectedEntities = compilation.servicesDeleted(tenantId, serviceCodes, LocalDateTime.now());
        if (affectedEntities.isEmpty()) {
            return Set.of();
        }
        Set<Long> changedRoles = autoGrants.recomputeByResourceEntities(tenantId, affectedEntities);
        if (!changedRoles.isEmpty()) {
            PermissionChangeContext.markRoles(tenantId, changedRoles);
        }
        return changedRoles;
    }

    private static List<Long> ordered(Set<Long> ids) {
        return new ArrayList<>(new TreeSet<>(ids));
    }
}
