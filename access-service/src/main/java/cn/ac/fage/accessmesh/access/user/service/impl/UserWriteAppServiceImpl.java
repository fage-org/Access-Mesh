package cn.ac.fage.accessmesh.access.user.service.impl;

import cn.ac.fage.accessmesh.access.user.service.domain.TenantAdminContinuityDomainService;
import cn.ac.fage.accessmesh.access.infrastructure.dto.IdsReq;
import cn.ac.fage.accessmesh.access.user.dto.req.UserCreateReq;
import cn.ac.fage.accessmesh.access.user.dto.req.UserUpdateReq;
import cn.ac.fage.accessmesh.access.user.dto.req.UserUpdateStatusReq;
import cn.ac.fage.accessmesh.access.user.dto.resp.UserCreateResp;
import cn.ac.fage.accessmesh.access.org.entity.SysOrg;
import cn.ac.fage.accessmesh.access.org.entity.SysOrgTreeConfig;
import cn.ac.fage.accessmesh.access.user.entity.SysUser;
import cn.ac.fage.accessmesh.access.org.entity.SysUserOrg;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import com.mybatisflex.core.util.UpdateEntity;

import cn.ac.fage.accessmesh.access.engine.constant.OperationCode;
import cn.ac.fage.accessmesh.access.engine.constant.OrgOperationCodeMapper;
import cn.ac.fage.accessmesh.access.engine.AdminPermissionValidator;
import cn.ac.fage.accessmesh.access.type.enums.ResourceTypeCode;
import cn.ac.fage.accessmesh.access.org.service.domain.OrgDomainService;
import cn.ac.fage.accessmesh.access.org.service.domain.OrgTreeConfigDomainService;
import cn.ac.fage.accessmesh.access.user.service.domain.UserDomainService;
import cn.ac.fage.accessmesh.access.org.service.domain.UserOrgDomainService;
import cn.ac.fage.accessmesh.access.org.service.OrgVisibilityQueryAppService;
import cn.ac.fage.accessmesh.access.user.service.UserWriteAppService;
import cn.ac.fage.accessmesh.access.infrastructure.AccessRequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.TenantContextHolder;
import cn.ac.fage.accessmesh.access.infrastructure.PermissionChange;
import cn.ac.fage.accessmesh.access.infrastructure.PermissionChangeContext;
import cn.ac.fage.accessmesh.access.projection.LocalProjectionDomainService;
import cn.ac.fage.accessmesh.access.projection.ProjectionCleanupDomainService;
import cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport;
import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.dev33.satoken.secure.BCrypt;
import cn.dev33.satoken.stp.StpUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 用户写编排：管理事实、权限投影同一事务。
 */
@Service
public class UserWriteAppServiceImpl implements UserWriteAppService {
    private final TenantAdminContinuityDomainService tenantAdminContinuity;


    private static final Logger log = LoggerFactory.getLogger(UserWriteAppServiceImpl.class);
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final UserDomainService userDomainService;
    private final UserOrgDomainService userOrgDomainService;
    private final OrgTreeConfigDomainService orgTreeConfigDomainService;
    private final OrgDomainService orgDomainService;
    private final AdminPermissionValidator permissionValidator;
    private final OrgVisibilityQueryAppService orgVisibilityQueryService;
    private final LocalProjectionDomainService localProjectionDomainService;
    private final ProjectionCleanupDomainService projectionCleanupDomainService;
    private final TreeWriteLockSupport treeWriteLockSupport;

    public UserWriteAppServiceImpl(UserDomainService userDomainService,
                                   UserOrgDomainService userOrgDomainService,
                                   OrgTreeConfigDomainService orgTreeConfigDomainService,
                                   OrgDomainService orgDomainService,
                                   AdminPermissionValidator permissionValidator,
                                   OrgVisibilityQueryAppService orgVisibilityQueryService,
                                   LocalProjectionDomainService localProjectionDomainService,
                                   ProjectionCleanupDomainService projectionCleanupDomainService,
                                   TreeWriteLockSupport treeWriteLockSupport,
                                 TenantAdminContinuityDomainService tenantAdminContinuity) {
        this.tenantAdminContinuity = tenantAdminContinuity;
        this.userDomainService = userDomainService;
        this.userOrgDomainService = userOrgDomainService;
        this.orgTreeConfigDomainService = orgTreeConfigDomainService;
        this.orgDomainService = orgDomainService;
        this.permissionValidator = permissionValidator;
        this.orgVisibilityQueryService = orgVisibilityQueryService;
        this.localProjectionDomainService = localProjectionDomainService;
        this.projectionCleanupDomainService = projectionCleanupDomainService;
        this.treeWriteLockSupport = treeWriteLockSupport;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @PermissionChange
    public UserCreateResp createUser(UserCreateReq req) {
        permissionValidator.checkTypeLevel(ResourceTypeCode.USER, OperationCode.CREATE);
        Long tenantId = TenantContextHolder.getTenantId();

        // status 仅接纳 0/1（T-ADMIN-022 语义收口：0=停用，1=启用；写入口全部拦截非法值）
        if (req.status() != null && req.status() != 0 && req.status() != 1) {
            throw new BizException(AccessErrorCode.ADMIN_INVALID_PARAM.getCode(), "状态值无效，必须为0(停用)或1(启用)");
        }
        if (req.orgId() != null) {
            treeWriteLockSupport.lockTreeWrites(tenantId, TreeWriteLockSupport.TreeLockTarget.SYS_ORG);
        }
        localProjectionDomainService.lockUserWrites(tenantId);
        if (userDomainService.existsByUsername(tenantId, req.username())) {
            throw new BizException(AccessErrorCode.ADMIN_USER_ALREADY_EXISTS.getCode(),
                AccessErrorCode.ADMIN_USER_ALREADY_EXISTS.getMessage());
        }
        if (req.phone() != null && userDomainService.existsByPhone(tenantId, req.phone())) {
            throw new BizException(AccessErrorCode.PHONE_ALREADY_EXISTS.getCode(),
                AccessErrorCode.PHONE_ALREADY_EXISTS.getMessage());
        }

        // T-ORG-001（architecture §12.2）：预取主体 ID N → 显式同 ID 写 abstract_user(external_id=N)
        // 与 sys_user(id=N)，两表共用 abstract_user.id 序列，与外部主体取号互不碰撞。
        // status 缺省解析一次、两侧同源（T-ACCESS-021 E2E 发现的缺陷修复：此前 sys_user 侧
        // 默认 1=启用而 isEnabled(null)=false，未传 status 时建成「启用+禁用」自相矛盾的主体，
        // 权限管线按禁用主体解析 → 快照恒空 → 全接口 403）。语义以 DDL 为准：1=启用，0=停用。
        Integer status = req.status() != null ? req.status() : 1;
        Long subjectId = localProjectionDomainService.createLocalUserSubject(
            tenantId, req.name(), isEnabled(status));

        SysUser user = new SysUser();
        user.setId(subjectId);
        user.setTenantId(tenantId);
        user.setUsername(req.username());
        user.setName(req.name());
        user.setPhone(req.phone());
        user.setEmail(req.email());
        String initialPassword = generateRandomPassword();
        user.setPassword(BCrypt.hashpw(initialPassword));
        user.setStatus(status);
        // UserCreateReq 无 gender/user_type/force_reset_pwd 字段，显式 NULL 插入会绕过列默认值
        // 触发 NOT NULL 约束（DDL：gender 0=未知，user_type 1=人员，force_reset_pwd 随机初始密码须强制改密）
        user.setGender(0);
        user.setUserType(1);
        user.setForceResetPwd(true);
        user.setCreatedAt(LocalDateTime.now());
        user.setUpdatedAt(LocalDateTime.now());
        user.setDeleteFlag(0L);
        userDomainService.insert(user);

        PermissionChangeContext.markUsers(tenantId, Set.of(subjectId));

        if (req.orgId() != null) {
            SysOrg targetOrg = orgDomainService.selectValidById(tenantId, req.orgId());
            permissionValidator.checkInstanceLevel(
                ResourceTypeCode.ORG, String.valueOf(req.orgId()),
                OrgOperationCodeMapper.resolveForUserOrg(
                    targetOrg != null ? targetOrg.getOrgType() : null, OperationCode.UPDATE));

            // SYS_ORG 树锁：默认树范围校验与成员挂载须与切默认/改默认根
            // 串行——否则并发 setDefault 的归属守卫看不到本事务未提交的新成员关系而放行切树，
            // 新用户只落在旧树（创建成功却不在默认身份目录，用户列表不可见）。锁先于默认树
            // 范围首读；目标类型与成员动作码在同一锁内解析，避免结构变化穿过检查。
            SysOrgTreeConfig defaultTree = requireDefaultTreeConfigOfOrg(tenantId, req.orgId());

            SysUserOrg userOrg = new SysUserOrg();
            userOrg.setTenantId(tenantId);
            userOrg.setUserId(user.getId());
            userOrg.setOrgId(req.orgId());
            // 新用户的默认树首条关系：主标记不受同树旧主与唯一索引影响
            userOrg.setIsPrimary(req.primaryOrg() != null ? req.primaryOrg() : true);
            userOrg.setTreeConfigId(defaultTree.getId());
            userOrg.setCreatedAt(LocalDateTime.now());
            userOrg.setUpdatedAt(LocalDateTime.now());
            userOrg.setDeleteFlag(0L);
            userOrgDomainService.insertBatch(List.of(userOrg));

            String roleTypeCode = resolveOrgRoleTypeCode(targetOrg);
            // POSITION 绑定 relation 指向所属组织（岗位的 parentId）
            localProjectionDomainService.bindUserOrg(
                tenantId, user.getId(), req.orgId(), roleTypeCode,
                targetOrg != null ? targetOrg.getParentId() : null);
        }

        log.info("Projected user create: userId={}, subjectId={}", user.getId(), subjectId);
        return new UserCreateResp(user.getId(), initialPassword);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @PermissionChange
    public void updateUser(UserUpdateReq req) {
        var adminBefore = tenantAdminContinuity.begin(TenantContextHolder.getTenantId());
        Long currentUserId = currentOperatorId();
        boolean self = req.id().equals(currentUserId);
        // status 仅接纳 0/1（T-ADMIN-022 语义收口：0=停用，1=启用，临时锁定不落库）。
        // 值域校验先于门禁（对齐 updateStatus 先验参后门禁顺序；T-PERM-067 处置：门禁先行会使
        // 非法 status 值报安全拒绝而非 10008 业务拒绝——LoginLockTemporaryPgIT 锁定该形态）
        if (req.status() != null && req.status() != 0 && req.status() != 1) {
            throw new BizException(AccessErrorCode.ADMIN_INVALID_PARAM.getCode(), "状态值无效，必须为0(停用)或1(启用)");
        }
        // T-PERM-067（Q-002 收窄定案）：启停不豁免——status 写入无论自身与否均走启停分权。
        // 自身 status=0 对齐 /user/enable 的 CANNOT_DISABLE_SELF 硬禁（此前本入口自身全免，
        // 旁路了同规则硬禁）；自身 status=1 与非自身一致须持 USER:ENABLE
        // （T-ACCESS-034 字段分档：防仅持 UPDATE 旁路启停——停用清空目标有效角色 / 复活被停用账号）
        if (req.status() != null) {
            if (self && req.status() == 0) {
                throw new BizException(AccessErrorCode.CANNOT_DISABLE_SELF.getCode(),
                    AccessErrorCode.CANNOT_DISABLE_SELF.getMessage());
            }
            permissionValidator.checkInstanceLevel(
                ResourceTypeCode.USER, String.valueOf(req.id()), OperationCode.ENABLE);
        }
        // 档案字段（name/phone/email）自身豁免保留——自助资料编辑基线能力；非自身须持 USER:UPDATE
        if (!self) {
            permissionValidator.checkInstanceLevel(
                ResourceTypeCode.USER, String.valueOf(req.id()), OperationCode.UPDATE);
        }
        Long tenantId = TenantContextHolder.getTenantId();
        SysUser user = userDomainService.selectValidById(tenantId, req.id());
        if (user == null) {
            throw new BizException(AccessErrorCode.ADMIN_USER_NOT_FOUND.getCode(),
                AccessErrorCode.ADMIN_USER_NOT_FOUND.getMessage());
        }
        boolean phoneClear = Boolean.TRUE.equals(req.phoneClear());
        boolean emailClear = Boolean.TRUE.equals(req.emailClear());
        if (!phoneClear && req.phone() != null && !req.phone().equals(user.getPhone())
            && userDomainService.existsByPhone(tenantId, req.phone())) {
            throw new BizException(AccessErrorCode.PHONE_ALREADY_EXISTS.getCode(),
                AccessErrorCode.PHONE_ALREADY_EXISTS.getMessage());
        }
        // 可选字段仅更新提供的字段（null 跳过，保留原值）；清空走 xxxClear 显式标志（T-API-004，
        // U006 拍板：冲突已在 DTO @AssertTrue 拒绝，此处 phoneClear=true 时 phone 必为 null）。
        // 内存对象保持旧值 → 投影 upsert 使用事实最新值，管理事实与投影一致。
        if (req.name() != null) {
            user.setName(req.name());
        }
        if (phoneClear) {
            user.setPhone(null);
        } else if (req.phone() != null) {
            user.setPhone(req.phone());
        }
        if (emailClear) {
            user.setEmail(null);
        } else if (req.email() != null) {
            user.setEmail(req.email());
        }
        if (req.status() != null) {
            user.setStatus(req.status());
        }
        user.setUpdatedAt(LocalDateTime.now());
        // 2026-10-06 逐任务评审 P1-3：本入口对 sys_user 只拥有档案四列+时间戳——统一
        // UpdateEntity patch 写（仅请求触达的列），绝不整实体回写。selectValidById 为
        // 非锁读，update(user) 会把凭据列（password/force_reset_pwd）等全部非空列一并
        // 写回，与并发 resetPassword 交错时静默恢复旧密码哈希（旧 OAuth2 凭据复活）；
        // 触达列 patch 写同时消除未触达列的陈旧值覆盖（清空须显式写 null 列同理由，
        // T-API-004/U006 语义不变：null 跳过保留原值、清空走 xxxClear 显式标志）
        SysUser patch = UpdateEntity.of(SysUser.class);
        patch.setId(user.getId());
        if (req.name() != null) {
            patch.setName(user.getName());
        }
        if (phoneClear || req.phone() != null) {
            patch.setPhone(user.getPhone());
        }
        if (emailClear || req.email() != null) {
            patch.setEmail(user.getEmail());
        }
        if (req.status() != null) {
            patch.setStatus(user.getStatus());
        }
        patch.setUpdatedAt(user.getUpdatedAt());
        userDomainService.update(patch);

        Long abstractUserId = localProjectionDomainService.upsertAdminUser(
            tenantId, user.getId(), user.getName(), isEnabled(user.getStatus()));
        PermissionChangeContext.markUsers(tenantId, Set.of(abstractUserId));
        if (req.status() != null && req.status() == 0) {
            // 经资料编辑入口停用同样吊销会话（与 /user/enable 停用同一结果，T-ACCESS-170）
            PermissionChangeContext.markLogoutUsers(tenantId, Set.of(user.getId()));
        }
        tenantAdminContinuity.finish(adminBefore);

    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @PermissionChange
    public void deleteUser(IdsReq req) {
        var adminBefore = tenantAdminContinuity.begin(TenantContextHolder.getTenantId());
        Long tenantId = TenantContextHolder.getTenantId();
        // 统一清理会软删指向 USER 投影行的目标侧授权：授权写入口（PermissionGrantAppServiceImpl）持
        // RESOURCE_ENTITY，须用同一把锁互斥；主体事务锁之后、入口内任何读取之前取（锁序见重构方案 §4.3）
        treeWriteLockSupport.lockTreeWrites(tenantId, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        long currentUserId = currentOperatorId();
        for (Long id : req.ids()) {
            if (id.equals(currentUserId)) {
                throw new BizException(AccessErrorCode.CANNOT_DELETE_SELF.getCode(),
                    AccessErrorCode.CANNOT_DELETE_SELF.getMessage());
            }
        }
        permissionValidator.checkBatchInstanceLevel(
            ResourceTypeCode.USER,
            req.ids().stream().map(String::valueOf).collect(Collectors.toList()),
            OperationCode.DELETE);
        validateUsersInDefaultTreeScope(tenantId, Set.copyOf(req.ids()));

        List<SysUser> users = userDomainService.selectValidByIds(tenantId, Set.copyOf(req.ids()));
        List<SysUserOrg> allUserOrgs = userOrgDomainService.findByUserIds(tenantId, req.ids());
        Set<Long> orgIds = allUserOrgs.stream().map(SysUserOrg::getOrgId).collect(Collectors.toSet());
        Map<Long, SysOrg> orgMap = orgIds.isEmpty()
            ? Map.of()
            : orgDomainService.batchSelectValidByIdsMap(tenantId, orgIds);

        // 批量解绑（一次批量加载 + 一次批量软删），替代循环单条 unbind N+1；
        // POSITION 成员 relation 指向所属组织（岗位的 parentId）
        List<LocalProjectionDomainService.UserOrgBindKey> unbindKeys = new java.util.ArrayList<>();
        for (SysUserOrg uo : allUserOrgs) {
            SysOrg org = orgMap.get(uo.getOrgId());
            if (org == null) {
                log.warn("Org not found when deleting user, skip unbind: userId={}, orgId={}",
                    uo.getUserId(), uo.getOrgId());
                continue;
            }
            unbindKeys.add(new LocalProjectionDomainService.UserOrgBindKey(
                uo.getUserId(), uo.getOrgId(), resolveOrgRoleTypeCode(org), org.getParentId()));
        }
        localProjectionDomainService.batchUnbindUserOrg(tenantId, unbindKeys);

        // 批量删除用户组织关系 + 批量软删用户（单条 SQL，替代循环单条删除）
        java.util.Set<Long> userIdSet = users.stream().map(SysUser::getId).collect(Collectors.toSet());
        userOrgDomainService.deleteByUserIds(tenantId, userIdSet);
        userDomainService.softDeleteBatch(tenantId, req.ids());

        // 批量解析 abstract_user.id + 统一级联清理投影（主体、user_role 绑定、USER 投影行与
        // 指向它的目标侧授权，T-ACCESS-170）
        java.util.LinkedHashSet<Long> abstractUserIds = new java.util.LinkedHashSet<>();
        Map<Long, Long> abstractIdBySysId = localProjectionDomainService.batchFindAdminUserIds(tenantId, userIdSet);
        projectionCleanupDomainService.cleanupUserProjections(tenantId, userIdSet);
        for (SysUser user : users) {
            Long abstractUserId = abstractIdBySysId.get(user.getId());
            if (abstractUserId != null) {
                abstractUserIds.add(abstractUserId);
            }
        }
        if (!abstractUserIds.isEmpty()) {
            PermissionChangeContext.markUsers(tenantId, abstractUserIds);
        }
        // 已登录会话不随软删自动失效：事务提交后吊销，防旧会话在 TTL 内继续访问（T-ACCESS-170）
        PermissionChangeContext.markLogoutUsers(tenantId, userIdSet);
        tenantAdminContinuity.finish(adminBefore);
        log.info("IAM_AUDIT tenantId={} operatorId={} action=USER_DELETE targetIds={}",
            tenantId, currentUserId, userIdSet);

    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @PermissionChange
    public void updateStatus(UserUpdateStatusReq req) {
        var adminBefore = tenantAdminContinuity.begin(TenantContextHolder.getTenantId());
        if (req.status() == null || (req.status() != 0 && req.status() != 1)) {
            throw new BizException(AccessErrorCode.ADMIN_INVALID_PARAM.getCode(), "状态值无效，必须为0(停用)或1(启用)");
        }
        if (req.status() == 0) {
            long currentUserId = currentOperatorId();
            for (Long id : req.ids()) {
                if (id.equals(currentUserId)) {
                    throw new BizException(AccessErrorCode.CANNOT_DISABLE_SELF.getCode(),
                        AccessErrorCode.CANNOT_DISABLE_SELF.getMessage());
                }
            }
        }
        permissionValidator.checkBatchInstanceLevel(
            ResourceTypeCode.USER,
            req.ids().stream().map(String::valueOf).collect(Collectors.toList()),
            OperationCode.ENABLE);
        Long tenantId = TenantContextHolder.getTenantId();
        validateUsersInDefaultTreeScope(tenantId, Set.copyOf(req.ids()));

        List<SysUser> existingUsers = userDomainService.selectValidByIds(tenantId, Set.copyOf(req.ids()));
        Set<Long> validIds = existingUsers.stream().map(SysUser::getId).collect(Collectors.toSet());
        if (validIds.isEmpty()) {
            return;
        }
        userDomainService.batchUpdateStatus(tenantId, List.copyOf(validIds), req.status());
        boolean enabled = req.status() == 1;
        // 批量投影 upsert/disable（单条 SQL 级），替代循环单条 upsertAdminUser
        Map<Long, Long> abstractIdBySysId;
        if (enabled) {
            List<LocalProjectionDomainService.UpsertUserKey> upsertKeys = existingUsers.stream()
                .map(u -> new LocalProjectionDomainService.UpsertUserKey(
                    u.getId(), u.getName(), true))
                .collect(Collectors.toList());
            abstractIdBySysId = localProjectionDomainService.batchUpsertAdminUsers(tenantId, upsertKeys);
        } else {
            abstractIdBySysId = localProjectionDomainService.batchFindAdminUserIds(tenantId, validIds);
            localProjectionDomainService.batchDisableAdminUsers(tenantId, validIds);
        }
        for (SysUser user : existingUsers) {
            Long abstractUserId = abstractIdBySysId.get(user.getId());
            if (abstractUserId != null) {
                PermissionChangeContext.markUsers(tenantId, Set.of(abstractUserId));
            }
        }
        if (!enabled) {
            // 停用后已登录会话在 TTL 内仍有效：事务提交后吊销（T-ACCESS-170）
            PermissionChangeContext.markLogoutUsers(tenantId, validIds);
        }
        tenantAdminContinuity.finish(adminBefore);
        log.info("IAM_AUDIT tenantId={} operatorId={} action=USER_STATUS_UPDATE targetIds={} status={}",
            tenantId, AccessRequestContext.getOperatorId(), validIds, req.status());
    }

    // 默认树归属按组织所属树配置与默认配置比对（T-ACCESS-170，不展开默认树）；无默认配置、
    // 根失联、组织游离或属于其他树时统一折算 ORG_NOT_IN_DEFAULT_TREE
    private SysOrgTreeConfig requireDefaultTreeConfigOfOrg(Long tenantId, Long orgId) {
        SysOrgTreeConfig defaultTree =
            orgTreeConfigDomainService.findDefaultTreeConfigOfOrg(tenantId, orgId);
        if (defaultTree == null) {
            throw new BizException(AccessErrorCode.ORG_NOT_IN_DEFAULT_TREE.getCode(),
                AccessErrorCode.ORG_NOT_IN_DEFAULT_TREE.getMessage());
        }
        return defaultTree;
    }

    private void validateUsersInDefaultTreeScope(Long tenantId, Set<Long> userIds) {
        List<SysOrgTreeConfig> defaultConfigs = orgTreeConfigDomainService.findDefaultConfigs(tenantId);
        if (defaultConfigs.isEmpty()) {
            return;
        }
        Long operatorId = currentOperatorId();
        Set<Long> visibleOrgIds = orgVisibilityQueryService.getOperatorVisibleDefaultTreeOrgIds(tenantId, operatorId);
        if (visibleOrgIds.isEmpty()) {
            throw new BizException(AccessErrorCode.USER_NOT_IN_OPERATOR_VISIBLE_SCOPE.getCode(),
                AccessErrorCode.USER_NOT_IN_OPERATOR_VISIBLE_SCOPE.getMessage());
        }
        List<SysUserOrg> visibleUserOrgs = userOrgDomainService.findByOrgIds(
            tenantId, List.copyOf(visibleOrgIds));
        Set<Long> usersInVisibleScope = visibleUserOrgs.stream()
            .map(SysUserOrg::getUserId)
            .collect(Collectors.toSet());
        for (Long userId : userIds) {
            if (!usersInVisibleScope.contains(userId)) {
                throw new BizException(AccessErrorCode.USER_NOT_IN_OPERATOR_VISIBLE_SCOPE.getCode(),
                    AccessErrorCode.USER_NOT_IN_OPERATOR_VISIBLE_SCOPE.getMessage());
            }
        }
    }

    private static String resolveOrgRoleTypeCode(SysOrg org) {
        if (org == null) {
            return "ORG";
        }
        if (OrgOperationCodeMapper.isPositionOrg(org.getOrgType())) {
            return "POSITION";
        }
        return "ORG";
    }

    private static boolean isEnabled(Integer status) {
        return status != null && status == 1;
    }

    private static Long currentOperatorId() {
        Long operatorId = AccessRequestContext.getOperatorId();
        if (operatorId != null) {
            return operatorId;
        }
        return StpUtil.getLoginIdAsLong();
    }

    private static String generateRandomPassword() {
        String upper = "ABCDEFGHIJKLMNOPQRSTUVWXYZ";
        String lower = "abcdefghijklmnopqrstuvwxyz";
        String digits = "0123456789";
        String special = "!@#$%^&*";
        String allChars = upper + lower + digits + special;
        StringBuilder password = new StringBuilder();
        password.append(upper.charAt(SECURE_RANDOM.nextInt(upper.length())));
        password.append(lower.charAt(SECURE_RANDOM.nextInt(lower.length())));
        password.append(digits.charAt(SECURE_RANDOM.nextInt(digits.length())));
        password.append(special.charAt(SECURE_RANDOM.nextInt(special.length())));
        for (int i = 4; i < 12; i++) {
            password.append(allChars.charAt(SECURE_RANDOM.nextInt(allChars.length())));
        }
        return password.toString();
    }
}
