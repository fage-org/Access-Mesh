package cn.ac.fage.accessmesh.access.org.service.impl;

import cn.ac.fage.accessmesh.access.org.dto.req.UserOrgAssignReq;
import cn.ac.fage.accessmesh.access.org.entity.SysOrg;
import cn.ac.fage.accessmesh.access.org.entity.SysOrgTreeConfig;
import cn.ac.fage.accessmesh.access.org.entity.SysUserOrg;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.engine.constant.OperationCode;
import cn.ac.fage.accessmesh.access.engine.AdminPermissionValidator;
import cn.ac.fage.accessmesh.access.type.enums.ResourceTypeCode;
import cn.ac.fage.accessmesh.access.engine.constant.OrgOperationCodeMapper;
import cn.ac.fage.accessmesh.access.org.service.domain.OrgDomainService;
import cn.ac.fage.accessmesh.access.org.service.domain.OrgTreeConfigDomainService;
import cn.ac.fage.accessmesh.access.org.service.domain.UserOrgDomainService;
import cn.ac.fage.accessmesh.access.org.service.UserOrgWriteAppService;
import cn.ac.fage.accessmesh.access.infrastructure.TenantContextHolder;
import cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport;
import cn.ac.fage.accessmesh.access.infrastructure.PermissionChange;
import cn.ac.fage.accessmesh.access.infrastructure.PermissionChangeContext;
import cn.ac.fage.accessmesh.access.projection.LocalProjectionDomainService;
import cn.ac.fage.accessmesh.common.exception.BizException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class UserOrgWriteAppServiceImpl implements UserOrgWriteAppService {

    private final UserOrgDomainService userOrgDomainService;
    private final OrgTreeConfigDomainService orgTreeConfigDomainService;
    private final OrgDomainService orgDomainService;
    private final AdminPermissionValidator permissionValidator;
    private final LocalProjectionDomainService localProjectionDomainService;
    private final TreeWriteLockSupport treeWriteLockSupport;

    public UserOrgWriteAppServiceImpl(UserOrgDomainService userOrgDomainService,
                                      OrgTreeConfigDomainService orgTreeConfigDomainService,
                                      OrgDomainService orgDomainService,
                                      AdminPermissionValidator permissionValidator,
                                      LocalProjectionDomainService localProjectionDomainService,
                                      TreeWriteLockSupport treeWriteLockSupport) {
        this.userOrgDomainService = userOrgDomainService;
        this.orgTreeConfigDomainService = orgTreeConfigDomainService;
        this.orgDomainService = orgDomainService;
        this.permissionValidator = permissionValidator;
        this.localProjectionDomainService = localProjectionDomainService;
        this.treeWriteLockSupport = treeWriteLockSupport;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @PermissionChange
    public void assignUserToOrgs(UserOrgAssignReq req) {
        Long tenantId = TenantContextHolder.getTenantId();
        List<Long> requestedOrgIds = new ArrayList<>(new LinkedHashSet<>(req.orgIds()));
        if (requestedOrgIds.isEmpty()) {
            return;
        }
        treeWriteLockSupport.lockTreeWrites(tenantId, TreeWriteLockSupport.TreeLockTarget.SYS_ORG);
        localProjectionDomainService.lockUserWrites(tenantId);
        Map<Long, SysOrg> orgMap =
            orgDomainService.batchSelectValidByIdsMap(tenantId, new LinkedHashSet<>(requestedOrgIds));
        for (Long orgId : requestedOrgIds) {
            if (!orgMap.containsKey(orgId)) {
                throw new BizException(AccessErrorCode.ORG_NOT_FOUND.getCode(),
                    "org not found, orgId=" + orgId);
            }
        }
        List<String> regularOrgCodes = new ArrayList<>();
        List<String> positionCodes = new ArrayList<>();
        for (Long orgId : requestedOrgIds) {
            if (OrgOperationCodeMapper.isPositionOrg(orgMap.get(orgId).getOrgType())) {
                positionCodes.add(String.valueOf(orgId));
            } else {
                regularOrgCodes.add(String.valueOf(orgId));
            }
        }
        if (!regularOrgCodes.isEmpty()) {
            permissionValidator.checkBatchInstanceLevel(
                ResourceTypeCode.ORG, regularOrgCodes,
                OrgOperationCodeMapper.resolveForUserOrg(null, OperationCode.UPDATE));
        }
        if (!positionCodes.isEmpty()) {
            permissionValidator.checkBatchInstanceLevel(
                ResourceTypeCode.ORG, positionCodes,
                OrgOperationCodeMapper.resolveForUserOrg("2", OperationCode.UPDATE));
        }
        // 结构读取、归属守卫和投影写入均在同一 SYS_ORG 锁内。
        List<SysOrgTreeConfig> defaultConfigs = orgTreeConfigDomainService.findDefaultConfigs(tenantId);
        for (SysOrgTreeConfig config : defaultConfigs) {
            if (Boolean.TRUE.equals(config.getSingleAssoc()) && requestedOrgIds.size() > 1) {
                throw new BizException(AccessErrorCode.ORG_SINGLE_ASSOC_VIOLATION.getCode(),
                    AccessErrorCode.ORG_SINGLE_ASSOC_VIOLATION.getMessage());
            }
        }
        Set<Long> existingOrgIds = userOrgDomainService.findByUserId(tenantId, req.userId()).stream()
            .map(SysUserOrg::getOrgId)
            .collect(Collectors.toSet());
        LocalDateTime now = LocalDateTime.now();
        List<SysUserOrg> toInsert = new ArrayList<>();
        for (Long orgId : requestedOrgIds) {
            if (existingOrgIds.contains(orgId)) {
                continue;
            }
            SysUserOrg assoc = new SysUserOrg();
            assoc.setTenantId(tenantId);
            assoc.setUserId(req.userId());
            assoc.setOrgId(orgId);
            assoc.setIsPrimary(orgId.equals(req.primaryOrgId()));
            assoc.setCreatedAt(now);
            assoc.setUpdatedAt(now);
            assoc.setDeleteFlag(0L);
            toInsert.add(assoc);
        }
        if (!toInsert.isEmpty()) {
            userOrgDomainService.insertBatch(toInsert);
            Long abstractUserId = localProjectionDomainService.findAdminUserId(tenantId, req.userId());
            // 批量 BIND（一次批量加载 + 一次批量写），替代循环单条 bindUserOrg N+1；
            // POSITION 成员 relation 指向所属组织（岗位的 parentId）
            List<LocalProjectionDomainService.UserOrgBindKey> bindKeys = new ArrayList<>();
            for (SysUserOrg assoc : toInsert) {
                SysOrg org = orgMap.get(assoc.getOrgId());
                String roleTypeCode = OrgOperationCodeMapper.isPositionOrg(org.getOrgType()) ? "POSITION" : "ORG";
                bindKeys.add(new LocalProjectionDomainService.UserOrgBindKey(
                    assoc.getUserId(), assoc.getOrgId(), roleTypeCode, org.getParentId()));
            }
            localProjectionDomainService.batchBindUserOrg(tenantId, bindKeys);
            if (abstractUserId != null) {
                PermissionChangeContext.markUsers(tenantId, Set.of(abstractUserId));
            }
        }
        if (req.primaryOrgId() != null
            && toInsert.stream().noneMatch(a -> a.getOrgId().equals(req.primaryOrgId()))) {
            List<Long> defaultOrgIds = orgTreeConfigDomainService.resolveDefaultTreeOrgIds(tenantId);
            if (defaultOrgIds.contains(req.primaryOrgId())) {
                userOrgDomainService.setPrimaryOrgInScope(
                    tenantId, req.userId(), req.primaryOrgId(), defaultOrgIds);
            }
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @PermissionChange
    public void removeUserFromOrg(Long userId, Long orgId) {
        Long tenantId = TenantContextHolder.getTenantId();
        treeWriteLockSupport.lockTreeWrites(tenantId, TreeWriteLockSupport.TreeLockTarget.SYS_ORG);
        localProjectionDomainService.lockUserWrites(tenantId);
        SysOrg org = orgDomainService.selectValidById(tenantId, orgId);
        if (org == null) {
            throw new BizException(AccessErrorCode.ORG_NOT_FOUND.getCode(),
                "user-org unbind: org not found, orgId=" + orgId);
        }
        // parent 将用于精确解绑，必须来自锁内读取。
        List<Long> defaultTreeOrgIds = orgTreeConfigDomainService.resolveDefaultTreeOrgIds(tenantId);
        boolean isDefaultTreeOrg = defaultTreeOrgIds.contains(orgId);
        if (isDefaultTreeOrg) {
            permissionValidator.checkInstanceLevel(
                ResourceTypeCode.USER, String.valueOf(userId), OperationCode.UPDATE);
            // 最后归属保护换绑共享守卫（T-ORG-002）：与组织删除级联、树配置切根同一判定语义，
            // 避免 AppService 内联过滤与共享守卫语义漂移。成员场景与原内联实现等价；
            // 非成员请求（用户本不属于该 org）由原实现的误拒 11013 修正为幂等放行
            // （候选集=该 org 现成员，非成员不在候选集，删除 0 行）
            Set<Long> retainedOrgIds = new java.util.HashSet<>(defaultTreeOrgIds);
            retainedOrgIds.remove(orgId);
            Set<Long> losingUserIds = orgTreeConfigDomainService.findUsersLosingDefaultHome(
                tenantId, new java.util.HashSet<>(defaultTreeOrgIds), retainedOrgIds);
            if (losingUserIds.contains(userId)) {
                throw new BizException(AccessErrorCode.USER_LOSE_DEFAULT_TREE_HOME.getCode(),
                    AccessErrorCode.USER_LOSE_DEFAULT_TREE_HOME.getMessage());
            }
        } else {
            permissionValidator.checkInstanceLevel(
                ResourceTypeCode.ORG, String.valueOf(orgId),
                OrgOperationCodeMapper.resolveForUserOrg(org.getOrgType(), OperationCode.UPDATE));
        }
        userOrgDomainService.deleteByUserIdAndOrgId(tenantId, userId, orgId);
        String roleTypeCode = OrgOperationCodeMapper.isPositionOrg(org.getOrgType()) ? "POSITION" : "ORG";
        Long abstractUserId = localProjectionDomainService.findAdminUserId(tenantId, userId);
        // POSITION 成员 relation 指向所属组织（岗位的 parentId）
        localProjectionDomainService.unbindUserOrg(
            tenantId, userId, orgId, roleTypeCode, org.getParentId());
        if (abstractUserId != null) {
            PermissionChangeContext.markUsers(tenantId, Set.of(abstractUserId));
        }
    }
}
