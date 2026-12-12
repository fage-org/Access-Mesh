package cn.ac.fage.accessmesh.access.projection;

import cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService;
import cn.ac.fage.accessmesh.access.grant.service.domain.AutoGrantMaterializationDomainService;
import cn.ac.fage.accessmesh.access.infrastructure.PermissionChangeContext;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceDeletionDomainService;
import cn.ac.fage.accessmesh.access.type.enums.ResourceTypeCode;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 投影实体软删的统一级联清理实现（T-ACCESS-170）：本地投影实体、外部主体的 USER 投影行，以及
 * 经同步通道删除的外部角色的 ROLE 投影行（T-ACCESS-171）。
 * <p>
 * 投影行、绑定行与授权行的写入复用各能力的既有领域入口；本类只负责把删除入口上分散的
 * 「回收足迹 + 软删投影行 + 登记失效」收敛为同一事务内的固定顺序。目标侧足迹（指向投影行的
 * API 映射行、授权行及其 depend_on 子权限）经统一资源删除入口的共享方法回收（T-ACCESS-178），
 * 本类不自行编排。
 * </p>
 */
@Service
public class ProjectionCleanupDomainServiceImpl implements ProjectionCleanupDomainService {

    private final LocalProjectionDomainService localProjectionDomainService;
    private final SubjectDomainService subjectDomainService;
    private final AutoGrantMaterializationDomainService autoGrantMaterializationDomainService;
    private final ResourceDeletionDomainService resourceDeletionDomainService;

    public ProjectionCleanupDomainServiceImpl(LocalProjectionDomainService localProjectionDomainService,
                                              SubjectDomainService subjectDomainService,
                                              AutoGrantMaterializationDomainService autoGrantMaterializationDomainService,
                                              ResourceDeletionDomainService resourceDeletionDomainService) {
        this.localProjectionDomainService = localProjectionDomainService;
        this.subjectDomainService = subjectDomainService;
        this.autoGrantMaterializationDomainService = autoGrantMaterializationDomainService;
        this.resourceDeletionDomainService = resourceDeletionDomainService;
    }

    @Override
    public void cleanupUserProjections(Long tenantId, Set<Long> sysUserIds) {
        if (sysUserIds == null || sysUserIds.isEmpty()) {
            return;
        }
        recycleUserProjectionFootprint(tenantId, sysUserIds);
        localProjectionDomainService.batchDeleteAdminUsers(tenantId, sysUserIds);
    }

    @Override
    public void cleanupSubjectUserProjections(Long tenantId, Set<Long> subjectUserIds) {
        if (subjectUserIds == null || subjectUserIds.isEmpty()) {
            return;
        }
        recycleUserProjectionFootprint(tenantId, subjectUserIds);
        localProjectionDomainService.softDeleteUserResources(tenantId, subjectUserIds);
    }

    @Override
    public void cleanupOrgProjection(Long tenantId, Long sysOrgId, Integer orgType) {
        if (sysOrgId == null) {
            return;
        }
        Long roleId = localProjectionDomainService.findAdminOrgRoleId(tenantId, sysOrgId, orgType);
        List<Long> resourceIds = localProjectionDomainService.findProjectionResourceIds(
            tenantId, ResourceTypeCode.ORG, Set.of(String.valueOf(sysOrgId)));
        if (roleId != null) {
            // 容器角色消亡：持有的授权行（含授权根种子）同事务回收，否则已删角色被物化器
            // 永久纳入、20069 守卫被死角色引用锁死（T-PERM-072 拍板 A）
            autoGrantMaterializationDomainService.recycleRoleGrants(tenantId, Set.of(roleId));
        }
        recycleProjectionFootprint(tenantId, resourceIds);
        localProjectionDomainService.deleteAdminOrg(tenantId, sysOrgId, orgType);
        if (roleId != null) {
            PermissionChangeContext.markRoles(tenantId, roleId);
            PermissionChangeContext.markRoleSnapshots(tenantId, Set.of(roleId));
        }
    }

    @Override
    public void cleanupRoleProjections(Long tenantId, Set<Long> roleIds) {
        if (roleIds == null || roleIds.isEmpty()) {
            return;
        }
        // 受影响用户按直接绑定反查，放在绑定软删前，失效不依赖提交后的角色行
        Set<Long> affectedUserIds = subjectDomainService.findUserIdsByEffectiveRoles(tenantId, roleIds);
        List<Long> resourceIds = localProjectionDomainService.findProjectionResourceIds(
            tenantId, ResourceTypeCode.ROLE, codes(roleIds));
        subjectDomainService.softDeleteUserRolesByTargetRoleIds(tenantId, roleIds, LocalDateTime.now());
        autoGrantMaterializationDomainService.recycleRoleGrants(tenantId, roleIds);
        recycleProjectionFootprint(tenantId, resourceIds);
        localProjectionDomainService.softDeleteRoleResources(tenantId, roleIds);
        PermissionChangeContext.markUsers(tenantId, affectedUserIds);
        PermissionChangeContext.markRoleSnapshots(tenantId, roleIds);
    }

    /**
     * USER 投影行的目标侧足迹级联：投影行 code 为主体 ID（本地用户 sys_user.id 与外部主体
     * abstract_user.id 同值），授权行以 resource_entity.id 定位，须在投影行软删前取 id。
     */
    private void recycleUserProjectionFootprint(Long tenantId, Set<Long> subjectUserIds) {
        recycleProjectionFootprint(tenantId, localProjectionDomainService.findProjectionResourceIds(
            tenantId, ResourceTypeCode.USER, codes(subjectUserIds)));
    }

    /**
     * 目标侧足迹级联：经统一资源删除入口的共享方法回收投影资源行的足迹——软删指向它的 API 映射行
     * （所属服务的准入快照配置代次同事务递增）、回收授权行及其 depend_on 子权限（子权限可能跨资源类型，
     * 按 depend_on 展开），并把盘点到的受影响角色与服务登记失效。先于投影行软删调用。
     */
    private void recycleProjectionFootprint(Long tenantId, List<Long> resourceIds) {
        if (resourceIds.isEmpty()) {
            return;
        }
        ResourceDeletionDomainService.FootprintRecycleResult footprint = resourceDeletionDomainService
            .recycleResourceFootprint(tenantId, resourceIds, LocalDateTime.now());
        PermissionChangeContext.markRoles(tenantId, footprint.roleIds());
        PermissionChangeContext.markServiceCodes(tenantId, footprint.serviceCodes());
    }

    private static Set<String> codes(Set<Long> ids) {
        return ids.stream().map(String::valueOf).collect(Collectors.toCollection(LinkedHashSet::new));
    }
}
