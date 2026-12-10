package cn.ac.fage.accessmesh.access.grant.service.domain.impl;

import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.access.grant.dto.req.ApplyGrantPlanReq;
import cn.ac.fage.accessmesh.access.grant.entity.RoleResourcePermission;
import cn.ac.fage.accessmesh.access.grant.enums.GrantSource;
import cn.ac.fage.accessmesh.access.grant.mapper.RoleResourcePermissionMapper;
import cn.ac.fage.accessmesh.access.grant.service.domain.PermissionGrantDomainService;
import cn.ac.fage.accessmesh.access.grant.service.domain.PermissionGrantPlanDomainService;
import cn.ac.fage.accessmesh.access.grant.service.domain.PermissionGrantPlanDomainService.PreparedCreate;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.resource.dto.req.ResourceResolveKey;
import cn.ac.fage.accessmesh.access.resource.dto.req.ResourceResolveRequest;
import cn.ac.fage.accessmesh.access.resource.entity.ResourceEntity;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceEntityDomainService;
import cn.ac.fage.accessmesh.access.rule.entity.PermissionCondition;
import cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConditionDomainService;
import cn.ac.fage.accessmesh.access.type.entity.OperationPermission;
import cn.ac.fage.accessmesh.access.type.service.domain.OperationPermissionDomainService;
import cn.ac.fage.accessmesh.perm.common.cel.CompiledCelCondition;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 授权计划预检组件二（包私有）：解析装配。
 * <p>
 * 仅持有装载既有行、解析身份/定义、编译内联条件与构建计划行所需的 6 个最小依赖，
 * 不接触角色/子权限策略/关联绑定/版本等守卫或落库依赖。
 * </p>
 */
final class PlanAssembler {

    private final TypeResolutionService typeResolutionService;
    private final PermissionGrantDomainService permissionGrantDomainService;
    private final PermissionConditionDomainService conditionDomainService;
    private final RoleResourcePermissionMapper rolePermissionMapper;
    private final ResourceEntityDomainService resourceEntityDomainService;
    private final OperationPermissionDomainService operationPermissionDomainService;

    PlanAssembler(TypeResolutionService typeResolutionService,
                  PermissionGrantDomainService permissionGrantDomainService,
                  PermissionConditionDomainService conditionDomainService,
                  RoleResourcePermissionMapper rolePermissionMapper,
                  ResourceEntityDomainService resourceEntityDomainService,
                  OperationPermissionDomainService operationPermissionDomainService) {
        this.typeResolutionService = typeResolutionService;
        this.permissionGrantDomainService = permissionGrantDomainService;
        this.conditionDomainService = conditionDomainService;
        this.rolePermissionMapper = rolePermissionMapper;
        this.resourceEntityDomainService = resourceEntityDomainService;
        this.operationPermissionDomainService = operationPermissionDomainService;
    }

    /** 阶段 2 装载：角色现有授权行，后续步骤按 id 取用。 */
    void loadExistingRows(GrantPlanContext ctx) {
        ctx.existingPermissions = rolePermissionMapper.selectValidByRoleId(ctx.tenantId, ctx.roleId);
        ctx.existingById = ctx.existingPermissions.stream()
            .collect(Collectors.toMap(RoleResourcePermission::getId, Function.identity()));
    }

    /** 阶段 4 身份解析：资源类型值与资源实例、操作定义、公共条件（引用轨）、内联条件编译及现绑定条件。 */
    void resolveIdentities(GrantPlanContext ctx) {
        Set<String> resourceTypeCodes = ctx.allKeys.stream()
            .map(ApplyGrantPlanReq.GrantRecordKey::resourceTypeCode)
            .collect(Collectors.toCollection(LinkedHashSet::new));
        ctx.typeValues = typeResolutionService.batchResolveTypeValues(
            ctx.tenantId, "resource_type", resourceTypeCodes);
        for (String typeCode : resourceTypeCodes) {
            if (!ctx.typeValues.containsKey(typeCode)) {
                throw GrantPlanContext.biz(AccessErrorCode.RESOURCE_TYPE_NOT_FOUND,
                    "resourceTypeCode not found: " + typeCode);
            }
        }

        List<ResourceResolveRequest> resourceRequests = ctx.allKeys.stream()
            .filter(key -> !GrantPlanContext.isScopeAll(key))
            .map(key -> new ResourceResolveRequest(
                key.resourceTypeCode(), key.resourceCode(), key.codeType(), ctx.domainCode))
            .distinct()
            .toList();
        ctx.resourceIds = typeResolutionService
            .batchResolveResourceIds(ctx.tenantId, resourceRequests);

        // 被更新行的类型值（操作定义读取与委托键解析用；删除项与级联子权限不再参与读取——
        // 租户侧变更日志已随 T-ACCESS-164 移除，预检期无需为它们装配业务键）
        ctx.updateTypeValues = ctx.updateItems.stream()
            .map(item -> ctx.existingById.get(item.id()).getResourceType())
            .filter(Objects::nonNull).collect(Collectors.toSet());
        // 操作定义按类型集合读取（T-PERM-125）：新建项解析出的类型值加上述类型值。新建项的
        // 适用性判定与被更新行按操作 ID 反查操作码共用这一份结果；集合为空时不产生 SQL
        Set<Integer> operationTypeValues = new LinkedHashSet<>(ctx.typeValues.values());
        operationTypeValues.addAll(ctx.updateTypeValues);
        ctx.operations = operationPermissionDomainService
            .selectByTenantAndResourceTypes(ctx.tenantId, operationTypeValues);

        Set<String> conditionCodes = new LinkedHashSet<>();
        // 空白串按非空收集：仅精确空串表示清除（契约三态），空白串走 20006 存在性预检
        // fail-closed（create 轨同口径——validateKeyShapes 拒空白，不静默清除）
        ctx.allKeys.stream().map(ApplyGrantPlanReq.GrantRecordKey::conditionCode)
            .filter(code -> code != null && !code.isEmpty()).forEach(conditionCodes::add);
        ctx.updateItems.stream().map(ApplyGrantPlanReq.UpdateItem::conditionCode)
            .filter(code -> code != null && !code.isEmpty()).forEach(conditionCodes::add);
        ctx.conditionsByCode = new LinkedHashMap<>();
        if (!conditionCodes.isEmpty()) {
            for (PermissionCondition condition : conditionDomainService.selectValidConditionsByCodes(ctx.tenantId, conditionCodes)) {
                ctx.conditionsByCode.put(condition.getCode(), condition);
            }
        }
        for (String conditionCode : conditionCodes) {
            if (!ctx.conditionsByCode.containsKey(conditionCode)) {
                throw GrantPlanContext.biz(AccessErrorCode.CONDITION_NOT_FOUND,
                    "conditionCode not found: " + conditionCode);
            }
        }
        // 内联轨（T-ACCESS-175）：create 键携带的内联表达式在此编译（校验前移，2026-09-21 用户定案——
        // 纯准备即拒无效表达式，预览/保存同源），编译结果随后直接写进计划行；
        // 门禁随授权入口 ROLE:MANAGE 携带（定案②，本域不做条件写门禁）
        for (ApplyGrantPlanReq.CreateItem create : ctx.createItems) {
            for (ApplyGrantPlanReq.GrantRecordKey key : GrantPlanContext.withChildren(create)) {
                if (key.inlineCondition() != null) {
                    ctx.inlineByCreateKey.computeIfAbsent(key,
                        inlineKey -> compileInline(inlineKey.inlineCondition()));
                }
            }
        }

        // 被更新行的现绑定公共条件批量装载（预览改前渲染用；级联子权限不带条件——20043 不变量）
        Set<Long> currentConditionIds = new LinkedHashSet<>();
        for (ApplyGrantPlanReq.UpdateItem update : ctx.updateItems) {
            Long conditionId = ctx.existingById.get(update.id()).getConditionId();
            if (conditionId != null) {
                currentConditionIds.add(conditionId);
            }
        }
        ctx.currentConditionsById = currentConditionIds.isEmpty() ? Map.of()
            : conditionDomainService.selectValidConditionsByIds(ctx.tenantId, currentConditionIds).stream()
                .collect(Collectors.toMap(PermissionCondition::getId, Function.identity()));
    }

    /** 阶段 5 构建新建行：按 creates 顺序逐项构建主权限与子权限，收集委托键。 */
    void buildCreates(GrantPlanContext ctx) {
        ctx.now = LocalDateTime.now();
        for (int index = 0; index < ctx.createItems.size(); index++) {
            ApplyGrantPlanReq.CreateItem create = ctx.createItems.get(index);
            RoleResourcePermission permission = toPermission(ctx.tenantId, ctx.roleId, ctx.domainCode,
                create.key(), create.parentPermissionId(), ctx.typeValues, ctx.resourceIds,
                ctx.operations, ctx.conditionsByCode, ctx.inlineByCreateKey, ctx.now);
            List<RoleResourcePermission> children = create.childItems().stream()
                .map(key -> toPermission(ctx.tenantId, ctx.roleId, ctx.domainCode, key, null,
                    ctx.typeValues, ctx.resourceIds, ctx.operations,
                    ctx.conditionsByCode, ctx.inlineByCreateKey, ctx.now))
                .toList();
            ctx.preparedCreates.add(new PreparedCreate(permission, children));
            ctx.directCreates.add(permission);
            ctx.delegationKeys.add(GrantPlanContext.toGrantCheckKey(create.key()));
            create.childItems().stream().map(GrantPlanContext::toGrantCheckKey)
                .forEach(ctx.delegationKeys::add);
            ctx.createItemRefs.add("creates[" + index + "]");
        }
    }

    /** 阶段 7 更新行定义解析：被更新行的类型码与资源实例（「权限定义已变更」守卫与委托键解析用）。 */
    void resolveUpdateDefinitions(GrantPlanContext ctx) {
        ctx.updateTypeCodes = typeResolutionService.batchResolveTypeCodes(
            ctx.tenantId, "resource_type", ctx.updateTypeValues);
        Set<Long> updateResourceIds = ctx.updateItems.stream()
            .map(item -> ctx.existingById.get(item.id()).getResourceEntityId())
            .filter(Objects::nonNull).collect(Collectors.toSet());
        ctx.updateResources = updateResourceIds.isEmpty() ? Map.of()
            : resourceEntityDomainService.selectValidByIds(ctx.tenantId, updateResourceIds).stream()
                .collect(Collectors.toMap(ResourceEntity::getId, Function.identity()));
    }

    /** 阶段 8 构建更新行：在装载行副本上应用变更并逐项判定（条件换绑/清除随行生效，内联条件随行解除）。 */
    void buildUpdates(GrantPlanContext ctx) {
        for (ApplyGrantPlanReq.UpdateItem update : ctx.updateItems) {
            if (update.canGrant() == null && update.conditionCode() == null && update.inlineCondition() == null) {
                throw GrantPlanContext.validation("An update must change canGrant, conditionCode or inlineCondition");
            }
            // 条件绑定二选一（与 validateKeyShapes 的 create 轨同款）：
            // conditionCode 非空（引用轨）与 inlineCondition（内联轨）同传拒绝——
            // 精确空串（""）+ inlineCondition 组合=换绑为内联，允许
            if (update.conditionCode() != null && !update.conditionCode().isEmpty()
                && update.inlineCondition() != null) {
                throw GrantPlanContext.validation("conditionCode and inlineCondition are mutually exclusive");
            }
            // 计划变更在装载行的副本上构建：预览与保存共用本方法，预览的 before 视图与计划
            // 构建同事务同会话装载（MyBatis SESSION 一级缓存对同语句返回同一批实例），
            // 原地修改装载实体会污染调用方持有的改前快照（beforeDesired 按 C2 而非 C1 推导）
            RoleResourcePermission permission = copyOf(ctx.existingById.get(update.id()));
            Long originalConditionId = permission.getConditionId();
            if (update.canGrant() != null) {
                permission.setCanGrant(update.canGrant());
            }
            if (update.inlineCondition() != null) {
                // 内联表达式校验前移（同 create 轨）；最终条件=该内联表达式，原公共条件绑定解除
                GrantPlanContext.applyInlineCondition(permission, compileInline(update.inlineCondition()));
            } else if (update.conditionCode() != null) {
                // 换绑公共条件或清除条件：内联条件随行解除
                permission.setConditionId(update.conditionCode().isEmpty()
                    ? null : ctx.conditionsByCode.get(update.conditionCode()).getId());
                GrantPlanContext.clearInlineCondition(permission);
            }
            permissionGrantDomainService.validateGrantAttributes(permission);
            // 20042 条件启用状态（T-PERM-041）：仅 conditionCode 变更时校验——新条件 id
            // 与改前绑定一致视为存量保留（2026-08-30 设计定案：同 id 重写豁免，
            // 与前端 v3.1「未修改 conditionCode 允许保留」同口径）；清除与缺省不触发；
            // 内联轨不触发（内联条件没有启用状态，随授权行生效）
            if (update.conditionCode() != null && !update.conditionCode().isEmpty()) {
                PermissionCondition changedCondition = ctx.conditionsByCode.get(update.conditionCode());
                if (!Objects.equals(changedCondition.getId(), originalConditionId)) {
                    GrantPlanContext.assertConditionEnabled(changedCondition, update.conditionCode());
                }
            }
            permission.setUpdatedAt(ctx.now);
            ctx.preparedUpdates.add(permission);

            ResourceEntity resource = permission.getResourceEntityId() == null ? null
                : ctx.updateResources.get(permission.getResourceEntityId());
            OperationPermission operation = resolveOperationById(
                ctx.operations, permission.getOperationPermissionId());
            String resourceTypeCode = ctx.updateTypeCodes.get(permission.getResourceType());
            if (resourceTypeCode == null || operation == null
                || (!Boolean.TRUE.equals(permission.getScopeAll()) && resource == null)) {
                throw GrantPlanContext.biz(AccessErrorCode.PERMISSION_NOT_FOUND,
                    "Permission definition has changed: " + permission.getId());
            }
            ctx.delegationKeys.add(new PermissionGrantDomainService.GrantCheckKey(
                resourceTypeCode,
                resource == null ? null : resource.getCode(),
                resource == null ? null : resource.getCodeType(),
                operation.getCode(),
                Boolean.TRUE.equals(permission.getScopeAll())
            ));
        }
    }

    /** 组装计划：引用轨与现绑定轨的全部公共条件并入预览 EXISTING 渲染面。 */
    PermissionGrantPlanDomainService.PlannedGrantPlan toPlannedPlan(GrantPlanContext ctx) {
        Map<Long, PermissionCondition> resolvedConditions = new LinkedHashMap<>();
        ctx.conditionsByCode.values().forEach(condition -> resolvedConditions.put(condition.getId(), condition));
        ctx.currentConditionsById.values().forEach(condition -> resolvedConditions.put(condition.getId(), condition));
        return new PermissionGrantPlanDomainService.PlannedGrantPlan(ctx.tenantId, ctx.roleId,
            List.copyOf(ctx.preparedCreates), List.copyOf(ctx.createItemRefs),
            List.copyOf(ctx.preparedUpdates),
            List.copyOf(ctx.removeIds), Set.copyOf(ctx.delegationKeys),
            Map.copyOf(resolvedConditions));
    }

    private CompiledCelCondition compileInline(ApplyGrantPlanReq.InlineConditionDef definition) {
        return conditionDomainService.compileExpression(definition.expression());
    }

    private RoleResourcePermission toPermission(
        Long tenantId,
        Long roleId,
        String domainCode,
        ApplyGrantPlanReq.GrantRecordKey key,
        Long parentPermissionId,
        Map<String, Integer> typeValues,
        Map<ResourceResolveKey, Long> resourceIds,
        List<OperationPermission> operations,
        Map<String, PermissionCondition> conditionsByCode,
        Map<ApplyGrantPlanReq.GrantRecordKey, CompiledCelCondition> inlineByCreateKey,
        LocalDateTime now) {
        Integer resourceType = typeValues.get(key.resourceTypeCode());
        OperationPermission operation = resolveOperation(operations, resourceType, key.operationCode());
        boolean scopeAll = GrantPlanContext.isScopeAll(key);
        Long resourceId = null;
        if (!scopeAll) {
            resourceId = resourceIds.get(new ResourceResolveKey(
                key.resourceTypeCode(), key.resourceCode(), key.codeType(), domainCode));
            if (resourceId == null) {
                throw GrantPlanContext.biz(AccessErrorCode.RESOURCE_NOT_FOUND,
                    "resource not found: " + key.resourceCode());
            }
        }
        // 条件绑定二选一：conditionCode（引用公共条件）或 inlineCondition（授权行自己的 CEL 表达式）
        RoleResourcePermission permission = new RoleResourcePermission();
        permission.setTenantId(tenantId);
        permission.setAbstractRoleId(roleId);
        permission.setResourceEntityId(resourceId);
        permission.setOperationPermissionId(operation.getId());
        permission.setResourceType(resourceType);
        permission.setDependOn(parentPermissionId);
        permission.setScopeAll(scopeAll);
        permission.setCanGrant(Boolean.TRUE.equals(key.canGrant()));
        permission.setConditionId(key.conditionCode() != null
            ? conditionsByCode.get(key.conditionCode()).getId() : null);
        if (key.inlineCondition() != null) {
            GrantPlanContext.applyInlineCondition(permission, inlineByCreateKey.get(key));
        }
        permission.setGrantSource(GrantSource.MANUAL.getValue());
        permission.setCreatedAt(now);
        permission.setUpdatedAt(now);
        permission.setDeleteFlag(0L);
        permissionGrantDomainService.validateGrantAttributes(permission);
        // 20042 条件启用状态（T-PERM-041）：create 新写入的公共条件必须启用中
        // （子权限带条件已被 20043 先行拦截，能携带条件到此处的均为主权限；
        // 仅引用轨判定——内联条件没有启用状态）
        if (key.conditionCode() != null) {
            GrantPlanContext.assertConditionEnabled(conditionsByCode.get(key.conditionCode()), key.conditionCode());
        }
        return permission;
    }

    /** 新建项的操作定义解析：只匹配目标类型的同码定义，该类型下没有同码定义返回 20005
     *  （不区分操作码是否存在于其他资源类型，T-PERM-125） */
    private static OperationPermission resolveOperation(List<OperationPermission> operations,
                                                        Integer resourceType,
                                                        String operationCode) {
        // 操作空间按类型完全隔离（全局操作概念已退役）：仅匹配目标类型的专属定义
        // （入参与 DB 码均 raw 比对——大写由 DTO @Pattern 与定义侧锁保证，T-PERM-066）
        return operations.stream()
            .filter(operation -> Objects.equals(operation.getResourceType(), resourceType))
            .filter(operation -> operationCode.equals(operation.getCode()))
            .findFirst()
            .orElseThrow(() -> GrantPlanContext.biz(AccessErrorCode.OPERATION_NOT_FOUND,
                "operationCode not found: " + operationCode));
    }

    /** 既有行的操作定义解析：按行上直接引用的操作 ID 精确匹配，定义已失效返回 null。 */
    private static OperationPermission resolveOperationById(List<OperationPermission> operations, Long operationPermissionId) {
        return operations.stream()
            .filter(operation -> Objects.equals(operation.getId(), operationPermissionId))
            .findFirst().orElse(null);
    }

    /** 计划构建专用行副本（全字段复制）：update 轨变更不回写 mapper 装载实体，保持调用方快照语义。 */
    private static RoleResourcePermission copyOf(RoleResourcePermission source) {
        RoleResourcePermission copy = new RoleResourcePermission();
        copy.setId(source.getId());
        copy.setTenantId(source.getTenantId());
        copy.setAbstractRoleId(source.getAbstractRoleId());
        copy.setResourceEntityId(source.getResourceEntityId());
        copy.setOperationPermissionId(source.getOperationPermissionId());
        copy.setResourceType(source.getResourceType());
        copy.setDependOn(source.getDependOn());
        copy.setScopeAll(source.getScopeAll());
        copy.setCanGrant(source.getCanGrant());
        copy.setConditionId(source.getConditionId());
        copy.setInlineCondition(source.getInlineCondition());
        copy.setInlineConditionHash(source.getInlineConditionHash());
        copy.setInlineGatewayEvaluable(source.getInlineGatewayEvaluable());
        copy.setGrantSource(source.getGrantSource());
        copy.setCreatedBy(source.getCreatedBy());
        copy.setUpdatedBy(source.getUpdatedBy());
        copy.setDeletedBy(source.getDeletedBy());
        copy.setCreatedAt(source.getCreatedAt());
        copy.setUpdatedAt(source.getUpdatedAt());
        copy.setDeletedAt(source.getDeletedAt());
        copy.setDeleteFlag(source.getDeleteFlag());
        return copy;
    }
}
