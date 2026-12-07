package cn.ac.fage.accessmesh.access.projection;

import cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService;
import cn.ac.fage.accessmesh.access.grant.service.domain.AutoGrantMaterializationDomainService;
import cn.ac.fage.accessmesh.access.grant.service.domain.RoleResourcePermissionDomainService;
import cn.ac.fage.accessmesh.access.infrastructure.PermissionChangeContext;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.infrastructure.util.SqlBatches;
import cn.ac.fage.accessmesh.access.resource.entity.ResourceApiMapping;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceApiMappingDomainService;
import cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConditionDomainService;
import cn.ac.fage.accessmesh.access.type.enums.ResourceTypeCode;
import cn.ac.fage.accessmesh.common.exception.BizException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 投影实体软删的统一级联清理实现（T-ACCESS-170）：本地投影实体，以及外部主体的 USER 投影行。
 * <p>
 * 投影行、绑定行与授权行的写入复用各能力的既有领域入口；本类只负责把删除入口上分散的
 * 「删投影行 + 回收授权 + 登记失效」收敛为同一事务内的固定顺序。
 * </p>
 */
@Service
public class ProjectionCleanupDomainServiceImpl implements ProjectionCleanupDomainService {

    private final LocalProjectionDomainService localProjectionDomainService;
    private final SubjectDomainService subjectDomainService;
    private final AutoGrantMaterializationDomainService autoGrantMaterializationDomainService;
    private final RoleResourcePermissionDomainService roleResourcePermissionDomainService;
    private final ResourceApiMappingDomainService apiMappingDomainService;
    private final PermissionConditionDomainService conditionDomainService;

    public ProjectionCleanupDomainServiceImpl(LocalProjectionDomainService localProjectionDomainService,
                                              SubjectDomainService subjectDomainService,
                                              AutoGrantMaterializationDomainService autoGrantMaterializationDomainService,
                                              RoleResourcePermissionDomainService roleResourcePermissionDomainService,
                                              ResourceApiMappingDomainService apiMappingDomainService,
                                              PermissionConditionDomainService conditionDomainService) {
        this.localProjectionDomainService = localProjectionDomainService;
        this.subjectDomainService = subjectDomainService;
        this.autoGrantMaterializationDomainService = autoGrantMaterializationDomainService;
        this.roleResourcePermissionDomainService = roleResourcePermissionDomainService;
        this.apiMappingDomainService = apiMappingDomainService;
        this.conditionDomainService = conditionDomainService;
    }

    @Override
    public void cleanupUserProjections(Long tenantId, Set<Long> sysUserIds) {
        if (sysUserIds == null || sysUserIds.isEmpty()) {
            return;
        }
        recycleUserTargetGrants(tenantId, sysUserIds);
        localProjectionDomainService.batchDeleteAdminUsers(tenantId, sysUserIds);
    }

    @Override
    public void cleanupSubjectUserProjections(Long tenantId, Set<Long> subjectUserIds) {
        if (subjectUserIds == null || subjectUserIds.isEmpty()) {
            return;
        }
        recycleUserTargetGrants(tenantId, subjectUserIds);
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
        recycleTargetGrants(tenantId, resourceIds);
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
        recycleTargetGrants(tenantId, resourceIds);
        localProjectionDomainService.softDeleteRoleResources(tenantId, roleIds);
        PermissionChangeContext.markUsers(tenantId, affectedUserIds);
        PermissionChangeContext.markRoleSnapshots(tenantId, roleIds);
    }

    /**
     * USER 投影行的目标侧授权级联：投影行 code 为主体 ID（本地用户 sys_user.id 与外部主体
     * abstract_user.id 同值），授权行以 resource_entity.id 定位，须在投影行软删前取 id。
     */
    private void recycleUserTargetGrants(Long tenantId, Set<Long> subjectUserIds) {
        recycleTargetGrants(tenantId, localProjectionDomainService.findProjectionResourceIds(
            tenantId, ResourceTypeCode.USER, codes(subjectUserIds)));
    }

    /**
     * 目标侧授权级联：软删指向投影资源行的授权行及其 depend_on 子权限（子权限可能跨资源类型，
     * 按 depend_on 展开），按引用归零回收行上内联条件，并登记受影响角色与服务。
     */
    private void recycleTargetGrants(Long tenantId, List<Long> resourceIds) {
        if (resourceIds.isEmpty()) {
            return;
        }
        Set<Long> affectedRoleIds = new LinkedHashSet<>();
        Set<String> affectedServiceCodes = new LinkedHashSet<>();
        List<Long> mainPermIds = new ArrayList<>();
        SqlBatches.forEach(resourceIds, batch -> {
            affectedRoleIds.addAll(roleResourcePermissionDomainService.selectRoleIdsByResourceIds(tenantId, batch));
            apiMappingDomainService.selectByResourceEntityIds(tenantId, new LinkedHashSet<>(batch)).stream()
                .map(ResourceApiMapping::getServiceCode)
                .filter(code -> code != null && !code.isBlank())
                .forEach(affectedServiceCodes::add);
            mainPermIds.addAll(roleResourcePermissionDomainService.selectValidPermIdsByResourceIds(tenantId, batch));
        });
        if (!mainPermIds.isEmpty()) {
            // 去重：子权限与主权限指向同一资源行时同一授权行会同时出现在两侧，下方按行数比对
            Set<Long> distinctPermIds = new LinkedHashSet<>(mainPermIds);
            distinctPermIds.addAll(
                roleResourcePermissionDomainService.selectValidChildPermIdsByDependOnIds(tenantId, mainPermIds));
            List<Long> permIds = new ArrayList<>(distinctPermIds);
            Set<Long> inlineCandidates = new LinkedHashSet<>();
            LocalDateTime now = LocalDateTime.now();
            int[] affected = {0};
            SqlBatches.forEach(permIds, batch -> {
                // 条件候选须在软删前收集：回收判定只读有效行
                inlineCandidates.addAll(
                    roleResourcePermissionDomainService.selectConditionIdsByPermIds(tenantId, batch));
                affected[0] += roleResourcePermissionDomainService.softDeleteBatch(tenantId, batch, now);
            });
            if (affected[0] != permIds.size()) {
                // 盘点与软删之间行被并发改动：并发冲突而非参数问题，整体回滚
                throw new BizException(AccessErrorCode.PERMISSION_NOT_FOUND.getCode(),
                    "目标侧授权行在回收期间被并发改动，请重试");
            }
            if (!inlineCandidates.isEmpty()) {
                conditionDomainService.recycleOrphanInlineConditions(tenantId, inlineCandidates);
            }
        }
        PermissionChangeContext.markRoles(tenantId, affectedRoleIds);
        PermissionChangeContext.markServiceCodes(tenantId, affectedServiceCodes);
    }

    private static Set<String> codes(Set<Long> ids) {
        return ids.stream().map(String::valueOf).collect(Collectors.toCollection(LinkedHashSet::new));
    }
}
