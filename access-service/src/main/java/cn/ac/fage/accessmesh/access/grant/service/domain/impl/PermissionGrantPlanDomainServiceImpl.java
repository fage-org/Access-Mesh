package cn.ac.fage.accessmesh.access.grant.service.domain.impl;

import cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.access.grant.dto.req.ApplyGrantPlanReq;
import cn.ac.fage.accessmesh.access.grant.entity.RoleResourcePermission;
import cn.ac.fage.accessmesh.access.grant.mapper.RoleResourcePermissionMapper;
import cn.ac.fage.accessmesh.access.grant.service.domain.PermissionGrantDomainService;
import cn.ac.fage.accessmesh.access.grant.service.domain.PermissionGrantPlanDomainService;
import cn.ac.fage.accessmesh.access.grant.service.domain.RoleGrantVersionDomainService;
import cn.ac.fage.accessmesh.access.grant.util.DatabaseExceptionSupport;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceAssociationDomainService;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceEntityDomainService;
import cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConditionDomainService;
import cn.ac.fage.accessmesh.access.type.entity.TypeDefinition;
import cn.ac.fage.accessmesh.access.type.enums.ResourceTypeCode;
import cn.ac.fage.accessmesh.access.type.service.domain.OperationPermissionDomainService;
import cn.ac.fage.accessmesh.access.type.service.domain.ResourceTypeRelationDomainService;
import cn.ac.fage.accessmesh.access.type.service.domain.TypeDefinitionDomainService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 聚合授权计划领域实现：先一次性解析并校验完整计划，再执行记录级变更。
 * <p>
 * 预检管线 {@link #prepare} 编排四个独立包私有组件（各自仅注入最小必要依赖，物理隔离职责）：
 * {@link PlanStructureValidator 结构校验}（零依赖，只读请求本身）、
 * {@link PlanAssembler 解析装配}（装载既有行、解析身份与定义、编译内联条件、构建计划行）、
 * {@link PlanRuleGuard 规则守卫}（对已装载事实的拒绝判定）与
 * {@link DelegationVerifier 委托校验}（仅依赖 {@link PermissionGrantDomainService}）。
 * 内联条件是授权行自己的 CEL 表达式（T-ACCESS-175）：计划行在装配阶段即带上规范化表达式、哈希与
 * 可下发位，预览与保存共用同一份行，不再有假模板行、负数合成 ID 与孤儿回收。
 * </p>
 */
@Service
public class PermissionGrantPlanDomainServiceImpl implements PermissionGrantPlanDomainService {

    private final TypeResolutionService typeResolutionService;
    private final PermissionGrantDomainService permissionGrantDomainService;
    private final RoleResourcePermissionMapper rolePermissionMapper;
    private final TypeDefinitionDomainService typeDefinitionDomainService;
    private final ResourceTypeRelationDomainService resourceTypeRelationDomainService;
    private final RoleGrantVersionDomainService roleGrantVersionDomainService;

    private final PlanStructureValidator structureValidator;
    private final PlanAssembler planAssembler;
    private final PlanRuleGuard planRuleGuard;
    private final DelegationVerifier delegationVerifier;

    public PermissionGrantPlanDomainServiceImpl(
            TypeResolutionService typeResolutionService,
            PermissionGrantDomainService permissionGrantDomainService,
            PermissionConditionDomainService conditionDomainService,
            RoleResourcePermissionMapper rolePermissionMapper,
            ResourceEntityDomainService resourceEntityDomainService,
            OperationPermissionDomainService operationPermissionDomainService,
            TypeDefinitionDomainService typeDefinitionDomainService,
            ResourceTypeRelationDomainService resourceTypeRelationDomainService,
            SubjectDomainService subjectDomainService,
            ResourceAssociationDomainService associations,
            RoleGrantVersionDomainService roleGrantVersionDomainService) {
        this.typeResolutionService = typeResolutionService;
        this.permissionGrantDomainService = permissionGrantDomainService;
        this.rolePermissionMapper = rolePermissionMapper;
        this.typeDefinitionDomainService = typeDefinitionDomainService;
        this.resourceTypeRelationDomainService = resourceTypeRelationDomainService;
        this.roleGrantVersionDomainService = roleGrantVersionDomainService;

        this.structureValidator = new PlanStructureValidator();
        this.planAssembler = new PlanAssembler(typeResolutionService, permissionGrantDomainService,
            conditionDomainService, rolePermissionMapper, resourceEntityDomainService, operationPermissionDomainService);
        this.planRuleGuard = new PlanRuleGuard(typeResolutionService, permissionGrantDomainService,
            rolePermissionMapper, typeDefinitionDomainService, resourceTypeRelationDomainService,
            subjectDomainService, associations);
        this.delegationVerifier = new DelegationVerifier(permissionGrantDomainService);
    }

    /** 保存专用预检：与 {@link #prepare} 同源校验，内联条件已在计划行上，无需再物化。 */
    @Override
    public PreparedGrantPlan prevalidate(Long tenantId, Long subjectId, Long roleId, String domainCode,
                                         ApplyGrantPlanReq.GrantPlan plan) {
        return prepare(tenantId, subjectId, roleId, domainCode, plan).toPrepared();
    }

    /**
     * 授权计划预检管线（保存与预览共用）：按预检阶段顺序编排四个独立组件的步骤。任一步骤拒绝即抛出
     * 该步骤的错误码，后续步骤不再执行；阶段内容、顺序与错误码见引擎实现「预检阶段顺序」表与契约 §11.4。
     */
    @Override
    public PermissionGrantPlanDomainService.PlannedGrantPlan prepare(Long tenantId, Long subjectId, Long roleId,
                                                                     String domainCode,
                                                                     ApplyGrantPlanReq.GrantPlan plan) {
        GrantPlanContext ctx = new GrantPlanContext(tenantId, subjectId, roleId, domainCode, plan);
        structureValidator.validatePlanShape(ctx);
        planAssembler.loadExistingRows(ctx);
        planRuleGuard.assertTouchedRowsEditable(ctx);
        planRuleGuard.validateCreateItemRules(ctx);
        planAssembler.resolveIdentities(ctx);
        planAssembler.buildCreates(ctx);
        planRuleGuard.assertUniquenessAndSubPermissions(ctx);
        planAssembler.resolveUpdateDefinitions(ctx);
        planAssembler.buildUpdates(ctx);
        delegationVerifier.check(ctx);
        return planAssembler.toPlannedPlan(ctx);
    }

    // ----------------------------------------------------------------------
    // 子权限类型策略（公开解析入口，规则守卫与外部调用共用）
    // ----------------------------------------------------------------------

    /**
     * 子权限允许类型策略唯一解析入口（T-ACCESS-169）：
     * 从 {@code resource_type_relation} 合并读取该父类型的 {@code ASSOCIATION_PARENT} 与 {@code SUB_PERM_CHILD}，
     * 取消通配 {@code *}（{@code ALLOW_ALL}），不按业务域分叉；读写同源。
     *
     * @throws cn.ac.fage.accessmesh.common.exception.BizException parentResourceTypeCode 资源类型不存在（20007）
     */
    @Override
    public SubPermissionPolicy resolveSubPermissionPolicy(Long tenantId, String parentResourceTypeCode) {
        String normalized = parentResourceTypeCode == null ? null : parentResourceTypeCode.trim().toUpperCase(Locale.ROOT);
        if (normalized == null || normalized.isEmpty()) {
            throw GrantPlanContext.biz(AccessErrorCode.RESOURCE_TYPE_NOT_FOUND,
                "parentResourceTypeCode not found: " + parentResourceTypeCode);
        }
        List<TypeDefinition> matched = typeDefinitionDomainService.selectResourceTypesByCodes(tenantId, Set.of(normalized));
        if (matched.isEmpty()) {
            throw GrantPlanContext.biz(AccessErrorCode.RESOURCE_TYPE_NOT_FOUND,
                "parentResourceTypeCode not found: " + parentResourceTypeCode);
        }
        TypeDefinition parentType = matched.getFirst();
        List<String> allowed = resourceTypeRelationDomainService
            .findChildTypeCodesByParentTypeIds(tenantId, Set.of(parentType.getId()), null)
            .getOrDefault(parentType.getId(), List.of());
        return GrantPlanContext.toSubPermissionPolicy(allowed);
    }

    // ----------------------------------------------------------------------
    // 落库
    // ----------------------------------------------------------------------

    @Override
    public void apply(PreparedGrantPlan plan) {
        LocalDateTime now = LocalDateTime.now();
        if (!plan.removes().isEmpty()) {
            int affected = rolePermissionMapper.softDeleteBatch(plan.tenantId(), plan.removes(), now);
            if (affected != plan.removes().size()) {
                throw GrantPlanContext.biz(AccessErrorCode.PERMISSION_NOT_FOUND);
            }
            rolePermissionMapper.cascadeSoftDeleteChildren(plan.tenantId(), plan.removes(), now);
        }
        for (RoleResourcePermission update : plan.updates()) {
            if (rolePermissionMapper.updateGrantAttributes(
                plan.tenantId(), plan.roleId(), update.getId(), update.getCanGrant(),
                update.getConditionId(), update.getInlineCondition(), update.getInlineConditionHash(),
                update.getInlineGatewayEvaluable(), update.getUpdatedAt()) != 1) {
                throw GrantPlanContext.biz(AccessErrorCode.PERMISSION_NOT_FOUND);
            }
        }
        for (PreparedCreate create : plan.creates()) {
            insertOne(create.permission());
            if (!create.children().isEmpty()) {
                for (RoleResourcePermission child : create.children()) {
                    child.setDependOn(create.permission().getId());
                }
                insertBatch(create.children());
            }
        }
    }

    @Override
    public void seedGrants(Long tenantId, Long roleId, List<RoleResourcePermission> grants) {
        if (grants == null || grants.isEmpty()) {
            return;
        }
        Integer apiType = typeResolutionService.resolveTypeValue(tenantId, "resource_type", ResourceTypeCode.API);
        if (apiType != null && grants.stream().anyMatch(row -> apiType.equals(row.getResourceType()))) {
            GrantPlanContext.rejectApiGrant(ResourceTypeCode.API);
        }
        List<RoleResourcePermission> existing = rolePermissionMapper.selectValidByRoleIds(tenantId, Set.of(roleId));
        // 幂等 insert-if-absent：同身份键（对齐 uk_role_resource_permission 身份列）种子行跳过；
        // 双向去重——与既有有效行重复、或本批内部重复，均只留首行
        Set<SeedIdentity> occupied = existing.stream().map(SeedIdentity::of)
            .collect(Collectors.toCollection(HashSet::new));
        List<RoleResourcePermission> toInsert = grants.stream()
            .filter(grant -> occupied.add(SeedIdentity.of(grant)))
            .toList();
        if (toInsert.isEmpty()) {
            return;
        }
        permissionGrantDomainService.validateSingleManualGrants(existing, toInsert, Set.of());
        toInsert.forEach(permissionGrantDomainService::validateGrantAttributes);
        List<PreparedCreate> creates = toInsert.stream()
            .map(grant -> new PreparedCreate(grant, List.of()))
            .toList();
        apply(new PreparedGrantPlan(tenantId, roleId, creates, List.of(), List.of(), Set.of()));
        // 种子行落库同事务递增角色授权版本（T-ACCESS-171）：固定图补种与类型授权根变更都是改权事实；
        // 上方幂等跳过（toInsert 为空）的路径不递增
        roleGrantVersionDomainService.incrementAll(tenantId, Set.of(roleId));
    }

    /** 种子身份键（uk_role_resource_permission 身份列；不含可变属性 condition_id/can_grant） */
    private record SeedIdentity(Long resourceEntityId, Integer resourceType, Long operationPermissionId, Long dependOn,
                                boolean scopeAll, String grantSource) {
        static SeedIdentity of(RoleResourcePermission p) {
            return new SeedIdentity(p.getResourceEntityId(), p.getResourceType(), p.getOperationPermissionId(),
                p.getDependOn(), Boolean.TRUE.equals(p.getScopeAll()), p.getGrantSource());
        }
    }

    private void insertOne(RoleResourcePermission permission) {
        try {
            if (rolePermissionMapper.insert(permission) != 1) {
                throw GrantPlanContext.biz(AccessErrorCode.PERMISSION_NOT_FOUND,
                    "Permission create did not affect exactly one row");
            }
        } catch (DataIntegrityViolationException exception) {
            throw translateUniqueViolation(exception);
        }
    }

    private void insertBatch(List<RoleResourcePermission> permissions) {
        try {
            if (rolePermissionMapper.insertBatch(permissions) != permissions.size()) {
                throw GrantPlanContext.biz(AccessErrorCode.PERMISSION_NOT_FOUND,
                    "Permission create count does not match the plan");
            }
        } catch (DataIntegrityViolationException exception) {
            throw translateUniqueViolation(exception);
        }
    }

    private static RuntimeException translateUniqueViolation(DataIntegrityViolationException exception) {
        if (DatabaseExceptionSupport.isUniqueViolation(exception,
            "uk_role_resource_permission_manual_direct", "uk_role_resource_permission")) {
            return GrantPlanContext.biz(AccessErrorCode.DIRECT_PERMISSION_CONFLICT);
        }
        return exception;
    }
}
