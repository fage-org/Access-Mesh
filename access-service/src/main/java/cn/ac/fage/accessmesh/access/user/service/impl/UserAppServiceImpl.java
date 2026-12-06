package cn.ac.fage.accessmesh.access.user.service.impl;

import cn.ac.fage.accessmesh.access.infrastructure.PasswordResetLockSupport;
import cn.ac.fage.accessmesh.access.infrastructure.TenantContextHolder;
import cn.ac.fage.accessmesh.access.infrastructure.dto.IdsReq;
import cn.ac.fage.accessmesh.access.user.dto.req.MemberCandidatesReq;
import cn.ac.fage.accessmesh.access.user.dto.req.UserCreateReq;
import cn.ac.fage.accessmesh.access.user.dto.req.UserPageReq;
import cn.ac.fage.accessmesh.access.user.dto.req.UserUpdateReq;
import cn.ac.fage.accessmesh.access.user.dto.req.UserUpdateStatusReq;
import cn.ac.fage.accessmesh.access.user.dto.resp.MemberCandidateItemResp;
import cn.ac.fage.accessmesh.access.user.dto.resp.ResetPasswordResp;
import cn.ac.fage.accessmesh.access.user.dto.resp.UserCreateResp;
import cn.ac.fage.accessmesh.access.user.dto.resp.UserPageItemResp;
import cn.ac.fage.accessmesh.access.user.dto.resp.UserResp;
import cn.ac.fage.accessmesh.access.org.entity.SysOrg;
import cn.ac.fage.accessmesh.access.org.entity.SysOrgTreeConfig;
import cn.ac.fage.accessmesh.access.user.entity.SysUser;
import cn.ac.fage.accessmesh.access.org.entity.SysUserOrg;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.infrastructure.util.PageUtil;
import cn.ac.fage.accessmesh.access.infrastructure.util.CredentialPasswords;
import cn.ac.fage.accessmesh.access.user.mapper.SysUserMapper;
import cn.ac.fage.accessmesh.access.engine.constant.OperationCode;
import cn.ac.fage.accessmesh.access.engine.constant.OrgOperationCodeMapper;
import cn.ac.fage.accessmesh.access.engine.AdminPermissionValidator;
import cn.ac.fage.accessmesh.access.type.enums.ResourceTypeCode;
import cn.ac.fage.accessmesh.access.tenant.service.TenantSessionCredentials;
import cn.ac.fage.accessmesh.access.user.service.UserAppService;
import cn.ac.fage.accessmesh.access.user.service.UserWriteAppService;
import cn.ac.fage.accessmesh.access.org.service.domain.OrgDomainService;
import cn.ac.fage.accessmesh.access.org.service.OrgVisibilityQueryAppService;
import cn.ac.fage.accessmesh.access.org.service.domain.OrgTreeConfigDomainService;
import cn.ac.fage.accessmesh.access.user.service.domain.UserDomainService;
import cn.ac.fage.accessmesh.access.org.service.domain.UserOrgDomainService;
import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.ac.fage.accessmesh.perm.common.dto.resp.PageResp;
import cn.dev33.satoken.secure.BCrypt;
import cn.dev33.satoken.stp.StpUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 用户管理服务实现类
 * <p>
 * 提供用户的CRUD操作、批量操作、密码重置、状态管理等功能。
 * 写操作委托 {@code UserWriteAppService} 同一事务维护本地权限投影（管理事实与投影
 * 同一事务，不再有跨服务同步任务）。
 * 用户修改自己的档案字段（name/phone/email）无需权限校验（T-PERM-067 Q-002 收窄：
 * 档案豁免保留）；启停/删除不豁免，改密自身路径为自助通道，其他操作需要相应权限。
 * 使用BCrypt进行密码哈希，SecureRandom生成随机密码。
 *
 * @implNote v1.4 起所有读接口（{@link #getUser}、{@link #pageUsers}）必须经过
 *           {@code permissionValidator.checkTypeLevel(USER, VIEW)} 门禁。
 *           前端隐藏不是安全边界，禁止在新增读接口时省略。
 *           契约依据：{@code docs/design/org-user-permission-contract.md} v1.4 §4 B 区。
 *
 * @see docs/design/default-org-tree-user-lifecycle.md
 * </p>
 */
@Service
public class UserAppServiceImpl implements UserAppService {

    private static final Logger log = LoggerFactory.getLogger(UserAppServiceImpl.class);

    private final SysUserMapper userMapper;
    private final UserDomainService userDomainService;
    private final UserOrgDomainService userOrgDomainService;
    private final OrgTreeConfigDomainService orgTreeConfigDomainService;
    private final OrgDomainService orgDomainService;
    private final UserWriteAppService userWriteAppService;
    private final AdminPermissionValidator permissionValidator;
    private final OrgVisibilityQueryAppService orgVisibilityQueryService;
    private final PasswordResetLockSupport passwordResetLocks;
    private final TenantSessionCredentials sessionCredentials;

    /**
     * 构造函数注入依赖
     *
     * @param userMapper 用户数据访问Mapper
     * @param userDomainService 用户领域服务，处理用户数据查询和批量操作
     * @param userOrgDomainService 用户组织关联领域服务，处理组织分配
     * @param orgTreeConfigDomainService 组织树配置领域服务，校验默认树归属
     * @param orgDomainService 组织领域服务，校验组织是否属于默认树
     * @param permissionValidator 权限校验器，校验用户操作权限
     * @param sessionCredentials 原生会话凭据代次维护（改密/重置后轮换会话，T-ACCESS-167）
     */
    public UserAppServiceImpl(SysUserMapper userMapper,
                           UserDomainService userDomainService,
                           UserOrgDomainService userOrgDomainService,
                           OrgTreeConfigDomainService orgTreeConfigDomainService,
                           OrgDomainService orgDomainService,
                           UserWriteAppService userWriteAppService,
                           AdminPermissionValidator permissionValidator,
                           OrgVisibilityQueryAppService orgVisibilityQueryService,
                           PasswordResetLockSupport passwordResetLocks,
                           TenantSessionCredentials sessionCredentials) {
        this.userMapper = userMapper;
        this.userDomainService = userDomainService;
        this.userOrgDomainService = userOrgDomainService;
        this.orgTreeConfigDomainService = orgTreeConfigDomainService;
        this.orgDomainService = orgDomainService;
        this.userWriteAppService = userWriteAppService;
        this.permissionValidator = permissionValidator;
        this.orgVisibilityQueryService = orgVisibilityQueryService;
        this.passwordResetLocks = passwordResetLocks;
        this.sessionCredentials = sessionCredentials;
    }

    /**
     * 创建用户
     * <p>
     * 创建新用户并生成随机初始密码（BCrypt哈希存储）。
     * 支持创建时一步完成默认组织树分配（orgId）。
     * 校验用户名和手机号唯一性；权限投影（abstract_user + USER 资源 + 成员关系）
     * 由 {@code UserWriteAppService} 同一事务维护。
     * </p>
     *
     * @param req 用户创建请求，包含用户名、姓名、手机号、邮箱、可选orgId等
     * @return 用户创建响应，包含用户ID和初始密码
     * @throws BizException 用户名已存在、手机号已存在等
     */
    @Override
    public UserCreateResp createUser(UserCreateReq req) {
        return userWriteAppService.createUser(req);
    }

    /**
     * 更新用户信息
     * <p>
     * 更新用户的姓名、手机号、邮箱、状态等信息。
     * 自身档案字段（name/phone/email）豁免保留；status 变更不豁免——自身 status=0
     * 对齐 /user/enable 硬禁、status=1 须持 USER:ENABLE（T-PERM-067 Q-002 收窄）。
     * 修改手机号时校验新手机号唯一性。
     * </p>
     *
     * @param req 用户更新请求，包含用户ID和新属性值
     * @throws BizException 用户不存在、手机号已存在等
     */
    @Override
    public void updateUser(UserUpdateReq req) {
        userWriteAppService.updateUser(req);
    }

    /**
     * 批量删除用户（高危身份目录操作）
     * <p>
     * 软删除多个用户，不允许删除自己。
     * 执行批量实例级权限校验 + 默认树边界二次校验。
     * 先记录每条 user-org 的 UNBIND 同步任务，再本地软删除，最后入队 DELETE 同步。
     * <p>
     * 契约依据：{@code docs/design/access-service-api-contract.md} §7.5
     *
     * @param req ID集合请求，包含待删除的用户ID列表
     * @throws BizException 不能删除自己、不在默认树可管范围、同步任务记录失败等
     */
    @Override
    public void deleteUser(IdsReq req) {
        userWriteAppService.deleteUser(req);
    }

    /**
     * 批量启用/禁用用户（启停一体，高危生命周期操作）
     * <p>
     * 根据请求中的 status 字段批量启用或禁用用户账号。
     * status=1 启用，status=0 禁用。
     * 执行批量实例级权限校验 + 默认树边界二次校验。
     * 不允许禁用操作者本人。
     * <p>
     * 契约依据：{@code docs/design/access-service-api-contract.md} §7.6
     *
     * @param req 用户状态变更请求，包含用户ID列表和目标状态
     * @throws BizException 状态参数无效、不能禁用自己、不在默认树范围、同步任务记录失败等
     */
    @Override
    public void updateStatus(UserUpdateStatusReq req) {
        userWriteAppService.updateStatus(req);
    }

    /**
     * 获取用户详情
     * <p>
     * 根据用户ID查询用户完整信息，包括关联的组织列表。
     * </p>
     *
     * @param id 用户ID
     * @return 用户详情响应
     * @throws BizException 用户不存在
     */
    @Override
    public UserResp getUser(Long id) {
        // v1.4 类型级 VIEW 门禁：前端隐藏不是安全边界
        permissionValidator.checkTypeLevel(ResourceTypeCode.USER, OperationCode.VIEW);

        Long tenantId = TenantContextHolder.getTenantId();

        // P1-2 修复：组织可见性裁剪。pageUsers 已按 OrgVisibilityQueryAppService 限制可见用户，
        // getUser 须复用同等范围校验，否则知道 ID 即可读列表不可见范围内的用户（越权读取）。
        // 决策：拒绝读取无组织关系的用户（正常不会有此类用户）。
        validateUsersInDefaultTreeScope(tenantId, Set.of(id));

        // 使用 DomainService 获取用户
        SysUser user = userDomainService.selectValidById(tenantId, id);
        if (user == null) {
            throw new BizException(AccessErrorCode.ADMIN_USER_NOT_FOUND.getCode(), AccessErrorCode.ADMIN_USER_NOT_FOUND.getMessage());
        }

        List<UserResp.OrgBrief> orgs = getUserOrgs(id);
        return new UserResp(
            user.getId(), user.getUsername(), user.getName(), user.getPhone(),
            user.getEmail(), user.getStatus(), orgs, user.getCreatedAt(), user.getUpdatedAt()
        );
    }

    /**
     * 分页查询用户列表（默认组织树身份目录视角）
     * <p>
     * 支持按用户名、姓名、手机号、邮箱、状态过滤。
     * 批量查询用户组织关联避免N+1问题。
     * 按创建时间倒序排列。
     * <p>
     * v1.4 契约对齐：
     * <ul>
     *   <li>语义收敛为"默认组织树身份目录查询"；组织成员列表和添加成员候选集需独立接口</li>
     *   <li>{@code orgId} 非空时必须属于默认组织树，否则抛 {@code BizException(ORG_NOT_IN_DEFAULT_TREE)}</li>
     *   <li>OrgBrief 填充 orgName/orgType（便于前端区分组织与岗位）</li>
     * </ul>
     *
     * @param req 分页查询请求，包含分页参数和过滤条件
     * @return 分页用户列表结果
     */
    @Override
    public PageResp<UserPageItemResp> pageUsers(UserPageReq req) {
        // v1.4 类型级 VIEW 门禁：前端隐藏不是安全边界
        permissionValidator.checkTypeLevel(ResourceTypeCode.USER, OperationCode.VIEW);

        Long tenantId = TenantContextHolder.getTenantId();

        int pageNum = req.getPageNum();
        int pageSize = req.getPageSize();
        int offset = PageUtil.offset(pageNum, pageSize);
        Set<Long> orgIds = null;
        if (req.orgId() != null) {
            // 契约 §7.1：orgId 必须属于默认组织树（本接口只服务身份目录视图）
            validateOrgInDefaultTree(tenantId, req.orgId());

            // EXT-3 修复：验证操作者对该 orgId 有 ORG:VIEW 权限
            Long operatorId = StpUtil.getLoginIdAsLong();
            Set<Long> visibleOrgIds = orgVisibilityQueryService.getOperatorVisibleDefaultTreeOrgIds(tenantId, operatorId);
            if (!visibleOrgIds.contains(req.orgId())) {
                throw new BizException(AccessErrorCode.ORG_NOT_FOUND.getCode(),
                    AccessErrorCode.ORG_NOT_FOUND.getMessage());
            }

            List<Long> subtreeIds = orgDomainService.getDescendantIdsIncludingSelf(tenantId, req.orgId());
            // 裁剪子树到操作者可见范围
            Set<Long> visibleSubtree = subtreeIds.stream()
                .filter(visibleOrgIds::contains)
                .collect(Collectors.toSet());
            if (visibleSubtree.isEmpty()) {
                return new PageResp<>(List.of(), 0, pageNum, pageSize, false);
            }
            orgIds = visibleSubtree;
        } else {
            // EXT-3 修复：orgId 为空时也按操作者可见默认树裁剪，不再返回全量
            Long operatorId = StpUtil.getLoginIdAsLong();
            Set<Long> visibleOrgIds = orgVisibilityQueryService.getOperatorVisibleDefaultTreeOrgIds(tenantId, operatorId);
            if (visibleOrgIds.isEmpty()) {
                return new PageResp<>(List.of(), 0, pageNum, pageSize, false);
            }
            orgIds = visibleOrgIds;
        }

        // XML 分页统一 offset/limit + count 双查询（MyBatis-Flex Page 参数在 XML 映射下不生效）
        long total = userMapper.countUsersByCondition(tenantId,
            req.username(), req.name(), req.phone(), req.email(), req.status(), orgIds);
        List<SysUser> records = total == 0 ? List.of()
            : userMapper.selectUsersByCondition(tenantId,
                req.username(), req.name(), req.phone(), req.email(), req.status(), orgIds,
                offset, pageSize);

        // 批量获取用户组织关联，避免 N+1
        Set<Long> userIds = records.stream()
            .map(SysUser::getId)
            .collect(Collectors.toSet());
        if (userIds.isEmpty()) {
            return new PageResp<>(List.of(), total, pageNum, pageSize,
                PageUtil.hasNext(offset, 0, total));
        }

        // 批量查询用户组织关系
        List<SysUserOrg> allUserOrgs = userOrgDomainService.findByUserIds(tenantId, List.copyOf(userIds));

        // 收集所有 orgId，批量查询 org 信息以填充 orgName/orgType
        Set<Long> allOrgIds = allUserOrgs.stream()
            .map(SysUserOrg::getOrgId)
            .collect(Collectors.toSet());
        Map<Long, SysOrg> orgMap = allOrgIds.isEmpty()
            ? Map.of()
            : orgDomainService.batchSelectValidByIdsMap(tenantId, allOrgIds);

        // 按 userId 分组
        Map<Long, List<SysUserOrg>> userOrgMap = allUserOrgs.stream()
            .collect(Collectors.groupingBy(SysUserOrg::getUserId));

        List<UserPageItemResp> items = records.stream()
            .map(u -> {
                List<SysUserOrg> userOrgs = userOrgMap.getOrDefault(u.getId(), List.of());
                List<UserPageItemResp.OrgBrief> orgs = userOrgs.stream()
                    .map(uo -> {
                        SysOrg org = orgMap.get(uo.getOrgId());
                        return new UserPageItemResp.OrgBrief(
                            uo.getOrgId(),
                            org != null ? org.getName() : null,
                            org != null ? OrgOperationCodeMapper.parseWireOrgType(org.getOrgType()) : null,
                            Boolean.TRUE.equals(uo.getIsPrimary())
                        );
                    })
                    .collect(Collectors.toList());
                return new UserPageItemResp(
                    u.getId(), u.getUsername(), u.getName(), u.getPhone(),
                    u.getEmail(), u.getStatus(), orgs, u.getCreatedAt()
                );
            })
            .collect(Collectors.toList());

        return new PageResp<>(items, total, pageNum, pageSize,
            PageUtil.hasNext(offset, items.size(), total));
    }

    /**
     * 重置用户密码（高危生命周期操作）
     * <p>
     * 管理员重置用户密码，需默认树边界二次校验。
     * 自身路径为自助改密通道（T-PERM-067 Q-002 收窄定案：豁免保留并显式定位）——
     * 持登录 token 即可重置自己的密码，无需权限位；旧密码验证另立任务加固。
     * 如果 newPassword 为空，系统自动生成随机密码。
     * 使用BCrypt哈希后更新，响应中返回生效的密码明文。
     * <p>
     * 契约依据：{@code docs/design/access-service-api-contract.md} §7.7
     *
     * @param userId      用户ID
     * @param newPassword 新密码（可为空，空时自动生成）
     * @return 重置密码响应，包含生效的密码
     * @throws BizException 用户不存在、不在默认树范围
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public ResetPasswordResp resetPassword(Long userId, String newPassword) {
        Long currentUserId = StpUtil.getLoginIdAsLong();

        // 自助改密通道：自身路径免 RESET_PASSWORD 门禁与默认树边界（T-PERM-067 定位保留）；
        // 非自身为管理员重置，须持 USER:RESET_PASSWORD 实例级操作位
        if (!userId.equals(currentUserId)) {
            permissionValidator.checkInstanceLevel(
                ResourceTypeCode.USER,
                String.valueOf(userId),
                OperationCode.RESET_PASSWORD
            );

            // 默认树边界二次校验（非自我修改时）
            Long tenantId = TenantContextHolder.getTenantId();
            validateUsersInDefaultTreeScope(tenantId, Set.of(userId));

            SysUser actor = userDomainService.selectValidById(tenantId, currentUserId);
            if (actor != null && Boolean.TRUE.equals(actor.getForceResetPwd())) {
                throw new BizException(AccessErrorCode.PASSWORD_RESET_REQUIRED.getCode(),
                    AccessErrorCode.PASSWORD_RESET_REQUIRED.getMessage());
            }
        }

        Long tenantId = TenantContextHolder.getTenantId();

        // 门禁完成后先非等待取锁，避免在行锁队列中等待后再次重置。
        passwordResetLocks.lockTenantUser(tenantId, userId);
        SysUser user = userDomainService.lockValidById(tenantId, userId);
        if (user == null) {
            throw new BizException(AccessErrorCode.ADMIN_USER_NOT_FOUND.getCode(), AccessErrorCode.ADMIN_USER_NOT_FOUND.getMessage());
        }

        // 如果未指定新密码，自动生成随机密码
        String effectivePassword = (newPassword != null && !newPassword.isBlank())
            ? newPassword
            : generateRandomPassword();

        // 先字节后哈希（T-PERM-110）：字符规则通过的全角密码 UTF-8 可超 BCrypt 72 字节
        // 参与上限、尾部差异被静默忽略——超限明确拒绝（10013），不与强度不足（10010）混码
        if (CredentialPasswords.exceedsBcryptByteLimit(effectivePassword)) {
            throw new BizException(AccessErrorCode.PASSWORD_TOO_LONG.getCode(),
                AccessErrorCode.PASSWORD_TOO_LONG.getMessage());
        }

        if (!CredentialPasswords.isValid(effectivePassword)) {
            throw new BizException(AccessErrorCode.PASSWORD_TOO_WEAK.getCode(),
                AccessErrorCode.PASSWORD_TOO_WEAK.getMessage());
        }

        if (userId.equals(currentUserId) && Boolean.TRUE.equals(user.getForceResetPwd())
            && user.getPassword() != null && BCrypt.checkpw(effectivePassword, user.getPassword())) {
            throw new BizException(AccessErrorCode.PASSWORD_UNCHANGED.getCode(),
                AccessErrorCode.PASSWORD_UNCHANGED.getMessage());
        }

        user.setPassword(BCrypt.hashpw(effectivePassword));
        // 凭据代次随密码一起更新（T-ACCESS-167）：行锁内读到当前值后 +1，与会话轮换同事务
        long credentialVersion = Objects.requireNonNull(user.getCredentialVersion(), "credentialVersion") + 1;
        // DDL force_reset_pwd 语义（T-ADMIN-022）：非自身重置（密码经管理员之手）置 true——
        // 「管理员重置后须改密」，前端强制改密阻断据此闭环（T-FE-046：登录后路由守卫阻断至
        // 改密页，登录页 warning 口径已退役）；自身自助改密置 false——用户亲手完成改密（密码
        // 经响应当即已知），与归档设计「修改个人密码成功后置 false」口径回归
        // （T-PERM-067 外评 claude P3 处置：此前一律置 true 且全仓无清除通道，自助改密后
        // 「初始密码」提示永久失真）
        // 2026-10-06 逐任务评审 P1-3（对称面）：本入口只拥有凭据三列——patch 写不整实体
        // 回写；selectValidById 非锁读，整实体回写会把交错并发的档案更新
        // （name/phone/email/status）静默回滚
        SysUser patch = com.mybatisflex.core.util.UpdateEntity.of(SysUser.class);
        patch.setId(user.getId());
        patch.setPassword(user.getPassword());
        patch.setForceResetPwd(!userId.equals(currentUserId));
        patch.setCredentialVersion(credentialVersion);
        patch.setUpdatedAt(LocalDateTime.now());
        userMapper.update(patch);
        // 统一登出目标用户全部旧会话（自助改密、强制改密、管理员重置同口径，方案 A）
        sessionCredentials.rotate(userId, credentialVersion);
        log.info("IAM_AUDIT tenantId={} operatorId={} action={} targetId={} self={}",
            tenantId, currentUserId, "USER_PASSWORD_RESET", userId, userId.equals(currentUserId));

        return new ResetPasswordResp(effectivePassword);
    }

    /**
     * 获取用户关联的组织列表
     * <p>
     * 查询用户关联的所有组织，标记主组织。
     * </p>
     *
     * @param userId 用户ID
     * @return 组织简要信息列表
     */
    private List<UserResp.OrgBrief> getUserOrgs(Long userId) {
        Long tenantId = TenantContextHolder.getTenantId();
        return userOrgDomainService.findByUserId(tenantId, userId).stream()
            .map(uo -> new UserResp.OrgBrief(uo.getOrgId(), null, null, Boolean.TRUE.equals(uo.getIsPrimary())))
            .collect(Collectors.toList());
    }

    /**
     * 生成随机强密码
     * <p>
     * 生成12位密码，包含大小写字母、数字和特殊字符。
     * 使用SecureRandom确保密码学安全。
     * </p>
     *
     * @return 随机密码字符串
     */
    private String generateRandomPassword() {
        return CredentialPasswords.generate();
    }

    // ==================== 候选用户查询（§7.2） ====================

    /**
     * 查询候选用户（添加组织/岗位成员时使用）。
     * <p>
     * 候选范围 = 默认组织树中操作者可见 ∩ 排除目标组织已有成员。
     * 门禁：与 {@code user-org/assign} 共用既有成员动作码解析——普通组织
     * {@code MANAGE_MEMBER}、岗位 {@code ASSIGN_POSITION_USER}（经
     * {@link OrgOperationCodeMapper#resolveForUserOrg} 按目标 orgType 解析，T-ORG-003；
     * 先验证目标组织存在，再按类型判权，与 setPrimaryOrg 同序）。
     * <p>
     * 契约依据：{@code docs/design/access-service-api-contract.md} §7.2
     *
     * @param req 候选用户查询请求（含 targetOrgId）
     * @return 分页候选用户列表
     */
    @Override
    public PageResp<MemberCandidateItemResp> memberCandidates(MemberCandidatesReq req) {
        Long tenantId = TenantContextHolder.getTenantId();

        // 先校验目标组织存在，再按目标类型解析成员动作码判权（T-ORG-003：
        // 旧实现固定 ORG:UPDATE——仅持成员动作权的有限管理员选不出人，与
        // user-org/assign 的按类型门禁分叉；先例 setPrimaryOrg 同序）
        SysOrg targetOrg = orgDomainService.selectValidById(tenantId, req.targetOrgId());
        if (targetOrg == null) {
            throw new BizException(AccessErrorCode.ORG_NOT_FOUND.getCode(),
                AccessErrorCode.ORG_NOT_FOUND.getMessage());
        }
        permissionValidator.checkInstanceLevel(
            ResourceTypeCode.ORG,
            String.valueOf(req.targetOrgId()),
            OrgOperationCodeMapper.resolveForUserOrg(targetOrg.getOrgType(), OperationCode.UPDATE)
        );

        // 1. 确定默认组织树中操作者可见的组织范围（P1-D 修复：按 ORG:VIEW 裁剪）
        Long operatorId = StpUtil.getLoginIdAsLong();
        Set<Long> visibleOrgIds = orgVisibilityQueryService.getOperatorVisibleDefaultTreeOrgIds(tenantId, operatorId);
        if (visibleOrgIds.isEmpty()) {
            return emptyMemberCandidates(req);
        }

        // 2. 收集默认树可见范围内的用户 ID
        Set<Long> defaultTreeOrgIdSet = visibleOrgIds;
        List<SysUserOrg> defaultTreeUserOrgs = userOrgDomainService.findByOrgIds(
            tenantId, List.copyOf(defaultTreeOrgIdSet));
        Set<Long> candidateUserIds = defaultTreeUserOrgs.stream()
            .map(SysUserOrg::getUserId)
            .collect(Collectors.toSet());
        if (candidateUserIds.isEmpty()) {
            return emptyMemberCandidates(req);
        }

        // 3. 排除目标组织已有成员
        List<SysUserOrg> targetOrgUserOrgs = userOrgDomainService.findByOrgIds(
            tenantId, List.of(req.targetOrgId()));
        Set<Long> existingMemberIds = targetOrgUserOrgs.stream()
            .map(SysUserOrg::getUserId)
            .collect(Collectors.toSet());
        candidateUserIds.removeAll(existingMemberIds);
        if (candidateUserIds.isEmpty()) {
            return emptyMemberCandidates(req);
        }

        // 4. 分页查询候选用户
        int pageNum = req.getPageNum();
        int pageSize = req.getPageSize();
        int offset = PageUtil.offset(pageNum, pageSize);
        long total = userMapper.countUsersByIdsAndKeyword(
            tenantId, List.copyOf(candidateUserIds), req.keyword());
        List<SysUser> result = total == 0 ? List.of()
            : userMapper.selectUsersByIdsAndKeyword(tenantId, List.copyOf(candidateUserIds),
                req.keyword(), offset, pageSize);

        // 5. 批量获取用户的主组织名（默认树主归属）
        Set<Long> resultUserIds = result.stream()
            .map(SysUser::getId)
            .collect(Collectors.toSet());
        if (resultUserIds.isEmpty()) {
            return emptyMemberCandidates(req);
        }

        // 查用户主组织关系
        List<SysUserOrg> primaryOrgs = userOrgDomainService.findByUserIds(tenantId, List.copyOf(resultUserIds));
        // 过滤主组织 & 在默认树范围内
        Map<Long, Long> userPrimaryOrgIdMap = primaryOrgs.stream()
            .filter(uo -> Boolean.TRUE.equals(uo.getIsPrimary()) && defaultTreeOrgIdSet.contains(uo.getOrgId()))
            .collect(Collectors.toMap(SysUserOrg::getUserId, SysUserOrg::getOrgId, (a, b) -> a));
        // 批量查组织名
        Map<Long, SysOrg> primaryOrgMap = userPrimaryOrgIdMap.isEmpty()
            ? Map.of()
            : orgDomainService.batchSelectValidByIdsMap(tenantId, new java.util.HashSet<>(userPrimaryOrgIdMap.values()));

        List<MemberCandidateItemResp> items = result.stream()
            .map(u -> {
                Long primaryOrgId = userPrimaryOrgIdMap.get(u.getId());
                SysOrg primaryOrg = primaryOrgId != null ? primaryOrgMap.get(primaryOrgId) : null;
                return new MemberCandidateItemResp(
                    u.getId(),
                    u.getUsername(),
                    u.getName(),
                    null, // avatar 暂不填充
                    primaryOrg != null ? primaryOrg.getName() : null,
                    false // 服务端已过滤，固定 false
                );
            })
            .collect(Collectors.toList());

        return new PageResp<>(items, total, pageNum, pageSize,
            PageUtil.hasNext(offset, items.size(), total));
    }

    private PageResp<MemberCandidateItemResp> emptyMemberCandidates(MemberCandidatesReq req) {
        return new PageResp<>(List.of(), 0, req.getPageNum(), req.getPageSize(), false);
    }

    // ==================== 辅助方法 ====================

    /**
     * 校验组织是否属于默认组织树。不属于时抛 {@code BizException(ORG_NOT_IN_DEFAULT_TREE)}。
     * <p>
     * 默认树范围解析走领域共享入口（claude 外评 P3 类推收敛——与 UserWriteAppServiceImpl
     * 的逐字副本同源，Q-025 同款收敛；无默认配置/根失联时共享入口返回空列表，
     * 统一折算 ORG_NOT_IN_DEFAULT_TREE，与旧实现的空配置分支等价）。
     */
    private void validateOrgInDefaultTree(Long tenantId, Long orgId) {
        List<Long> subtreeIds = orgTreeConfigDomainService.resolveDefaultTreeOrgIds(tenantId);
        if (!subtreeIds.contains(orgId)) {
            throw new BizException(AccessErrorCode.ORG_NOT_IN_DEFAULT_TREE.getCode(),
                AccessErrorCode.ORG_NOT_IN_DEFAULT_TREE.getMessage());
        }
    }

    /**
     * 从 SysOrg.orgType 推导权限中心角色类型码（ORG / POSITION）。
     * 与跨域查询服务（UserRoleQueryAppServiceImpl）的组织/岗位角色类型映射同语义。
     */
    private String resolveOrgRoleTypeCode(SysOrg org) {
        if (org == null) return "ORG";
        String orgType = org.getOrgType();
        if (OrgOperationCodeMapper.isPositionOrgType(orgType)) return "POSITION";
        return "ORG";
    }

    /**
     * 默认树边界 + 操作者可见范围二次校验（EXT-4 修复）。
     * <p>
     * 验证每个目标用户在操作者 ORG:VIEW 可见的默认树组织范围内有至少一个归属关系。
     * 若任一用户不在操作者可见范围内，整批操作拒绝。
     * <p>
     * 契约依据：{@code docs/design/access-service-api-contract.md} §4 门禁规范
     *
     * @param tenantId   租户 ID
     * @param userIds    目标用户 ID 集合
     * @throws BizException 任一用户不在操作者可见范围
     */
    private void validateUsersInDefaultTreeScope(Long tenantId, Set<Long> userIds) {
        List<SysOrgTreeConfig> defaultConfigs = orgTreeConfigDomainService.findDefaultConfigs(tenantId);
        if (defaultConfigs.isEmpty()) {
            // 无默认树配置，无法验证，放行（由门禁层兜底）
            return;
        }

        // EXT-4 修复：使用操作者可见范围替代全量默认树后代
        Long operatorId = StpUtil.getLoginIdAsLong();
        Set<Long> visibleOrgIds = orgVisibilityQueryService.getOperatorVisibleDefaultTreeOrgIds(tenantId, operatorId);
        if (visibleOrgIds.isEmpty()) {
            throw new BizException(AccessErrorCode.USER_NOT_IN_OPERATOR_VISIBLE_SCOPE.getCode(),
                AccessErrorCode.USER_NOT_IN_OPERATOR_VISIBLE_SCOPE.getMessage());
        }

        // 查操作者可见范围内的用户组织关系
        List<SysUserOrg> visibleUserOrgs = userOrgDomainService.findByOrgIds(
            tenantId, List.copyOf(visibleOrgIds));
        Set<Long> usersInVisibleScope = visibleUserOrgs.stream()
            .map(SysUserOrg::getUserId)
            .collect(Collectors.toSet());

        // 任一目标用户不在操作者可见范围内则拒绝
        for (Long userId : userIds) {
            if (!usersInVisibleScope.contains(userId)) {
                throw new BizException(AccessErrorCode.USER_NOT_IN_OPERATOR_VISIBLE_SCOPE.getCode(),
                    AccessErrorCode.USER_NOT_IN_OPERATOR_VISIBLE_SCOPE.getMessage());
            }
        }
    }
}
