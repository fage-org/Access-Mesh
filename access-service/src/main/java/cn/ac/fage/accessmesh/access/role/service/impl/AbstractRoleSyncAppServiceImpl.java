package cn.ac.fage.accessmesh.access.role.service.impl;

import cn.ac.fage.accessmesh.access.user.service.domain.TenantAdminContinuityDomainService;
import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.ac.fage.accessmesh.common.exception.SystemException;
import cn.ac.fage.accessmesh.perm.common.dto.resp.SyncResultResp;
import cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport;
import cn.ac.fage.accessmesh.perm.common.dto.req.SyncVersionRef;
import cn.ac.fage.accessmesh.access.sync.dto.AbstractRoleFullSyncReq;
import cn.ac.fage.accessmesh.access.sync.dto.AbstractRoleSyncItem;
import cn.ac.fage.accessmesh.access.sync.dto.AbstractRoleSyncReq;
import cn.ac.fage.accessmesh.access.role.entity.AbstractRole;
import cn.ac.fage.accessmesh.access.sync.metadata.SyncMetadata;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.infrastructure.PermissionChange;
import cn.ac.fage.accessmesh.access.infrastructure.PermissionChangeContext;
import cn.ac.fage.accessmesh.access.infrastructure.util.SqlBatches;
import cn.ac.fage.accessmesh.access.role.mapper.AbstractRoleMapper;
import cn.ac.fage.accessmesh.access.role.service.AbstractRoleSyncAppService;
import cn.ac.fage.accessmesh.access.projection.ProjectionCleanupDomainService;
import cn.ac.fage.accessmesh.access.type.enums.RoleType;
import cn.ac.fage.accessmesh.access.sync.guard.LocalProjectionGuard;
import cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService;
import cn.ac.fage.accessmesh.access.sync.metadata.SyncMetadataDomainService;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.access.sync.SyncAuthVerifier;
import cn.ac.fage.accessmesh.access.sync.SyncResultBuilder;
import cn.ac.fage.accessmesh.access.sync.guard.SyncTypeGuard;
import cn.ac.fage.accessmesh.access.sync.guard.SyncTypeGuard.SyncTypes;
import cn.ac.fage.accessmesh.access.sync.SyncKeyCodecUtil;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * abstract-role 同步应用服务实现。
 * <p>
 * T-PERM-124：角色同步只接受调用方自有 role_type。预置角色类型在入口拒绝，先于服务-类型白名单，
 * 白名单声明 BASIC_ROLE 或 PERSONAL 也不生效；父角色类型须与角色自身类型一致（跨类型父边按
 * PARENT_TYPE_MISMATCH 拒绝且不推进版本，对齐资源同步；管理面删除父角色不会级联到其他类型的角色）；
 * 各类型在各入口的支持面见契约总册 §10.6。
 * </p>
 * <p>
 * T-ACCESS-171：删除（单条 {@code DELETE} 与全量同步的缺失差异校准）与经管理入口删除角色同一业务
 * 结果——角色行软删后取 RESOURCE_ENTITY 锁，经 {@link ProjectionCleanupDomainService} 统一回收
 * {@code user_role} 绑定、授权行与 ROLE 投影行并登记失效；失效广播由入口的 {@code @PermissionChange} 处理。
 * </p>
 * <p>
 * 删除有子拒绝（单条 {@code DELETE} 与全量缺失差异校准同口径）：目标角色仍有不在本次删除集内的有效
 * 子角色时按 {@code CHILDREN_EXIST}（{@code DEPENDENCY_MISSING}）拒绝——父角色被删而子角色留存会让
 * 子角色的投影父链断裂（对齐资源同步先例）；父与子同在全量缺失集中一起删除时放行。
 * </p>
 */
@Service
public class AbstractRoleSyncAppServiceImpl implements AbstractRoleSyncAppService {
    private final TenantAdminContinuityDomainService tenantAdminContinuity;

    static final String ENTITY_KIND = "ABSTRACT_ROLE";
    private static final String OP_UPSERT = "UPSERT";
    private static final String OP_DISABLE = "DISABLE";
    private static final String OP_DELETE = "DELETE";

    private static final String STATUS_ACTIVE = "ACTIVE";
    private static final String STATUS_DISABLED = "DISABLED";
    private static final String STATUS_DELETED = "DELETED";

    private static final Integer STATUS_ENABLED_VAL = 1;
    private static final Integer STATUS_DISABLED_VAL = 0;

    /** 服务身份不匹配拒绝 reason——与 user 侧 AbstractUserSyncAppServiceImpl 同款措辞
     * （2026-10-06 拍板对齐：旧文本提及已被忽略的 X-Service-Code 头，误导排障方向）。 */
    private static final String REASON_SOURCE_SERVICE_MISMATCH =
        "sourceService mismatch with credential-derived service identity";

    private final SyncMetadataDomainService syncMetadataDomainService;
    private final TypeResolutionService typeResolutionService;
    private final AbstractRoleMapper abstractRoleMapper;
    private final ObjectMapper objectMapper;
    private final LocalProjectionGuard localProjectionGuard;
    private final SyncTypeGuard syncTypeGuard;
    private final SubjectDomainService subjectDomainService;
    private final TreeWriteLockSupport treeWriteLockSupport;
    private final cn.ac.fage.accessmesh.access.grant.service.domain.GrantOriginDomainService grantOriginDomainService;
    private final ProjectionCleanupDomainService projectionCleanup;

    public AbstractRoleSyncAppServiceImpl(SyncMetadataDomainService syncMetadataDomainService,
                                          TypeResolutionService typeResolutionService,
                                          AbstractRoleMapper abstractRoleMapper,
                                          ObjectMapper objectMapper,
                                          LocalProjectionGuard localProjectionGuard,
                                          SyncTypeGuard syncTypeGuard,
                                          SubjectDomainService subjectDomainService,
                                          TreeWriteLockSupport treeWriteLockSupport,
                                          cn.ac.fage.accessmesh.access.grant.service.domain.GrantOriginDomainService grantOriginDomainService,
                                          TenantAdminContinuityDomainService tenantAdminContinuity,
                                          ProjectionCleanupDomainService projectionCleanup) {
        this.tenantAdminContinuity = tenantAdminContinuity;
        this.syncMetadataDomainService = syncMetadataDomainService;
        this.typeResolutionService = typeResolutionService;
        this.abstractRoleMapper = abstractRoleMapper;
        this.objectMapper = objectMapper;
        this.localProjectionGuard = localProjectionGuard;
        this.syncTypeGuard = syncTypeGuard;
        this.subjectDomainService = subjectDomainService;
        this.treeWriteLockSupport = treeWriteLockSupport;
        this.grantOriginDomainService = grantOriginDomainService;
        this.projectionCleanup = projectionCleanup;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @PermissionChange
    public SyncResultResp sync(Long tenantId, AbstractRoleSyncReq req, HttpServletRequest httpRequest) {
        // 1. 服务身份校验
        if (!SyncAuthVerifier.verify(req.sourceService(), httpRequest)) {
            return SyncResultBuilder.securityDenied(REASON_SOURCE_SERVICE_MISMATCH);
        }
        localProjectionGuard.rejectInternalSourceService(req.sourceService());
        localProjectionGuard.rejectReservedRoleType(req.roleTypeCode());
        rejectNonOwnRoleType(req.roleTypeCode());
        // 服务-类型白名单（service_config.extra.syncTypes，fail-closed）：服务须声明该角色类型
        if (!syncTypeGuard.validate(tenantId, req.sourceService(), SyncTypes.role(req.roleTypeCode()))) {
            return SyncResultBuilder.securityDenied("SERVICE_TYPE_NOT_ALLOWED");
        }

        // T-PERM-044：外部同步同样写 parent（isCyclicParent 同为 check-then-act），与 moveRole
        // 共持 (abstract_role, 租户) 树写锁——move×sync 交叉否则窗口仍在
        treeWriteLockSupport.lockTreeWrites(tenantId, TreeWriteLockSupport.TreeLockTarget.ABSTRACT_ROLE);
        var adminBefore = tenantAdminContinuity.begin(tenantId);

        // 2. operation 合法性
        String op = req.operation();
        if (!OP_UPSERT.equals(op) && !OP_DISABLE.equals(op) && !OP_DELETE.equals(op)) {
            return SyncResultBuilder.nonRetryable("invalid operation: " + op);
        }

        // 3. 解析 roleType
        Integer roleType = typeResolutionService.resolveTypeValueFromDatabase(tenantId, "role_type", req.roleTypeCode());
        if (roleType == null) {
            return SyncResultBuilder.nonRetryable("Unknown roleTypeCode: " + req.roleTypeCode());
        }

        // 4. 计算 keys（版本预判需 businessKeyHash/scopeKeyHash，前移）
        String businessKey = SyncKeyCodecUtil.abstractRoleBusinessKey(req.roleTypeCode(), req.roleExternalId());
        String businessKeyHash = SyncKeyCodecUtil.sha256Hex(businessKey);
        String scopeKey = SyncKeyCodecUtil.abstractRoleScopeKey(req.roleTypeCode(), req.treeRootExternalId());
        String scopeKeyHash = SyncKeyCodecUtil.sha256Hex(scopeKey);
        String syncKey = SyncKeyCodecUtil.syncKey(req.sourceService(), ENTITY_KIND, businessKey);
        String syncKeyHash = SyncKeyCodecUtil.sha256Hex(syncKey);

        // 4.5 版本预判（只读）：旧版本无条件按 STALE 钝化（契约：成功 no-op，调度器置
        // SUCCESS 不重试），先于父解析/判环——旧事件的数据缺陷不应改变响应分类；
        // 真正的写入仍由 applyVersion 原子判定（预判与写入间的并发交错由其 STALE 分支兜底）
        SyncMetadata selfMeta = syncMetadataDomainService.mapByBusinessKeyHash(
                tenantId, ENTITY_KIND, req.sourceService(), scopeKeyHash, Set.of(businessKeyHash))
                .get(businessKeyHash);
        if (!syncMetadataDomainService.isNewerVersion(selfMeta, req.syncVersion().occurredAt(), req.syncVersion().sequenceNo())) {
            return SyncResultBuilder.stale();
        }

        // 5. 父角色解析（UPSERT 且 parent 信息齐全时必须找到）
        Long parentId = null;
        if (OP_UPSERT.equals(op)
                && req.parentRoleTypeCode() != null && !req.parentRoleTypeCode().isBlank()
                && req.parentRoleExternalId() != null && !req.parentRoleExternalId().isBlank()) {
            // 跨类型父边收紧（对齐资源同步 T-PERM-068）：显式异类型 NON_RETRYABLE，先于父解析不查库；
            // 位于只读版本预判之后——旧事件按 STALE 钝化，新版本才判定，拒绝不推进同步版本
            if (!req.roleTypeCode().equals(req.parentRoleTypeCode())) {
                return SyncResultBuilder.nonRetryable(parentTypeMismatchReason(
                        req.parentRoleTypeCode(), req.parentRoleExternalId()));
            }
            parentId = typeResolutionService.resolveRoleId(
                    tenantId, req.parentRoleTypeCode(), req.parentRoleExternalId(), null);
            if (parentId == null) {
                return SyncResultBuilder.dependencyMissing(
                        "PARENT_ROLE_NOT_FOUND: " + req.parentRoleTypeCode() + ":" + req.parentRoleExternalId());
            }
        }

        // 5.5 parent 环路防护（T-PERM-022 评审收口）：与 move 同款判定（自身/子孙拒绝），
        // 且先于 applyVersion——拒绝路径不推进同步版本，上游修正后同版本重试不被判 STALE；
        // existing 预加载供写入步骤复用避免二次单查；新建角色无既有子树天然无环
        AbstractRole selfExisting = abstractRoleMapper.selectByTypeAndExternalId(tenantId, roleType, req.roleExternalId());
        if (selfExisting != null && tenantAdminContinuity.isProtectedRole(adminBefore, selfExisting.getId())
            && (OP_DELETE.equals(op) || OP_DISABLE.equals(op) || (req.status() != null && req.status() != 1))) {
            return SyncResultBuilder.nonRetryable("TENANT_LAST_ADMIN: " + AccessErrorCode.TENANT_LAST_ADMIN.getMessage());
        }

        if (selfExisting != null && isCyclicParent(tenantId, selfExisting.getId(), parentId)) {
            return SyncResultBuilder.nonRetryable(
                    "ROLE_PARENT_INVALID: " + req.parentRoleTypeCode() + ":" + req.parentRoleExternalId());
        }

        // T-PERM-099（2026-10-03 拍板扩面）：类型所有者引用守卫——DELETE 目标被 resource_type
        // 所有权指针引用时拒绝（20073；与预置角色类型拒绝同为 throw 形态）：删除会随统一投影清理
        // 回收 AUTHORITY_ROOT 种子，类型保留即首授/转授资格锁死；先于 applyVersion——拒绝路径
        // 不推进同步版本（对齐环路判定先例），上游迁移所有者（type-definition/update）后新版本重试
        if (OP_DELETE.equals(op) && selfExisting != null) {
            String grantOriginDetail = grantOriginDomainService
                .resolveGrantOriginReferenceDetail(tenantId, Set.of(selfExisting.getId()));
            if (grantOriginDetail != null) {
                throw new BizException(AccessErrorCode.ROLE_GRANT_ORIGIN_CONFLICT.getCode(),
                    AccessErrorCode.ROLE_GRANT_ORIGIN_CONFLICT.getMessage() + ": " + grantOriginDetail);
            }
        }

        // DELETE 有子拒绝（对齐资源同步的 CHILDREN_EXIST 先例，T-ACCESS-171）：目标角色仍有有效子角色时按
        // DEPENDENCY_MISSING 可重试——父角色被删而子角色留存，子角色的投影父链随之断裂（管理面编辑报
        // 父投影缺失）。拒绝先于 applyVersion 不推进版本：上游先删子或先把子迁走，再按同版本重发即自愈；
        // full-sync 的缺失校准同样执行补集判定（descendants(softDeleteIds) - softDeleteIds 非空即拒绝）
        if (OP_DELETE.equals(op) && selfExisting != null
                && !subjectDomainService.resolveDescendantRoleIdsBatch(tenantId, Set.of(selfExisting.getId())).isEmpty()) {
            return SyncResultBuilder.dependencyMissing("CHILDREN_EXIST");
        }

        // 6. applyVersion
        SyncMetadataDomainService.ApplyVersionResult ver = syncMetadataDomainService.applyVersion(
                tenantId, ENTITY_KIND, req.sourceService(),
                scopeKeyHash, scopeKey,
                businessKeyHash, businessKey,
                syncKey, syncKeyHash,
                req.syncVersion().occurredAt(), req.syncVersion().sequenceNo());

        if (ver == SyncMetadataDomainService.ApplyVersionResult.STALE) {
            return SyncResultBuilder.stale();
        }

        // 7. 写目标事实表 + markStatus
        Long targetId = applyToTargetWithExisting(tenantId, roleType, req.roleExternalId(), op,
                req.name(), parentId, req.status(), req.sortOrder(), serializeExtra(req.extra()),
                selfExisting, LocalDateTime.now());

        String targetStatus = switch (op) {
            case OP_UPSERT -> STATUS_ACTIVE;
            case OP_DISABLE -> STATUS_DISABLED;
            case OP_DELETE -> STATUS_DELETED;
            default -> STATUS_ACTIVE;
        };
        syncMetadataDomainService.markStatus(tenantId, ENTITY_KIND, req.sourceService(),
                scopeKeyHash, businessKeyHash, targetStatus);

        // 回填 target_id（仅 UPSERT 路径有意义）
        if (OP_UPSERT.equals(op)) {
            syncMetadataDomainService.backfillTargetId(tenantId, ENTITY_KIND, req.sourceService(),
                    scopeKeyHash, businessKeyHash, targetId);
        }

        return SyncResultBuilder.applied();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @PermissionChange
    public SyncResultResp fullSync(Long tenantId, AbstractRoleFullSyncReq req, HttpServletRequest httpRequest) {
        if (!SyncAuthVerifier.verify(req.scope().sourceService(), httpRequest)) {
            SyncResultResp.ItemResult denied = new SyncResultResp.ItemResult(
                    null, false, false,
                    SyncResultBuilder.RETRY_SECURITY_DENIED, REASON_SOURCE_SERVICE_MISMATCH);
            return SyncResultBuilder.fullSyncRejected(
                    SyncResultBuilder.RETRY_SECURITY_DENIED,
                    REASON_SOURCE_SERVICE_MISMATCH,
                    req.items().size(), List.of(denied));
        }
        localProjectionGuard.rejectInternalSourceService(req.scope().sourceService());
        localProjectionGuard.rejectReservedRoleType(req.scope().roleTypeCode());
        rejectNonOwnRoleType(req.scope().roleTypeCode());
        // 服务-类型白名单（fail-closed）：scope 角色类型须在服务声明的 roleTypeCodes 内
        if (!syncTypeGuard.validate(tenantId, req.scope().sourceService(),
                SyncTypes.role(req.scope().roleTypeCode()))) {
            SyncResultResp.ItemResult denied = new SyncResultResp.ItemResult(
                    null, false, false,
                    SyncResultBuilder.RETRY_SECURITY_DENIED, "SERVICE_TYPE_NOT_ALLOWED");
            return SyncResultBuilder.fullSyncRejected(
                    SyncResultBuilder.RETRY_SECURITY_DENIED, "SERVICE_TYPE_NOT_ALLOWED",
                    req.items().size(), List.of(denied));
        }

        // T-PERM-044：全量同步批量写 parent，与 moveRole/sync 共持树写锁（单事务全程持有，
        // 期间并发 move 在锁上排队——低频管理操作可接受）
        treeWriteLockSupport.lockTreeWrites(tenantId, TreeWriteLockSupport.TreeLockTarget.ABSTRACT_ROLE);
        var adminBefore = tenantAdminContinuity.begin(tenantId);

        Integer roleType = typeResolutionService.resolveTypeValueFromDatabase(tenantId, "role_type", req.scope().roleTypeCode());
        if (roleType == null) {
            SyncResultResp.ItemResult denied = new SyncResultResp.ItemResult(
                    null, false, false,
                    SyncResultBuilder.RETRY_NON_RETRYABLE,
                    "Unknown roleTypeCode: " + req.scope().roleTypeCode());
            return SyncResultBuilder.fullSyncRejected(
                    SyncResultBuilder.RETRY_NON_RETRYABLE,
                    "Unknown roleTypeCode: " + req.scope().roleTypeCode(),
                    req.items().size(), List.of(denied));
        }

        String scopeKey = SyncKeyCodecUtil.abstractRoleScopeKey(req.scope().roleTypeCode(), req.scope().treeRootExternalId());
        String scopeKeyHash = SyncKeyCodecUtil.sha256Hex(scopeKey);

        // ---- 阶段 A：收集 externalIds 与按 parentTypeCode 分桶的 parent externalIds ----
        Set<String> selfExternalIds = new HashSet<>(req.items().size());
        // parentTypeCode -> Set<parentExternalId>
        Map<String, Set<String>> parentExternalIdsByType = new LinkedHashMap<>();
        Set<String> itemBusinessKeyHashes = new HashSet<>(req.items().size());
        for (AbstractRoleSyncItem item : req.items()) {
            selfExternalIds.add(item.roleExternalId());
            itemBusinessKeyHashes.add(SyncKeyCodecUtil.sha256Hex(
                    SyncKeyCodecUtil.abstractRoleBusinessKey(req.scope().roleTypeCode(), item.roleExternalId())));
            if (item.parentRoleExternalId() != null && !item.parentRoleExternalId().isBlank()) {
                parentExternalIdsByType
                        .computeIfAbsent(effectiveParentTypeCode(item, req.scope().roleTypeCode()), k -> new HashSet<>())
                        .add(item.parentRoleExternalId());
            }
        }

        // ---- 阶段 B：批量预加载现有 abstract_role + 解析所有 parent ----
        Map<String, AbstractRole> existingByExternalId = new HashMap<>();
        if (!selfExternalIds.isEmpty()) {
            for (AbstractRole r : abstractRoleMapper.selectByTypeAndExternalIds(tenantId, roleType, selfExternalIds)) {
                existingByExternalId.put(r.getExternalId(), r);
            }
        }
        // parentTypeCode -> Map<externalId, roleId>
        Map<String, Map<String, Long>> parentResolvedByType = new HashMap<>();
        for (Map.Entry<String, Set<String>> e : parentExternalIdsByType.entrySet()) {
            parentResolvedByType.put(e.getKey(),
                    typeResolutionService.batchResolveRoleIds(tenantId, e.getKey(), e.getValue(), null));
        }

        // ---- 阶段 B.4：版本预判只读批量预载（旧版本无条件按 STALE 钝化，先于父解析/判环，
        // 旧事件的数据缺陷不改变响应分类；一次批量查询，循环体内无数据库调用）----
        Map<String, SyncMetadata> syncMetaByHash = syncMetadataDomainService.mapByBusinessKeyHash(
                tenantId, ENTITY_KIND, req.scope().sourceService(), scopeKeyHash, itemBusinessKeyHashes);

        // ---- 阶段 B.5：全量父子关系内存图（写入前逐项判环用；无父项批次跳过加载）----
        Map<Long, Long> parentGraphById = null;
        boolean hasParentedItem = req.items().stream().anyMatch(item ->
                item.parentRoleExternalId() != null && !item.parentRoleExternalId().isBlank());
        if (hasParentedItem) {
            parentGraphById = new HashMap<>();
            for (AbstractRole r : abstractRoleMapper.selectValidRoleTree(tenantId, false)) {
                parentGraphById.put(r.getId(), r.getParentId());
            }
        }

        // ---- 阶段 C：逐项 applyVersion + upsert ----
        int applied = 0;
        int stale = 0;
        int failed = 0;
        List<SyncResultResp.ItemResult> itemResults = new ArrayList<>();
        Set<String> seenBusinessKeyHashes = new HashSet<>();
        LocalDateTime now = LocalDateTime.now();

        for (AbstractRoleSyncItem item : req.items()) {
            String businessKey = SyncKeyCodecUtil.abstractRoleBusinessKey(req.scope().roleTypeCode(), item.roleExternalId());
            String businessKeyHash = SyncKeyCodecUtil.sha256Hex(businessKey);
            // 同批重复 businessKey 写入前拒绝（对齐 user-role/full-sync 先例，用户决策 2026-08-28；
            // add 恒执行，尾部差异校准的「已出现键不钝化」语义不变）
            if (!seenBusinessKeyHashes.add(businessKeyHash)) {
                failed++;
                itemResults.add(new SyncResultResp.ItemResult(
                        businessKey, false, false,
                        SyncResultBuilder.RETRY_NON_RETRYABLE, "DUPLICATE_BUSINESS_KEY"));
                continue;
            }
            // 版本预判（只读预载）：旧版本无条件按 STALE 钝化（契约：成功 no-op，调度器置
            // SUCCESS 不重试）——先于父解析/判环，旧事件携带的非法父边不改变响应分类；
            // 预判与 applyVersion 间的并发交错由其 STALE 分支兜底
            if (!syncMetadataDomainService.isNewerVersion(syncMetaByHash.get(businessKeyHash),
                    item.syncVersion().occurredAt(), item.syncVersion().sequenceNo())) {
                stale++;
                itemResults.add(new SyncResultResp.ItemResult(
                        businessKey, false, true,
                        SyncResultBuilder.RETRY_STALE_VERSION, SyncResultBuilder.REASON_STALE));
                continue;
            }
            String syncKey = SyncKeyCodecUtil.syncKey(req.scope().sourceService(), ENTITY_KIND, businessKey);
            String syncKeyHash = SyncKeyCodecUtil.sha256Hex(syncKey);

            // 父角色解析（命中阶段 B 预加载结果；契约 总册 §19.7：parentRoleTypeCode 缺省 = scope.roleTypeCode）
            Long parentId = null;
            String itemParentTypeCode = effectiveParentTypeCode(item, req.scope().roleTypeCode());
            AbstractRole existing = existingByExternalId.get(item.roleExternalId());
            if (existing != null && tenantAdminContinuity.isProtectedRole(adminBefore, existing.getId())
                && item.status() != null && item.status() != 1) {
                failed++;
                itemResults.add(new SyncResultResp.ItemResult(businessKey, false, false,
                    SyncResultBuilder.RETRY_NON_RETRYABLE, "TENANT_LAST_ADMIN: " + AccessErrorCode.TENANT_LAST_ADMIN.getMessage()));
                continue;
            }

            if (item.parentRoleExternalId() != null && !item.parentRoleExternalId().isBlank()) {
                // 跨类型父边收紧（对齐资源同步 T-PERM-068）：显式异类型 item 级 NON_RETRYABLE，
                // 先于 applyVersion 不推进同步版本；位于版本预判之后（旧事件按 STALE 钝化）
                if (!itemParentTypeCode.equals(req.scope().roleTypeCode())) {
                    failed++;
                    itemResults.add(new SyncResultResp.ItemResult(businessKey, false, false,
                            SyncResultBuilder.RETRY_NON_RETRYABLE,
                            parentTypeMismatchReason(itemParentTypeCode, item.parentRoleExternalId())));
                    continue;
                }
                Map<String, Long> parentMap = parentResolvedByType.get(itemParentTypeCode);
                parentId = parentMap == null ? null : parentMap.get(item.parentRoleExternalId());
                if (parentId == null) {
                    failed++;
                    itemResults.add(new SyncResultResp.ItemResult(
                            businessKey, false, false,
                            SyncResultBuilder.RETRY_DEPENDENCY_MISSING,
                            "PARENT_ROLE_NOT_FOUND: " + itemParentTypeCode + ":" + item.parentRoleExternalId()));
                    continue;
                }
                // 环路防护（写入前逐项判定，先于 applyVersion——拒绝不推进版本）：当前生效图 =
                // 库内既有关系 + 本事务已应用项的边；STALE 项不落边、天然保持旧边，无需预判
                // 版本胜负；仅拒绝真正闭合环的本项，指向环的前缀安全项放行；新建角色无既有
                // 子树天然无环。内存图判定，循环体内无数据库调用（N+1 禁令）
                if (existing != null && parentGraphById != null
                        && wouldCreateCycle(parentGraphById, existing.getId(), parentId)) {
                    failed++;
                    itemResults.add(new SyncResultResp.ItemResult(
                            businessKey, false, false,
                            SyncResultBuilder.RETRY_NON_RETRYABLE,
                            "ROLE_PARENT_INVALID: " + itemParentTypeCode + ":" + item.parentRoleExternalId()));
                    continue;
                }
            }

            SyncVersionRef ver = item.syncVersion();
            SyncMetadataDomainService.ApplyVersionResult result = syncMetadataDomainService.applyVersion(
                    tenantId, ENTITY_KIND, req.scope().sourceService(),
                    scopeKeyHash, scopeKey, businessKeyHash, businessKey,
                    syncKey, syncKeyHash, ver.occurredAt(), ver.sequenceNo());

            if (result == SyncMetadataDomainService.ApplyVersionResult.STALE) {
                stale++;
                itemResults.add(new SyncResultResp.ItemResult(
                        businessKey, false, true,
                        SyncResultBuilder.RETRY_STALE_VERSION, SyncResultBuilder.REASON_STALE));
                continue;
            }

            Long itemTargetId = applyToTargetWithExisting(tenantId, roleType, item.roleExternalId(), OP_UPSERT,
                    item.name(), parentId, item.status(), item.sortOrder(), serializeExtra(item.extra()),
                    existing, now);
            // 内存图镜像写入语义：已有角色 parentId=null 不改父（applyToTargetWithExisting
            // 仅 parentId!=null 才写），图须保留旧边——否则后续项按被误清的图判环可落环
            //（评审修复：名称-only 更新后内存图错置 null 的分叉场景）
            if (parentGraphById != null && itemTargetId != null && parentId != null) {
                parentGraphById.put(itemTargetId, parentId);
            }
            if (existing == null && itemTargetId != null) {
                AbstractRole fresh = new AbstractRole();
                fresh.setId(itemTargetId);
                fresh.setExternalId(item.roleExternalId());
                existingByExternalId.put(item.roleExternalId(), fresh);
            }
            syncMetadataDomainService.markStatus(tenantId, ENTITY_KIND, req.scope().sourceService(),
                    scopeKeyHash, businessKeyHash, STATUS_ACTIVE);
            // 回填 target_id：targetId 已由本地 existing/insert 决定，无需再查
            syncMetadataDomainService.backfillTargetId(tenantId, ENTITY_KIND, req.scope().sourceService(),
                    scopeKeyHash, businessKeyHash, itemTargetId);
            applied++;
            itemResults.add(new SyncResultResp.ItemResult(businessKey, true, false, null, null));
        }

        // 差异校准（批量软删 targetIds）；T-PERM-099 两段式：先收集后守卫——守卫命中须在
        // markStatus/softDelete 任何写之前整单拒绝，先 markStatus 再拒绝会留下
        // 「同步元数据标 DELETED 但角色未删」的状态漂移
        int deactivated = 0;
        List<SyncMetadata> existing = syncMetadataDomainService.listScopeForFullSync(
                tenantId, ENTITY_KIND, req.scope().sourceService(), scopeKeyHash);
        List<SyncMetadata> toDeactivate = new ArrayList<>();
        for (SyncMetadata md : existing) {
            if (md.getBusinessKeyHash() == null || seenBusinessKeyHashes.contains(md.getBusinessKeyHash())) {
                continue;
            }
            if (STATUS_DELETED.equals(md.getTargetStatus())) {
                continue;
            }
            toDeactivate.add(md);
        }
        if (!toDeactivate.isEmpty()) {
            // T-PERM-099 拍板扩面（2026-10-03）：漂移删除集命中类型所有者指针引用 → 整单
            // nonRetryable（对齐 Unknown roleTypeCode 整单拒绝通道）：删除会随统一投影清理
            // 回收 AUTHORITY_ROOT 种子、类型首授/转授资格锁死；已应用 items 随本事务正常提交
            //（幂等，重试 no-op），校准未执行——上游迁移所有者（type-definition/update）后重新校准
            List<Long> deactivateTargetIds = toDeactivate.stream()
                    .map(SyncMetadata::getTargetId).filter(java.util.Objects::nonNull).toList();
            if (deactivateTargetIds.stream().anyMatch(id -> tenantAdminContinuity.isProtectedRole(adminBefore, id))) {
                return SyncResultBuilder.fullSyncRejected(SyncResultBuilder.RETRY_NON_RETRYABLE,
                    "TENANT_LAST_ADMIN: " + AccessErrorCode.TENANT_LAST_ADMIN.getMessage(), req.items().size(), List.of());
            }

            String grantOriginDetail = grantOriginDomainService
                    .resolveGrantOriginReferenceDetail(tenantId, deactivateTargetIds);
            if (grantOriginDetail != null) {
                return SyncResultBuilder.fullSyncRejected(
                        SyncResultBuilder.RETRY_NON_RETRYABLE,
                        "ROLE_GRANT_ORIGIN_CONFLICT: " + grantOriginDetail,
                        req.items().size(), List.of());
            }
            // 有子拒绝（与单条 DELETE 同口径）：缺失集中某个父角色被删、但其仍有有效子角色留在本次删除集
            // 之外（例如清单自相矛盾漏了父角色，或跨 scope 子角色仍存活）时，整单按 DEPENDENCY_MISSING
            // 拒绝，避免子角色的 ROLE 投影父链断裂；父与子同在缺失集中一起删除时放行
            if (!deactivateTargetIds.isEmpty()) {
                Set<Long> deleteIdSet = new HashSet<>(deactivateTargetIds);
                boolean[] hasSurvivingChild = {false};
                SqlBatches.forEach(deactivateTargetIds, batch -> {
                    if (hasSurvivingChild[0]) {
                        return;
                    }
                    List<Long> descendants = subjectDomainService
                            .resolveDescendantRoleIdsBatch(tenantId, new HashSet<>(batch));
                    if (descendants.stream().anyMatch(id -> !deleteIdSet.contains(id))) {
                        hasSurvivingChild[0] = true;
                    }
                });
                if (hasSurvivingChild[0]) {
                    return SyncResultBuilder.fullSyncRejected(
                            SyncResultBuilder.RETRY_DEPENDENCY_MISSING,
                            "CHILDREN_EXIST",
                            req.items().size(), List.of());
                }
            }
            List<Long> softDeleteIds = new ArrayList<>();
            for (SyncMetadata md : toDeactivate) {
                syncMetadataDomainService.markStatus(tenantId, ENTITY_KIND, req.scope().sourceService(),
                        scopeKeyHash, md.getBusinessKeyHash(), STATUS_DELETED);
                deactivated++;
                if (md.getTargetId() != null) {
                    softDeleteIds.add(md.getTargetId());
                }
            }
            if (!softDeleteIds.isEmpty()) {
                LocalDateTime deleteNow = LocalDateTime.now();
                SqlBatches.forEach(softDeleteIds, batch -> abstractRoleMapper.softDeleteBatch(tenantId, batch, deleteNow));
                // T-ACCESS-171：与单条 DELETE 同款——RESOURCE_ENTITY 锁内经统一投影清理回收绑定、
                // 授权与投影行（§7 触发面 T-PERM-072 外评 P2 的授权级联回收仍在清理内）
                treeWriteLockSupport.lockTreeWrites(tenantId, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
                projectionCleanup.cleanupRoleProjections(tenantId, new HashSet<>(softDeleteIds));
            }
        }

        return SyncResultBuilder.fullSync(applied, stale, failed, deactivated, itemResults);
    }

    // ---------------------------------------------------------------------
    // helpers
    // ---------------------------------------------------------------------

    /**
     * 契约总册 §19.7：full-sync item 的父角色类型缺省 = scope.roleTypeCode。显式传入时须与
     * scope.roleTypeCode 一致（跨类型父边按 PARENT_TYPE_MISMATCH 逐项拒绝），通过校验的项返回值
     * 恒等于 scope 的角色类型。
     */
    private String effectiveParentTypeCode(AbstractRoleSyncItem item, String scopeRoleTypeCode) {
        return (item.parentRoleTypeCode() == null || item.parentRoleTypeCode().isBlank())
                ? scopeRoleTypeCode : item.parentRoleTypeCode();
    }

    /**
     * 环路判定（内存图）：parentId 为 roleId 自身，或 roleId 在 parentId 的祖先链上即成环。
     * visited 防既有环上溯不终止（防御，正常数据不触发）；祖先不在图内（软删/缺失）视为到顶。
     */
    private boolean wouldCreateCycle(Map<Long, Long> parentById, Long roleId, Long parentId) {
        if (roleId.equals(parentId)) {
            return true;
        }
        Set<Long> visited = new HashSet<>();
        Long cur = parentId;
        while (cur != null) {
            if (cur.equals(roleId)) {
                return true;
            }
            if (!visited.add(cur)) {
                return true;
            }
            cur = parentById.get(cur);
        }
        return false;
    }

    /**
     * parent 环路判定（T-PERM-022 评审收口，与 moveRole 同款）：parentId 为角色自身或其子孙
     * 时成环——parent 链成环后祖先/子孙递归 CTE 不收敛、环节点从树构建中静默消失。
     * parentId=null（不调整层级）天然无环；调用方保证仅在目标角色已存在时进入。
     */
    private boolean isCyclicParent(Long tenantId, Long roleId, Long parentId) {
        if (parentId == null) {
            return false;
        }
        if (roleId.equals(parentId)) {
            return true;
        }
        return subjectDomainService.resolveDescendantRoleIdsBatch(tenantId, Set.of(roleId)).contains(parentId);
    }

    /**
     * 角色同步的目标类型校验（先于服务-类型白名单，白名单声明亦不生效）。
     * <p>
     * T-PERM-124：预置角色类型（BASIC_ROLE、PERSONAL）拒绝——管理台维护的功能角色与个人角色
     * 不开放给外部同步写入，外部同步不再能按业务键
     * 改写同名已有角色行。保留类型 ORG、POSITION 由 {@link LocalProjectionGuard#rejectReservedRoleType}
     * 在此前拒绝（20045）。
     * </p>
     *
     * @param roleTypeCode 请求的角色类型码
     * @throws BizException 目标类型为预置角色类型（20022）
     */
    private void rejectNonOwnRoleType(String roleTypeCode) {
        if (RoleType.isPresetCode(roleTypeCode)) {
            throw new BizException(AccessErrorCode.ROLE_TYPE_MISMATCH.getCode(),
                "角色同步只接受自定义角色类型，不支持预置类型: " + roleTypeCode);
        }
    }

    /**
     * 跨类型父边的拒绝原因（对齐资源同步 T-PERM-068 的 {@code PARENT_TYPE_MISMATCH}）。
     * <p>
     * 父角色类型须与角色自身类型一致（同管理接口 createRole、moveRole 的同类型规则）：跨类型父边会把
     * 外部角色挂到其他类型的节点（含管理台功能角色）之下，管理面删除父角色时按 parent_id 级联软删
     * 全部子孙并回收其授权，不看子孙类型。
     * </p>
     *
     * @param parentRoleTypeCode   请求的父角色类型码
     * @param parentRoleExternalId 请求的父角色外部 ID
     * @return 同步结果中的 reason 文本
     */
    private static String parentTypeMismatchReason(String parentRoleTypeCode, String parentRoleExternalId) {
        return "PARENT_TYPE_MISMATCH: " + parentRoleTypeCode + ":" + parentRoleExternalId;
    }

    /**
     * 写目标事实表（单条/批量共用）：{@code existing} 由调用方预加载（单条 sync 供环路判定复用，
     * full-sync 阶段 B 批量预加载，避免循环单查）。外部业务服务同步写入的行所有权保持 NULL（owner 由本地投影独占）。
     */
    private Long applyToTargetWithExisting(Long tenantId, Integer roleType, String externalId,
                                            String operation, String name, Long parentId,
                                            Integer statusVal, Integer sortOrder, String extra,
                                            AbstractRole existing, LocalDateTime now) {
        if (OP_DELETE.equals(operation)) {
            if (existing != null) {
                abstractRoleMapper.softDeleteBatch(tenantId, List.of(existing.getId()), now);
                // T-ACCESS-171：与经管理入口删除角色同一业务结果——先取 RESOURCE_ENTITY 锁（本入口已持
                // ABSTRACT_ROLE 树写锁与主体事务锁，§8 全序；先于清理自身的首个读取与写入），再经统一
                // 投影清理回收 user_role 绑定、角色持有的授权行与 ROLE 投影行并登记失效。§7 触发面
                //（T-PERM-072 外评 P2）的授权级联回收仍在清理内，防已删角色种子行被物化器永久纳入
                treeWriteLockSupport.lockTreeWrites(tenantId, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
                projectionCleanup.cleanupRoleProjections(tenantId, Set.of(existing.getId()));
            }
            return null;
        }

        if (existing == null) {
            AbstractRole role = new AbstractRole();
            role.setTenantId(tenantId);
            role.setRoleType(roleType);
            role.setExternalId(externalId);
            role.setName(name);
            role.setParentId(parentId);
            role.setStatus(OP_DISABLE.equals(operation)
                    ? STATUS_DISABLED_VAL
                    : (statusVal != null ? statusVal : STATUS_ENABLED_VAL));
            role.setSortOrder(sortOrder);
            role.setExtra(extra);
            role.setCreatedAt(now);
            role.setUpdatedAt(now);
            role.setDeleteFlag(0L);
            abstractRoleMapper.insert(role);
            return role.getId();
        }

        // UPDATE
        Integer oldStatus = existing.getStatus();
        Long oldParentId = existing.getParentId();
        if (name != null) {
            existing.setName(name);
        }
        if (parentId != null) {
            existing.setParentId(parentId);
        }
        if (OP_DISABLE.equals(operation)) {
            existing.setStatus(STATUS_DISABLED_VAL);
        } else if (statusVal != null) {
            existing.setStatus(statusVal);
        }
        if (sortOrder != null) {
            existing.setSortOrder(sortOrder);
        }
        if (extra != null) {
            existing.setExtra(extra);
        }
        existing.setUpdatedAt(now);
        abstractRoleMapper.update(existing);
        if (!Objects.equals(oldStatus, existing.getStatus()) || !Objects.equals(oldParentId, existing.getParentId())) {
            PermissionChangeContext.markRoles(tenantId, Set.of(existing.getId()));
        }
        return existing.getId();
    }

    /**
     * 把 sync DTO 中的 {@code extra}（{@code Map<String,Object>}）序列化为 JSONB 文本，
     * 失败包装为 {@link SystemException}（保留 cause）。
     *
     * @return JSON 字符串；入参为 {@code null} 或空 Map 时返回 {@code null}
     */
    private String serializeExtra(Map<String, Object> extra) {
        if (extra == null || extra.isEmpty()) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(extra);
        } catch (JacksonException e) {
            throw new SystemException(AccessErrorCode.SYSTEM_INIT_FAILED.getCode(),
                    "serialize abstract_role extra failed", e);
        }
    }
}
