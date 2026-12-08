package cn.ac.fage.accessmesh.access.org.service.impl;

import cn.ac.fage.accessmesh.access.infrastructure.dto.IdsReq;
import cn.ac.fage.accessmesh.access.org.dto.req.OrgTreeConfigCreateReq;
import cn.ac.fage.accessmesh.access.org.dto.req.OrgTreeConfigUpdateReq;
import cn.ac.fage.accessmesh.common.model.PageReq;
import cn.ac.fage.accessmesh.access.org.dto.resp.OrgTreeConfigResp;
import cn.ac.fage.accessmesh.access.org.entity.SysOrg;
import cn.ac.fage.accessmesh.access.org.entity.SysOrgTreeConfig;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.org.mapper.SysOrgTreeConfigMapper;
import cn.ac.fage.accessmesh.access.engine.constant.OperationCode;
import cn.ac.fage.accessmesh.access.engine.AdminPermissionValidator;
import cn.ac.fage.accessmesh.access.type.enums.ResourceTypeCode;
import cn.ac.fage.accessmesh.access.org.service.OrgTreeConfigAppService;
import cn.ac.fage.accessmesh.access.org.service.domain.OrgDomainService;
import cn.ac.fage.accessmesh.access.org.service.domain.OrgTreeConfigDomainService;
import cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport;
import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.ac.fage.accessmesh.access.infrastructure.TenantContextHolder;
import cn.ac.fage.accessmesh.access.infrastructure.PermissionChange;
import cn.ac.fage.accessmesh.access.infrastructure.PermissionChangeContext;
import cn.ac.fage.accessmesh.access.infrastructure.util.PageUtil;
import cn.ac.fage.accessmesh.perm.common.dto.resp.PageResp;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;


/**
 * 组织树配置管理服务实现类
 * <p>
 * 提供组织树配置的CRUD操作、设置默认配置等功能。
 * 组织树配置用于定义不同场景下组织树的展示规则，如过滤条件、排序方式等。
 * 可配置多个组织树方案，在不同业务场景使用不同的组织树配置。
 * 系统只有一个默认配置，设置新默认时会自动清除旧默认。
 * 设计约束：默认配置不是展示偏好，而是身份目录语义（详见 @see）。
 * @see docs/design/default-org-tree-user-lifecycle.md
 * </p>
 */
@Service
public class OrgTreeConfigAppServiceImpl implements OrgTreeConfigAppService {

    private static final String POSITION_TREE_TYPE = "POSITION";

    private final SysOrgTreeConfigMapper orgTreeConfigMapper;
    private final AdminPermissionValidator permissionValidator;
    private final OrgTreeConfigDomainService orgTreeConfigDomainService;
    private final OrgDomainService orgDomainService;
    private final TreeWriteLockSupport treeWriteLockSupport;

    /**
     * 构造函数注入依赖
     *
     * @param orgTreeConfigMapper 组织树配置数据访问Mapper
     * @param permissionValidator 权限校验器，校验配置操作权限
     * @param orgTreeConfigDomainService 组织树配置领域服务（默认树身份目录守卫，T-ORG-002）
     * @param orgDomainService 组织领域服务（树根存在性与子树解析）
     * @param treeWriteLockSupport 树写锁（守卫读取与组织结构写串行）
     */
    public OrgTreeConfigAppServiceImpl(SysOrgTreeConfigMapper orgTreeConfigMapper,
                                       AdminPermissionValidator permissionValidator,
                                       OrgTreeConfigDomainService orgTreeConfigDomainService,
                                       OrgDomainService orgDomainService,
                                       TreeWriteLockSupport treeWriteLockSupport) {
        this.orgTreeConfigMapper = orgTreeConfigMapper;
        this.permissionValidator = permissionValidator;
        this.orgTreeConfigDomainService = orgTreeConfigDomainService;
        this.orgDomainService = orgDomainService;
        this.treeWriteLockSupport = treeWriteLockSupport;
    }

    /**
     * 创建组织树配置
     * <p>
     * 创建新的组织树配置方案，定义组织树的展示规则。
     * 新建配置恒为非默认（T-ORG-004）；默认标记只能经 set-default 切换，受默认树归属守卫约束。
     * 执行类型级权限校验(CREATE)。
     * </p>
     *
     * @param config 组织树配置实体，包含配置名称、规则定义等
     * @return 创建成功的配置ID
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @PermissionChange
    public Long createOrgTreeConfig(OrgTreeConfigCreateReq req) {
        PermissionChangeContext.markVisibility(TenantContextHolder.getTenantId());
        Long tenantId = TenantContextHolder.getTenantId();

        permissionValidator.checkTypeLevel(ResourceTypeCode.ADMIN_ORG_TREE_CONFIG, OperationCode.CREATE);

        treeWriteLockSupport.lockTreeWrites(tenantId, TreeWriteLockSupport.TreeLockTarget.SYS_ORG);
        orgTreeConfigDomainService.guardNonOverlappingRoot(tenantId, req.orgId(), null);

        SysOrgTreeConfig config = new SysOrgTreeConfig();
        config.setTenantId(tenantId);
        config.setRootOrgId(req.orgId());
        config.setTreeName(req.treeName());
        config.setTreeType(req.treeType());
        config.setIsDefault(false);
        config.setSingleAssoc(resolveSingleAssoc(req.treeType(), req.singleAssoc(), true));
        config.setCreatedAt(LocalDateTime.now());
        config.setUpdatedAt(LocalDateTime.now());
        config.setDeleteFlag(0L);
        orgTreeConfigMapper.insert(config);
        return config.getId();
    }

    /**
     * 更新组织树配置
     * <p>
     * 更新组织树配置的名称、规则定义等属性。
     * 执行实例级权限校验(UPDATE)。
     * 本入口不改默认标记——默认切换只能经 set-default（默认树归属守卫约束）。
     * 改根：默认配置先过身份目录归属损失判定，再与非默认配置同走成员归属快照守卫——被移出树的
     * 组织范围（旧根子树 − 新根子树）内存在成员关系则拒绝（T-ACCESS-170）。
     * </p>
     *
     * @param config 组织树配置实体，包含配置ID和新属性值
     * @throws BizException 组织树配置不存在
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @PermissionChange
    public void updateOrgTreeConfig(OrgTreeConfigUpdateReq req) {
        PermissionChangeContext.markVisibility(TenantContextHolder.getTenantId());
        Long tenantId = TenantContextHolder.getTenantId();

        // 权限检查 — ORG_TREE_CONFIG 实例级 UPDATE
        permissionValidator.checkInstanceLevel(ResourceTypeCode.ADMIN_ORG_TREE_CONFIG, req.id().toString(), OperationCode.UPDATE);

        // 默认配置的 rootOrgId 变更 = 默认身份目录范围变化（T-ORG-002，拍板最小面守卫）：
        // 挂 SYS_ORG 树锁后按共享守卫判定——任一用户将失去默认树最后归属则拒绝；
        // 安全扩围（新根子树 ⊇ 旧根子树，如根改到自己的祖先）不损失任何归属，放行。
        // 权威读取整体入锁（外评 R3，2026-09-22）：原「锁前读取 + 锁内同语句重读」的第二次
        // 调用会命中 MyBatis 会话级一级缓存（同事务同语句同参数直接返回锁前实例，不访问库），
        // 并发 setDefault/软删后的最新状态在锁内不可见；本表全部写者（update/setDefault/delete）
        // 均持本锁，锁内首次读取即权威值。无 orgId 的纯字段更新同锁：update(existing) 全列回写
        // 若与并发 setDefault 交错会把旧 isDefault 覆盖回去（丢失默认标记），同锁彻底闭合。
        // tenant 1 固定图根业务键漂移由 bootstrap 重启检测兜底（与菜单根 code 漂移同口径），
        // 写入口不重复挡
        treeWriteLockSupport.lockTreeWrites(tenantId, TreeWriteLockSupport.TreeLockTarget.SYS_ORG);
        SysOrgTreeConfig existing = orgTreeConfigMapper.selectByIdSafe(tenantId, req.id());
        if (existing == null) {
            throw new BizException(AccessErrorCode.ORG_TREE_CONFIG_NOT_FOUND.getCode(), AccessErrorCode.ORG_TREE_CONFIG_NOT_FOUND.getMessage());
        }
        if (req.orgId() != null && !req.orgId().equals(existing.getRootOrgId())) {
            orgTreeConfigDomainService.guardNonOverlappingRoot(tenantId, req.orgId(), req.id());
            boolean isDefault = Boolean.TRUE.equals(existing.getIsDefault());
            Set<Long> newTreeOrgIds = new HashSet<>(
                orgDomainService.getDescendantIdsIncludingSelf(tenantId, req.orgId()));
            if (isDefault) {
                guardDefaultTreeRescope(tenantId, req.orgId(), newTreeOrgIds, "修改默认组织树根", false);
            }
            // 快照守卫，默认树与非默认树同款：默认树多关联收窄时，同时挂在保留范围与移出范围的用户
            // 不失去归属，损失判定放行，但移出范围上的关系行会留下指向默认树的快照
            Long previousRootOrgId = existing.getRootOrgId();
            guardNoMembersLeavingTree(tenantId,
                previousRootOrgId == null ? List.of() : List.of(previousRootOrgId), newTreeOrgIds,
                isDefault ? "修改默认组织树根" : "修改组织树根",
                isDefault ? "将移出默认组织树的组织下" : "将移出组织树的组织下");
        }

        String treeType = req.treeType() != null ? req.treeType() : existing.getTreeType();
        Boolean resolvedSingleAssoc = null;
        if (req.singleAssoc() != null || req.treeType() != null) {
            boolean defaultSingleAssoc = existing.getSingleAssoc() == null ? true : existing.getSingleAssoc();
            resolvedSingleAssoc = resolveSingleAssoc(treeType, req.singleAssoc(), defaultSingleAssoc);
        }
        // 单关联收紧守卫（与 assign 的 guardSingleAssoc 同持 SYS_ORG 锁、同口径排除岗位）：
        // single_assoc 由 false 收紧为 true 时，若该树已有用户归属多个非岗位组织则拒绝，防落成存量违例
        if (Boolean.TRUE.equals(resolvedSingleAssoc) && !Boolean.TRUE.equals(existing.getSingleAssoc())) {
            Set<Long> violatingUserIds = orgTreeConfigDomainService.findUsersViolatingSingleAssoc(
                tenantId, existing.getId());
            if (!violatingUserIds.isEmpty()) {
                throw new BizException(AccessErrorCode.ORG_SINGLE_ASSOC_VIOLATION.getCode(),
                    "启用单关联失败：当前组织树下存在 " + violatingUserIds.size()
                        + " 名用户已归属多个组织，请先调整成员归属后再启用单关联");
            }
        }
        if (req.orgId() != null) existing.setRootOrgId(req.orgId());
        if (req.treeName() != null) existing.setTreeName(req.treeName());
        if (req.treeType() != null) existing.setTreeType(req.treeType());
        if (resolvedSingleAssoc != null) existing.setSingleAssoc(resolvedSingleAssoc);
        existing.setUpdatedAt(LocalDateTime.now());
        orgTreeConfigMapper.update(existing);
    }

    /**
     * 批量删除组织树配置
     * <p>
     * 执行批量实例级权限校验后软删除配置方案。
     * 使用单条批量SQL提高性能。默认配置行无条件拒绝；非默认配置树下存在成员关系同样拒绝
     * （成员归属快照守卫，T-ACCESS-170）。
     * </p>
     *
     * @param req ID集合请求，包含待删除的配置ID列表
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @PermissionChange
    public void deleteOrgTreeConfigs(IdsReq req) {
        PermissionChangeContext.markVisibility(TenantContextHolder.getTenantId());
        if (req.ids() == null || req.ids().isEmpty()) {
            return;
        }
        // 权限检查 — ORG_TREE_CONFIG 批量实例级 DELETE
        List<String> resourceCodes = req.ids().stream().map(String::valueOf).toList();
        permissionValidator.checkBatchInstanceLevel(ResourceTypeCode.ADMIN_ORG_TREE_CONFIG, resourceCodes, OperationCode.DELETE);

        // 默认配置行删除拒绝（T-ORG-002，拍板最小面）：默认树是身份目录的结构性存在，
        // 删行后租户无默认树（用户列表恒空），tenant 1 固定图重启失败；调整默认树走
        // set-default/更新入口（受归属守卫约束）。无默认配置的租户删任何行放行。
        // 守卫读取挂 SYS_ORG 树锁（评审 P3-1：与并发 set-default 串行，防「守卫读到旧
        // 默认后并发切换、本次误删新默认行」窗口）
        treeWriteLockSupport.lockTreeWrites(TenantContextHolder.getTenantId(),
            TreeWriteLockSupport.TreeLockTarget.SYS_ORG);
        List<SysOrgTreeConfig> defaultConfigs =
            orgTreeConfigDomainService.findDefaultConfigs(TenantContextHolder.getTenantId());
        for (SysOrgTreeConfig defaultConfig : defaultConfigs) {
            if (req.ids().contains(defaultConfig.getId())) {
                throw new BizException(AccessErrorCode.ORG_TREE_CONFIG_DEFAULT_PROTECTED.getCode(),
                    "默认组织树配置不允许删除（身份目录结构性存在），请先切换默认: configId=" + defaultConfig.getId());
            }
        }

        // 成员归属快照守卫（T-ACCESS-170）：默认行已在上方拒绝，此处只命中非默认配置——
        // 树下留有关系行时删除配置，会使这些关系行指向已删除的树，组织游离后的归属快照失配
        List<Long> leavingTreeRoots = orgTreeConfigMapper.selectAllValid(TenantContextHolder.getTenantId()).stream()
            .filter(config -> req.ids().contains(config.getId()) && config.getRootOrgId() != null)
            .map(SysOrgTreeConfig::getRootOrgId)
            .toList();
        guardNoMembersLeavingTree(TenantContextHolder.getTenantId(), leavingTreeRoots, Set.of(),
            "删除组织树配置", "组织树下");

        // 性能优化：使用批量软删除替代循环更新
        LocalDateTime now = LocalDateTime.now();
        orgTreeConfigMapper.softDeleteBatch(TenantContextHolder.getTenantId(), req.ids(), now);
    }

    /**
     * 设置默认组织树配置
     * <p>
     * 将指定配置设置为默认的组织树展示方案。
     * 系统将使用默认配置作为身份目录树（见类 @see）。
     * 执行实例级权限校验(TOGGLE)。
     * 设置新默认时会自动清除其他配置的默认标记。
     * 身份目录守卫（T-ORG-002，拍板最小面 + 评审拍板 A 收紧）：旧默认树上存在任一
     * 用户归属时拒绝切换——按拍板字面「存在归属即拒」（扩围树同样拒绝，宁严勿松；
     * 对齐 default-org-tree-user-lifecycle §7「已存在用户时切换默认树属高危迁移动作，
     * 不应作为普通配置开关」）；空租户（旧默认树无用户归属）可切换。
     * </p>
     *
     * @param id 配置ID
     * @throws BizException 组织树配置不存在
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @PermissionChange
    public void setDefault(Long id) {
        PermissionChangeContext.markVisibility(TenantContextHolder.getTenantId());
        Long tenantId = TenantContextHolder.getTenantId();
        // 权限检查 — ORG_TREE_CONFIG 实例级 UPDATE
        permissionValidator.checkInstanceLevel(ResourceTypeCode.ADMIN_ORG_TREE_CONFIG, id.toString(), OperationCode.TOGGLE);

        // 挂 SYS_ORG 树锁（守卫读取默认树结构与成员归属，与组织结构写串行）后首次权威读取
        // 配置（外评 R3，2026-09-22：原「锁前读 + 锁内同语句重读」第二次调用命中 MyBatis
        // 会话级一级缓存返回锁前旧实例——并发 update 改根/软删后仍按旧值判定；本表全部
        // 写者均持本锁，锁内首读即权威值；锁前读删除后 NOT_FOUND 判定也随之入锁）
        treeWriteLockSupport.lockTreeWrites(tenantId, TreeWriteLockSupport.TreeLockTarget.SYS_ORG);
        SysOrgTreeConfig config = orgTreeConfigMapper.selectByIdSafe(tenantId, id);
        if (config == null) {
            throw new BizException(AccessErrorCode.ORG_TREE_CONFIG_NOT_FOUND.getCode(),
                AccessErrorCode.ORG_TREE_CONFIG_NOT_FOUND.getMessage());
        }
        guardDefaultTreeRescope(tenantId, config.getRootOrgId(), Set.of(), "切换默认组织树", true);
        clearDefault();
        config.setIsDefault(true);
        config.setUpdatedAt(LocalDateTime.now());
        orgTreeConfigMapper.update(config);
    }

    /**
     * 获取组织树配置详情
     * <p>
     * 根据配置ID查询组织树配置的完整信息。
     * </p>
     *
     * @param id 配置ID
     * @return 组织树配置详情信息
     */
    @Override
    public OrgTreeConfigResp getOrgTreeConfig(Long id) {
        SysOrgTreeConfig config = orgTreeConfigMapper.selectByIdSafe(TenantContextHolder.getTenantId(), id);
        return OrgTreeConfigResp.from(config);
    }

    /**
     * 分页查询组织树配置列表
     * <p>
     * 查询系统中所有的组织树配置方案，支持分页。
     * 按创建时间倒序排列。
     * </p>
     *
     * @param pageReq 分页查询请求
     * @return 分页组织树配置列表结果
     */
    @Override
    public PageResp<OrgTreeConfigResp> pageOrgTreeConfigs(PageReq pageReq) {
        // 兜底访问器（null → 1/20）：本方法曾用 canonical accessor 裸拆箱，分页参数缺省
        // 提交即 NPE→500（2026-10-06 逐任务评审修——全仓唯一裸拆箱点，对齐其他分页入口先例）
        int pageNum = pageReq.getPageNum();
        int pageSize = pageReq.getPageSize();
        int offset = PageUtil.offset(pageNum, pageSize);
        // XML 分页统一 offset/limit + count 双查询（MyBatis-Flex Page 参数在 XML 映射下不生效）
        long total = orgTreeConfigMapper.countAllByTenant(TenantContextHolder.getTenantId());
        List<OrgTreeConfigResp> items = total == 0 ? List.of()
            : orgTreeConfigMapper.selectAllByTenant(TenantContextHolder.getTenantId(),
                offset, pageSize).stream()
                .map(OrgTreeConfigResp::from)
                .toList();
        return new PageResp<>(items, total, pageNum, pageSize,
            PageUtil.hasNext(offset, items.size(), total));
    }

    private boolean resolveSingleAssoc(String treeType, Boolean requestedValue, boolean defaultValue) {
        if (treeType != null && POSITION_TREE_TYPE.equalsIgnoreCase(treeType)) {
            return false;
        }
        return requestedValue != null ? requestedValue : defaultValue;
    }

    /**
     * 默认身份目录范围变更守卫（切默认/改默认配置根共用；调用方须已持 SYS_ORG 树锁）。
     * <p>
     * 新根必须有效存在；strict=true（切默认，评审拍板 A 收紧）按拍板字面「旧默认树
     * 存在任一用户归属即拒」——借共享守卫以空保留集判定存在性（findUsersLosingDefaultHome
     * (old, ∅) 非空 ⇔ 旧树内存在归属用户），扩围树同样拒绝；strict=false（改默认配置根）
     * 为损失判定——范围收窄将使任一用户失去默认树最后归属则整体拒绝（共享守卫
     * {@link OrgTreeConfigDomainService#findUsersLosingDefaultHome}，与组织删除/成员移除
     * 同语义）；无旧默认配置或根未变化时放行（含改根场景的安全扩围：新子树 ⊇ 旧子树）。
     * 改默认配置根通过本判定后，仍须过成员归属快照守卫 {@link #guardNoMembersLeavingTree}。
     * </p>
     *
     * @param newTreeOrgIds 改根后的默认树组织 ID 集合（新根子树）；切默认传空集
     */
    private void guardDefaultTreeRescope(Long tenantId, Long newRootOrgId, Set<Long> newTreeOrgIds,
                                         String action, boolean strict) {
        SysOrg newRoot = orgDomainService.selectValidById(tenantId, newRootOrgId);
        if (newRoot == null) {
            throw new BizException(AccessErrorCode.ORG_NOT_FOUND.getCode(),
                "目标根组织不存在: orgId=" + newRootOrgId);
        }
        List<SysOrgTreeConfig> oldDefaults = orgTreeConfigDomainService.findDefaultConfigs(tenantId);
        if (oldDefaults.isEmpty() || oldDefaults.get(0).getRootOrgId() == null
            || oldDefaults.get(0).getRootOrgId().equals(newRootOrgId)) {
            return;
        }
        Set<Long> oldTreeOrgIds = new HashSet<>(orgDomainService.getDescendantIdsIncludingSelf(
            tenantId, oldDefaults.get(0).getRootOrgId()));
        Set<Long> losingUserIds = orgTreeConfigDomainService.findUsersLosingDefaultHome(
            tenantId, oldTreeOrgIds, newTreeOrgIds);
        if (!losingUserIds.isEmpty()) {
            throw new BizException(AccessErrorCode.ORG_TREE_CONFIG_DEFAULT_PROTECTED.getCode(),
                strict
                    ? action + "被拒绝：旧默认树存在 " + losingUserIds.size() + " 名用户归属，请先迁移成员后切换"
                    : action + "将使 " + losingUserIds.size() + " 名用户失去默认组织树身份目录归属，请先迁移成员");
        }
    }

    /**
     * 成员归属快照守卫（T-ACCESS-170；调用方须已持 SYS_ORG 树锁）。
     * <p>
     * sys_user_org.tree_config_id 是关系写入时的快照：组织移出树后，留在原处的关系行仍指向原树。
     * 改根收窄后被移出范围（旧根子树 − 新根子树）内留有关系行时，用户再被追加到该树新根下的组织
     * 会被单关联校验误拒；默认树的关系行还会被 user-org/assign 按快照当作仍在默认树内，主组织
     * 可被置到默认树之外的组织上；树配置删除后同一批组织另建新树时，旧关系行不计入新树，
     * 单关联被绕过。故被移出范围内存在任一成员关系即整体拒绝并提示受影响人数；安全扩围
     * （新根子树 ⊇ 旧根子树）移出范围为空，放行。默认树改根先经 {@link #guardDefaultTreeRescope}
     * 的归属损失判定，再进本守卫。
     * </p>
     */
    private void guardNoMembersLeavingTree(Long tenantId, Collection<Long> treeRootOrgIds,
                                           Set<Long> retainedOrgIds, String action, String leavingScope) {
        if (treeRootOrgIds.isEmpty()) {
            return;
        }
        Set<Long> memberUserIds = orgTreeConfigDomainService.findUsersInRemovedRange(
            tenantId, treeRootOrgIds, retainedOrgIds);
        if (!memberUserIds.isEmpty()) {
            throw new BizException(AccessErrorCode.ORG_TREE_MEMBERS_EXIST.getCode(),
                action + "被拒绝：" + leavingScope + "存在 " + memberUserIds.size()
                    + " 名用户归属，请先移除相关成员关系");
        }
    }

    /**
     * 清除默认配置标记
     * <p>
     * 使用单条SQL批量清除所有配置的默认标记，确保只有一个默认配置。
     * </p>
     */
    private void clearDefault() {
        orgTreeConfigMapper.clearAllDefaults(TenantContextHolder.getTenantId(), LocalDateTime.now());
    }
}
