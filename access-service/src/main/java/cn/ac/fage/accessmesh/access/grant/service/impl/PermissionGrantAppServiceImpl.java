package cn.ac.fage.accessmesh.access.grant.service.impl;

import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.ac.fage.accessmesh.access.engine.constant.OperationCode;
import cn.ac.fage.accessmesh.access.engine.query.QueryGate;
import cn.ac.fage.accessmesh.access.grant.dto.req.ApplyGrantPlanReq;
import cn.ac.fage.accessmesh.access.grant.dto.req.PreviewGrantPlanReq;
import cn.ac.fage.accessmesh.access.grant.dto.resp.GrantPlanPreviewResp;
import cn.ac.fage.accessmesh.access.resource.dto.req.ResourceResolveKey;
import cn.ac.fage.accessmesh.access.grant.dto.req.SubPermAllowedTypesReq;
import cn.ac.fage.accessmesh.access.grant.dto.resp.SubPermAllowedTypesResp;
import cn.ac.fage.accessmesh.access.grant.service.domain.AutoGrantInsightDomainService;
import cn.ac.fage.accessmesh.access.resource.dto.req.ResourceResolveRequest;
import cn.ac.fage.accessmesh.access.grant.dto.req.RolePermissionListReq;
import cn.ac.fage.accessmesh.perm.common.dto.resp.RolePermissionItemResp;
import cn.ac.fage.accessmesh.access.role.entity.AbstractRole;
import cn.ac.fage.accessmesh.access.type.entity.OperationPermission;
import cn.ac.fage.accessmesh.access.rule.entity.PermissionCondition;
import cn.ac.fage.accessmesh.access.resource.entity.ResourceEntity;
import cn.ac.fage.accessmesh.access.grant.entity.RoleResourcePermission;
import cn.ac.fage.accessmesh.access.grant.enums.GrantSource;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.type.service.domain.OperationPermissionDomainService;
import cn.ac.fage.accessmesh.access.grant.mapper.RoleResourcePermissionMapper;
import cn.ac.fage.accessmesh.access.type.enums.ResourceTypeCode;
import cn.ac.fage.accessmesh.access.grant.service.PermissionGrantAppService;
import cn.ac.fage.accessmesh.access.infrastructure.PermissionChange;
import cn.ac.fage.accessmesh.access.infrastructure.PermissionChangeContext;
import cn.ac.fage.accessmesh.access.infrastructure.util.OperatorContext;
import cn.ac.fage.accessmesh.access.infrastructure.util.PermissionConstants;
import cn.ac.fage.accessmesh.access.engine.util.ScopeModeSupport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import cn.ac.fage.accessmesh.access.grant.service.domain.PermissionGrantPlanDomainService;
import cn.ac.fage.accessmesh.access.grant.service.domain.AutoGrantMaterializationDomainService;
import cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceEntityDomainService;
import cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConditionDomainService;

/**
 * 权限授予服务实现类
 * <p>
 * 提供角色权限的查询（list）与聚合授予（apply-grant-plan 唯一写入口，记录级 plan 单事务原子）。
 * 实现严格的授权传递安全校验：操作者必须拥有canGrant=true的权限才能授权给他人。
 * 使用批量解析优化性能，避免N+1查询问题。
 * 通过 @PermissionChange afterCommit 统一执行缓存失效和失效广播，确保数据一致性。
 * </p>
 */
@Service
public class PermissionGrantAppServiceImpl implements PermissionGrantAppService {
    private final cn.ac.fage.accessmesh.access.resource.service.domain.ResourceAssociationDomainService associations;

    private static final Logger log = LoggerFactory.getLogger(PermissionGrantAppServiceImpl.class);

    private final OperationPermissionDomainService operationPermissionDomainService;
    private final RoleResourcePermissionMapper rolePermMapper;
    private final PermissionGrantPlanDomainService permissionGrantPlanDomainService;
    private final TypeResolutionService typeResolutionService;
    private final QueryGate queryGate;
    private final SubjectDomainService subjectDomainService;
    private final PermissionConditionDomainService conditionDomainService;
    private final ResourceEntityDomainService resourceEntityDomainService;
    private final TreeWriteLockSupport treeWriteLockSupport;
    private final AutoGrantMaterializationDomainService autoGrantMaterializationDomainService;
    private final AutoGrantInsightDomainService autoGrantInsightDomainService;
    private final cn.ac.fage.accessmesh.access.grant.service.domain.RoleGrantVersionDomainService roleGrantVersionDomainService;

    public PermissionGrantAppServiceImpl(OperationPermissionDomainService operationPermissionDomainService,
                                      RoleResourcePermissionMapper rolePermMapper,
                                      PermissionConditionDomainService conditionDomainService,
                                      PermissionGrantPlanDomainService permissionGrantPlanDomainService,
                                      TypeResolutionService typeResolutionService,
                                      QueryGate queryGate,
                                      SubjectDomainService subjectDomainService,
                                      ResourceEntityDomainService resourceEntityDomainService,
                                      TreeWriteLockSupport treeWriteLockSupport,
                                      AutoGrantMaterializationDomainService autoGrantMaterializationDomainService,
                                      AutoGrantInsightDomainService autoGrantInsightDomainService,
                                      cn.ac.fage.accessmesh.access.resource.service.domain.ResourceAssociationDomainService associations,
                                      cn.ac.fage.accessmesh.access.grant.service.domain.RoleGrantVersionDomainService roleGrantVersionDomainService) {
        this.associations = associations;
        this.operationPermissionDomainService = operationPermissionDomainService;
        this.rolePermMapper = rolePermMapper;
        this.permissionGrantPlanDomainService = permissionGrantPlanDomainService;
        this.typeResolutionService = typeResolutionService;
        this.queryGate = queryGate;
        this.subjectDomainService = subjectDomainService;
        this.conditionDomainService = conditionDomainService;
        this.resourceEntityDomainService = resourceEntityDomainService;
        this.treeWriteLockSupport = treeWriteLockSupport;
        this.autoGrantMaterializationDomainService = autoGrantMaterializationDomainService;
        this.autoGrantInsightDomainService = autoGrantInsightDomainService;
        this.roleGrantVersionDomainService = roleGrantVersionDomainService;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @PermissionChange
    public cn.ac.fage.accessmesh.perm.common.dto.resp.RolePermissionItemsResp applyGrantPlan(
            Long tenantId, ApplyGrantPlanReq req) {
        Long roleId = typeResolutionService.resolveRoleId(
            tenantId, req.roleTypeCode(), req.roleExternalId(), req.domainCode());
        if (roleId == null) {
            throw biz(AccessErrorCode.ROLE_NOT_FOUND);
        }
        Long operatorId = OperatorContext.getOperatorId();
        if (!queryGate.hasPermissionByCode(tenantId, operatorId, ResourceTypeCode.ROLE,
            String.valueOf(roleId), OperationCode.MANAGE)) {
            throw new SecurityException("Permission denied: MANAGE on ROLE:" + roleId);
        }

        // M4 共同串行边界（T-PERM-072）：读取被改授权与推导输入（prevalidate 起）之前取得
        // RESOURCE_ENTITY 树写锁，与 manifest 编译/资源/类型/操作/角色删除写路径共持同一锁；
        // 本入口不持更高序树锁。门禁与角色有效性分工：门禁读非推导输入、置于锁前（未授权
        // 请求不得持有租户级写锁）；角色有效性是写入守卫、必须在锁内读取——角色删除在同一把
        // 锁内回收全部授权行，锁外旧读会让「校验通过→角色删除提交→继续写入」交错留下指向
        // 已删角色的有效 MANUAL 行（守卫查询与写同锁，T-PERM-044 同款口径）
        treeWriteLockSupport.lockTreeWrites(tenantId, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        AbstractRole role = subjectDomainService.selectValidRoleById(tenantId, roleId);
        if (role == null) {
            throw biz(AccessErrorCode.ROLE_NOT_FOUND);
        }
        if (role.getStatus() != PermissionConstants.ENABLED_STATUS) {
            throw biz(AccessErrorCode.ROLE_DISABLED);
        }
        // 授权版本乐观并发控制（T-ACCESS-171）：条件递增在 RESOURCE_ENTITY 锁内、角色有效性复核之后、
        // 读取任何授权事实之前执行——期望版本与当前版本不一致即他人已提交变更，整批拒绝并回滚；
        // 先于 prevalidate，陈旧授权页不触发任何校验副作用（如内联条件物化）
        roleGrantVersionDomainService.incrementIfCurrent(tenantId, roleId, req.expectedGrantVersion());
        PermissionGrantPlanDomainService.PreparedGrantPlan prepared =
            permissionGrantPlanDomainService.prevalidate(
                tenantId, operatorId, roleId, req.domainCode(), req.plan());

        permissionGrantPlanDomainService.apply(prepared);
        // 显式授权授/撤/改条件触发面（§7）：同事务完整重算该角色 AUTO_DEP 并 diff 落库。
        // INLINE 候选传入物化统一回收：apply 内 T-PERM-048 既有回收先行（AUTO_DEP 派生引用
        // 仍在时被引用计数挡住，安全），物化重算释放派生引用后此处按引用归零补回收（幂等）
        autoGrantMaterializationDomainService.recompute(tenantId, Set.of(roleId), prepared.inlineRecycleCandidates());
        PermissionChangeContext.markRoles(tenantId, roleId);

        List<RoleResourcePermission> allPermissions = rolePermMapper
            .selectValidByRoleId(tenantId, roleId);
        log.info("IAM_AUDIT tenantId={} operatorId={} action=GRANT_PLAN_APPLY roleId={} creates={} updates={} removes={} totalPermissions={}",
            tenantId, operatorId, roleId,
            req.plan() == null ? 0 : req.plan().createItems().size(),
            req.plan() == null ? 0 : req.plan().updateItems().size(),
            req.plan() == null ? 0 : req.plan().removeIds().size(),
            allPermissions.size());
        return new cn.ac.fage.accessmesh.perm.common.dto.resp.RolePermissionItemsResp(
            toItemRespList(tenantId, allPermissions),
            roleGrantVersionDomainService.currentVersion(tenantId, roleId));
    }

    /**
     * 授撤影响预览（T-PERM-073，契约 §11.4.1；T-ACCESS-174 预览请求解耦 + 生效集合段）。
     * <p>门禁分档（2026-12-09 拍板）：空 plan 为纯读形态（授权矩阵生效视图），放行 ROLE:VIEW；
     * 携带计划变更保持 ROLE:MANAGE 与保存同源。角色启用校验两种形态同口径（授权页主体树仅启用
     * 角色，停用角色不可达）。计算经 {@link AutoGrantInsightDomainService#previewGrantPlan}
     * （纯准备 + 三次共享推导 + 生效集合投影）。REPEATABLE_READ 只读事务提供单次一致视图；
     * 预览不取写锁、不写任何数据——预览仅供参考（advisory），保存按最新事实重算（M5 定案）。</p>
     */
    @Override
    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public GrantPlanPreviewResp previewGrantPlan(Long tenantId, PreviewGrantPlanReq req) {
        Long roleId = typeResolutionService.resolveRoleId(
            tenantId, req.request().roleTypeCode(), req.request().roleExternalId(), req.request().domainCode());
        if (roleId == null) {
            throw biz(AccessErrorCode.ROLE_NOT_FOUND);
        }
        Long operatorId = OperatorContext.getOperatorId();
        // 空 plan（纯读形态，矩阵生效视图）放行 ROLE:VIEW；携带计划变更保持 ROLE:MANAGE（T-ACCESS-174）
        String gateOperation = req.request().hasPlanChanges()
            ? OperationCode.MANAGE : OperationCode.VIEW;
        if (!queryGate.hasPermissionByCode(tenantId, operatorId, ResourceTypeCode.ROLE,
            String.valueOf(roleId), gateOperation)) {
            throw new SecurityException("Permission denied: " + gateOperation + " on ROLE:" + roleId);
        }
        AbstractRole role = subjectDomainService.selectValidRoleById(tenantId, roleId);
        if (role == null) {
            throw biz(AccessErrorCode.ROLE_NOT_FOUND);
        }
        if (role.getStatus() != PermissionConstants.ENABLED_STATUS) {
            throw biz(AccessErrorCode.ROLE_DISABLED);
        }
        return autoGrantInsightDomainService.previewGrantPlan(tenantId, operatorId, roleId,
            req.request().domainCode(), req.request().plan(), req.resolvedMaxItems(),
            req.resolvedEffectiveResourceTypeCode(), req.resolvedIncludeImpact(), req.resolvedIncludeEffective());
    }

    /**
     * 查询角色权限列表
     * <p>
     * 执行操作者授权校验（对角色拥有VIEW权限）。
     * 使用批量加载避免N+1查询（资源实体、操作权限、条件）。
     * </p>
     *
     * @param tenantId 租户ID
     * @param req      权限列表查询请求，包含角色标识
     * @return 权限项列表与当前授权版本，无权限时返回空列表
     */
    @Override
    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public cn.ac.fage.accessmesh.perm.common.dto.resp.RolePermissionItemsResp listPermissions(
            Long tenantId, RolePermissionListReq req) {
        Long roleId = typeResolutionService.resolveRoleId(
            tenantId, req.roleTypeCode(), req.roleExternalId(), req.domainCode()
        );
        if (roleId == null) {
            return new cn.ac.fage.accessmesh.perm.common.dto.resp.RolePermissionItemsResp(List.of(), 0L);
        }

        // 操作者授权校验 - 需要VIEW权限
        Long operatorId = OperatorContext.getOperatorId();
        if (!queryGate.hasPermissionByCode(tenantId, operatorId, ResourceTypeCode.ROLE, String.valueOf(roleId), OperationCode.VIEW)) {
            return new cn.ac.fage.accessmesh.perm.common.dto.resp.RolePermissionItemsResp(List.of(), 0L);
        }

        // 条目与版本须取自同一快照（REPEATABLE READ）：READ COMMITTED 下两条语句各取各的快照，
        // 并发保存提交后会拼出「旧条目 + 新版本」的响应，授权页据此回传 expectedGrantVersion
        // 即静默覆写他人刚保存的授权
        return new cn.ac.fage.accessmesh.perm.common.dto.resp.RolePermissionItemsResp(
            selectPermissionItems(tenantId, req, roleId),
            roleGrantVersionDomainService.currentVersion(tenantId, roleId));
    }

    /**
     * 按请求筛选角色权限条目：类型过滤下沉 Mapper（T-PERM-040），子权限按 depend_on 挂父。
     */
    private List<RolePermissionItemResp> selectPermissionItems(Long tenantId, RolePermissionListReq req, Long roleId) {
        List<RoleResourcePermission> selectedPerms;
        if (req.resourceTypeCode() != null && !req.resourceTypeCode().isBlank()) {
            // 类型过滤下沉 Mapper（T-PERM-040）：主权限专用查询（depend_on IS NULL + 类型匹配），
            // 子权限按 depend_on 批量挂父——SQL 层同时过滤 abstract_role_id，满足契约 §6.4
            // 双重约束（depend_on ∈ 主权限集合 且同角色）；子权限可能跨类型不按自身类型过滤
            Integer resourceType = typeResolutionService.resolveTypeValue(
                tenantId, "resource_type", req.resourceTypeCode());
            if (resourceType == null) {
                return List.of();
            }
            List<RoleResourcePermission> mains = rolePermMapper
                .selectValidMainByRoleIdAndResourceType(tenantId, roleId, resourceType);
            if (mains.isEmpty()) {
                return List.of();
            }
            Set<Long> mainIds = mains.stream()
                .map(RoleResourcePermission::getId)
                .collect(Collectors.toSet());
            List<RoleResourcePermission> children = rolePermMapper
                .selectValidByRoleIdAndDependIds(tenantId, roleId, mainIds);
            // childCount 计数源 = 主权限 + 其全部直接子权限（父必须顶层，无孙代）
            List<RoleResourcePermission> mainsWithChildren = new ArrayList<>(mains);
            mainsWithChildren.addAll(children);
            selectedPerms = req.shouldIncludeChildren() ? mainsWithChildren : mains;
            return toItemRespList(tenantId, selectedPerms, mainsWithChildren);
        }
        List<RoleResourcePermission> allPerms = rolePermMapper.selectValidByRoleId(tenantId, roleId);
        selectedPerms = req.shouldIncludeChildren() ? allPerms
            : allPerms.stream()
                .filter(permission -> permission.getDependOn() == null)
                .toList();
        return toItemRespList(tenantId, selectedPerms, allPerms);
    }

    /**
     * 将权限实体列表转换为响应对象列表
     * <p>
     * 使用批量加载避免N+1查询：
     * 1. 批量加载资源实体
     * 2. 批量加载操作权限
     * 3. 批量加载权限条件
     * 4. 批量解析资源类型编码
     * </p>
     *
     * @param tenantId 租户ID
     * @param perms    权限实体列表
     * @return 权限项响应列表
     */
    private List<RolePermissionItemResp> toItemRespList(Long tenantId, List<RoleResourcePermission> perms) {
        return toItemRespList(tenantId, perms, perms);
    }

    private List<RolePermissionItemResp> toItemRespList(Long tenantId,
                                                        List<RoleResourcePermission> perms,
                                                        List<RoleResourcePermission> allRolePermissions) {
        if (perms.isEmpty()) {
            return List.of();
        }
        // 批量加载资源实体避免N+1查询
        Set<Long> resourceIds = perms.stream()
            .map(RoleResourcePermission::getResourceEntityId)
            .filter(java.util.Objects::nonNull)
            .collect(java.util.stream.Collectors.toSet());
        Map<Long, ResourceEntity> resourceMap = resourceIds.isEmpty() ? Map.of() :
            batchLoadResources(tenantId, resourceIds);

        // 批量加载权限条件避免N+1查询
        Set<Long> conditionIds = perms.stream()
            .map(RoleResourcePermission::getConditionId)
            .filter(java.util.Objects::nonNull)
            .collect(java.util.stream.Collectors.toSet());
        Map<Long, PermissionCondition> conditionMap = conditionIds.isEmpty() ? Map.of() :
            conditionDomainService.selectValidConditionsByIdsNoTenant(conditionIds).stream()
                .collect(java.util.stream.Collectors.toMap(PermissionCondition::getId, Function.identity()));

        // 批量解析资源类型编码（避免N+1）
        Set<Integer> resourceTypeValues = perms.stream()
            .map(RoleResourcePermission::getResourceType)
            .filter(java.util.Objects::nonNull)
            .collect(java.util.stream.Collectors.toSet());
        Map<Integer, String> resourceTypeCodeMap = typeResolutionService.batchResolveTypeCodes(tenantId, "resource_type", resourceTypeValues);
        Map<Long, OperationPermission> operationById = loadOperationsById(tenantId, perms);
        Map<Long, Long> childCountByParentId = allRolePermissions.stream()
            .map(RoleResourcePermission::getDependOn)
            .filter(Objects::nonNull)
            .collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));

        return perms.stream().map(perm -> {
            ResourceEntity resource = perm.getResourceEntityId() == null ? null : resourceMap.get(perm.getResourceEntityId());
            OperationPermission operation = perm.getOperationPermissionId() == null ? null
                : operationById.get(perm.getOperationPermissionId());
            String resourceTypeCode = resourceTypeCodeMap.get(perm.getResourceType());
            PermissionCondition condition = perm.getConditionId() == null ? null : conditionMap.get(perm.getConditionId());
            return new RolePermissionItemResp(
                perm.getId(),
                resourceTypeCode,
                resource == null ? null : resource.getCode(),
                resource == null ? null : resource.getCodeType(),
                resource == null ? null : resource.getName(),
                perm.getOperationPermissionId(),
                operation == null ? null : operation.getCode(),
                perm.getCanGrant(),
                condition == null ? null : condition.getCode(),
                ScopeModeSupport.fromScopeAll(perm.getScopeAll()),
                perm.getDependOn(),
                perm.getGrantSource() == null ? GrantSource.MANUAL.getValue() : perm.getGrantSource(),
                perm.getCreatedAt(),
                childCountByParentId.getOrDefault(perm.getId(), 0L)
            );
        }).toList();
    }

    /**
     * 按授权行引用的操作 ID 批量加载操作定义并以主键索引（一行一操作，T-ACCESS-172）。
     */
    private Map<Long, OperationPermission> loadOperationsById(Long tenantId, List<RoleResourcePermission> perms) {
        Set<Long> operationIds = perms.stream()
            .map(RoleResourcePermission::getOperationPermissionId)
            .filter(Objects::nonNull)
            .collect(java.util.stream.Collectors.toSet());
        if (operationIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, OperationPermission> result = new LinkedHashMap<>();
        for (OperationPermission operation : operationPermissionDomainService.selectValidByIds(tenantId, operationIds)) {
            result.put(operation.getId(), operation);
        }
        return result;
    }

    /**
     * 子权限允许类型只读查询（总册 §11.5）
     * <p>
     * 门禁：目标角色 ROLE:VIEW 实例级——resolveRoleId 失败明确抛 20001（本接口无
     * 「空列表即自然结果」语义，避免前端把角色不存在误判为 ALLOW_NONE）；无 VIEW
     * 抛 SecurityException 走统一访问拒绝（区别于 §6.4 list 的失败返回空列表）。
     * 策略结果由 {@code resolveSubPermissionPolicy} 直接映射（读写同源，禁止本层
     * 另行编写 SUB_PERM 判断）。
     * </p>
     */
    @Override
    @Transactional(readOnly = true)
    public SubPermAllowedTypesResp subPermAllowedTypes(Long tenantId, SubPermAllowedTypesReq req) {
        Long roleId = typeResolutionService.resolveRoleId(
            tenantId, req.roleTypeCode(), req.roleExternalId(), req.domainCode());
        if (roleId == null) {
            throw biz(AccessErrorCode.ROLE_NOT_FOUND);
        }
        Long operatorId = OperatorContext.getOperatorId();
        if (!queryGate.hasPermissionByCode(tenantId, operatorId, ResourceTypeCode.ROLE,
            String.valueOf(roleId), OperationCode.VIEW)) {
            throw new SecurityException("Permission denied: VIEW on ROLE:" + roleId);
        }
        PermissionGrantPlanDomainService.SubPermissionPolicy policy =
            permissionGrantPlanDomainService.resolveSubPermissionPolicy(tenantId, req.parentResourceTypeCode());
        if (policy.mode() != PermissionGrantPlanDomainService.SubPermissionPolicy.Mode.ALLOW_NONE) {
            var parent = req.parentResourceCode() == null ? null : new cn.ac.fage.accessmesh.perm.common.dto.req.ResourceKeyReq(
                req.parentResourceTypeCode(), req.parentResourceCode(), req.parentCodeType());
            var candidates = associations.candidateTypes(tenantId, req.parentResourceTypeCode(), parent);
            if (!candidates.excludedCodes().isEmpty()) {
                List<String> allowed = policy.allowedTypeCodes().stream()
                    .filter(code -> candidates.excludedCodes().stream().noneMatch(code::equalsIgnoreCase))
                    .sorted()
                    .toList();
                policy = new PermissionGrantPlanDomainService.SubPermissionPolicy(
                    allowed.isEmpty() ? PermissionGrantPlanDomainService.SubPermissionPolicy.Mode.ALLOW_NONE
                        : PermissionGrantPlanDomainService.SubPermissionPolicy.Mode.ALLOW_LIST,
                    allowed.isEmpty() ? "ASSOCIATION_NOT_AVAILABLE" : null, allowed);
            }
        }
        return new SubPermAllowedTypesResp(
            req.parentResourceTypeCode(),
            policy.mode().name(),
            policy.reason(),
            policy.mode() == PermissionGrantPlanDomainService.SubPermissionPolicy.Mode.ALLOW_LIST
                ? policy.allowedTypeCodes() : List.of());
    }

    private BizException biz(AccessErrorCode errorCode) {
        return new BizException(errorCode.getCode(), errorCode.getMessage());
    }

    // ===== 私有批量加载方法 =====

    /**
     * 批量加载资源实体
     */
    private Map<Long, ResourceEntity> batchLoadResources(Long tenantId, Set<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return Collections.emptyMap();
        }
        return resourceEntityDomainService.selectValidByIds(tenantId, ids)
            .stream().collect(Collectors.toMap(ResourceEntity::getId, r -> r, (a, b) -> a));
    }
}
