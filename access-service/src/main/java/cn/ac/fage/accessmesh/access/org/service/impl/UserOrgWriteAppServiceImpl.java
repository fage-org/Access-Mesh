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
import java.util.HashMap;
import java.util.HashSet;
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
                OrgOperationCodeMapper.resolveForUserOrg(OrgOperationCodeMapper.POSITION, OperationCode.UPDATE));
        }
        // 树归属、归属守卫和投影写入均在同一 SYS_ORG 锁内：tree_config_id 取自组织所属树配置，
        // 游离组织在解析阶段整批拒绝（T-ACCESS-170）
        Map<Long, SysOrgTreeConfig> treeByOrgId =
            orgTreeConfigDomainService.resolveTreeConfigs(tenantId, requestedOrgIds);
        List<SysUserOrg> existingRelations = userOrgDomainService.findByUserId(tenantId, req.userId());
        Set<Long> existingOrgIds = existingRelations.stream()
            .map(SysUserOrg::getOrgId)
            .collect(Collectors.toSet());
        List<Long> newOrgIds = requestedOrgIds.stream()
            .filter(orgId -> !existingOrgIds.contains(orgId))
            .toList();
        guardSingleAssoc(tenantId, requestedOrgIds, newOrgIds, orgMap, treeByOrgId, existingRelations);

        // 主组织仅默认组织树生效（非默认树关系一律 is_primary=false）；primaryOrgId 须落在
        // orgIds 内或用户已有关系内，否则拒绝——旧实现对「不在两者之内但在默认树内」的
        // primaryOrgId 会清掉旧主又置不上新主，主归属静默丢失
        Long primaryOrgId = req.primaryOrgId();
        boolean primaryInDefaultTree = false;
        Long primaryTreeConfigId = null;
        if (primaryOrgId != null) {
            SysOrgTreeConfig requestedTree = treeByOrgId.get(primaryOrgId);
            primaryTreeConfigId = requestedTree != null ? requestedTree.getId()
                : existingRelations.stream()
                    .filter(relation -> primaryOrgId.equals(relation.getOrgId()))
                    .map(SysUserOrg::getTreeConfigId)
                    .findFirst().orElse(null);
            if (primaryTreeConfigId == null) {
                throw new BizException(AccessErrorCode.USER_ORG_RELATION_NOT_FOUND.getCode(),
                    "primaryOrgId must be in orgIds or an existing relation of the user, primaryOrgId="
                        + primaryOrgId);
            }
            SysOrgTreeConfig defaultTree = orgTreeConfigDomainService.findDefaultTreeConfig(tenantId);
            primaryInDefaultTree = defaultTree != null && defaultTree.getId().equals(primaryTreeConfigId);
        }
        if (primaryInDefaultTree) {
            // 先清同树旧主再写新主关系行：默认树 is_primary=true 唯一部分索引不允许两行并存
            userOrgDomainService.clearPrimaryInTree(tenantId, req.userId(), primaryTreeConfigId);
        }
        LocalDateTime now = LocalDateTime.now();
        List<SysUserOrg> toInsert = new ArrayList<>();
        for (Long orgId : newOrgIds) {
            SysUserOrg assoc = new SysUserOrg();
            assoc.setTenantId(tenantId);
            assoc.setUserId(req.userId());
            assoc.setOrgId(orgId);
            assoc.setTreeConfigId(treeByOrgId.get(orgId).getId());
            assoc.setIsPrimary(primaryInDefaultTree && orgId.equals(primaryOrgId));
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
        if (primaryInDefaultTree && !newOrgIds.contains(primaryOrgId)) {
            // primaryOrgId 指向已有关系：仅在默认树内切换主标记，不影响其他组织树的 is_primary
            userOrgDomainService.setPrimaryOrgInTree(
                tenantId, req.userId(), primaryOrgId, primaryTreeConfigId);
        }
    }

    /**
     * single_assoc 按树真正限制（T-ACCESS-170）：请求命中的每棵 {@code single_assoc=true} 的树内，
     * 用户「已有组织归属数 + 本次新增组织归属数」不得超过 1，否则整批拒绝；
     * 岗位关系不计入归属数，也不触发校验（岗位树可多归属）。
     * 已有关系所属树直接读 {@code sys_user_org.tree_config_id}；仅命中单关联树时才回查已有组织的类型。
     */
    private void guardSingleAssoc(Long tenantId, List<Long> requestedOrgIds, List<Long> newOrgIds,
                                  Map<Long, SysOrg> orgMap, Map<Long, SysOrgTreeConfig> treeByOrgId,
                                  List<SysUserOrg> existingRelations) {
        Set<Long> singleAssocTreeIds = new HashSet<>();
        for (Long orgId : requestedOrgIds) {
            SysOrgTreeConfig tree = treeByOrgId.get(orgId);
            if (Boolean.TRUE.equals(tree.getSingleAssoc())
                && !OrgOperationCodeMapper.isPositionOrg(orgMap.get(orgId).getOrgType())) {
                singleAssocTreeIds.add(tree.getId());
            }
        }
        if (singleAssocTreeIds.isEmpty()) {
            return;
        }
        Set<Long> existingOrgIds = existingRelations.stream()
            .map(SysUserOrg::getOrgId)
            .collect(Collectors.toSet());
        Map<Long, SysOrg> existingOrgMap = existingOrgIds.isEmpty() ? Map.of()
            : orgDomainService.batchSelectValidByIdsMap(tenantId, existingOrgIds);
        Map<Long, Long> countByTreeId = new HashMap<>();
        for (SysUserOrg relation : existingRelations) {
            SysOrg relationOrg = existingOrgMap.get(relation.getOrgId());
            if (singleAssocTreeIds.contains(relation.getTreeConfigId())
                && !OrgOperationCodeMapper.isPositionOrg(relationOrg != null ? relationOrg.getOrgType() : null)) {
                countByTreeId.merge(relation.getTreeConfigId(), 1L, Long::sum);
            }
        }
        for (Long orgId : newOrgIds) {
            SysOrgTreeConfig tree = treeByOrgId.get(orgId);
            if (singleAssocTreeIds.contains(tree.getId())
                && !OrgOperationCodeMapper.isPositionOrg(orgMap.get(orgId).getOrgType())) {
                countByTreeId.merge(tree.getId(), 1L, Long::sum);
            }
        }
        if (countByTreeId.values().stream().anyMatch(count -> count > 1)) {
            throw new BizException(AccessErrorCode.ORG_SINGLE_ASSOC_VIOLATION.getCode(),
                AccessErrorCode.ORG_SINGLE_ASSOC_VIOLATION.getMessage());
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
        // 默认树归属按组织所属树配置与默认配置比对，不展开默认树（T-ACCESS-170）
        if (orgTreeConfigDomainService.isDefaultTreeOrg(tenantId, orgId)) {
            permissionValidator.checkInstanceLevel(
                ResourceTypeCode.USER, String.valueOf(userId), OperationCode.UPDATE);
            // 最后归属保护换绑共享守卫（T-ORG-002）：与组织删除级联、树配置切根同一判定语义，
            // 避免 AppService 内联过滤与共享守卫语义漂移。成员场景与原内联实现等价；
            // 非成员请求（用户本不属于该 org）由原实现的误拒 11013 修正为幂等放行
            // （候选集=该 org 现成员，非成员不在候选集，删除 0 行）
            Set<Long> defaultTreeOrgIds =
                new java.util.HashSet<>(orgTreeConfigDomainService.resolveDefaultTreeOrgIds(tenantId));
            Set<Long> retainedOrgIds = new java.util.HashSet<>(defaultTreeOrgIds);
            retainedOrgIds.remove(orgId);
            Set<Long> losingUserIds = orgTreeConfigDomainService.findUsersLosingDefaultHome(
                tenantId, defaultTreeOrgIds, retainedOrgIds);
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
