package cn.ac.fage.accessmesh.access.grant.service.domain.impl;

import cn.ac.fage.accessmesh.access.bootstrap.BootstrapGraphDefinition;
import cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.access.grant.dto.req.ApplyGrantPlanReq;
import cn.ac.fage.accessmesh.access.grant.entity.RoleResourcePermission;
import cn.ac.fage.accessmesh.access.grant.enums.GrantSource;
import cn.ac.fage.accessmesh.access.grant.mapper.RoleResourcePermissionMapper;
import cn.ac.fage.accessmesh.access.grant.service.domain.PermissionGrantDomainService;
import cn.ac.fage.accessmesh.access.grant.service.domain.PermissionGrantPlanDomainService.PreparedCreate;
import cn.ac.fage.accessmesh.access.grant.service.domain.PermissionGrantPlanDomainService.SubPermissionPolicy;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceAssociationDomainService;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceAssociationDomainService.GrantBinding;
import cn.ac.fage.accessmesh.access.role.entity.AbstractRole;
import cn.ac.fage.accessmesh.access.type.entity.TypeDefinition;
import cn.ac.fage.accessmesh.access.type.enums.ResourceTypeCode;
import cn.ac.fage.accessmesh.access.type.service.domain.ResourceTypeRelationDomainService;
import cn.ac.fage.accessmesh.access.type.service.domain.TypeDefinitionDomainService;
import cn.ac.fage.accessmesh.common.exception.BizException;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 授权计划预检组件三（包私有）：规则守卫。
 * <p>
 * 负责触达行可编辑性（API/墓碑/只读来源/子权限更新）、新建项父子结构与键形状、
 * 直接授权唯一性、子权限允许类型策略与资源关联绑定校验；不依赖条件编译/资源实例读/操作定义。
 * </p>
 */
final class PlanRuleGuard {

    private final TypeResolutionService typeResolutionService;
    private final PermissionGrantDomainService permissionGrantDomainService;
    private final RoleResourcePermissionMapper rolePermissionMapper;
    private final TypeDefinitionDomainService typeDefinitionDomainService;
    private final ResourceTypeRelationDomainService resourceTypeRelationDomainService;
    private final SubjectDomainService subjectDomainService;
    private final ResourceAssociationDomainService associations;

    PlanRuleGuard(TypeResolutionService typeResolutionService,
                  PermissionGrantDomainService permissionGrantDomainService,
                  RoleResourcePermissionMapper rolePermissionMapper,
                  TypeDefinitionDomainService typeDefinitionDomainService,
                  ResourceTypeRelationDomainService resourceTypeRelationDomainService,
                  SubjectDomainService subjectDomainService,
                  ResourceAssociationDomainService associations) {
        this.typeResolutionService = typeResolutionService;
        this.permissionGrantDomainService = permissionGrantDomainService;
        this.rolePermissionMapper = rolePermissionMapper;
        this.typeDefinitionDomainService = typeDefinitionDomainService;
        this.resourceTypeRelationDomainService = resourceTypeRelationDomainService;
        this.subjectDomainService = subjectDomainService;
        this.associations = associations;
    }

    /** 阶段 2 守卫：触达的 API 类型行、被引用 id 的存在性、墓碑孪生行、只读来源行与子权限更新。 */
    void assertTouchedRowsEditable(GrantPlanContext ctx) {
        Set<Long> touchedIds = new HashSet<>(ctx.removeIdSet);
        touchedIds.addAll(ctx.updateIds);
        ctx.createItems.stream().map(ApplyGrantPlanReq.CreateItem::parentPermissionId)
            .filter(Objects::nonNull).forEach(touchedIds::add);
        if (!touchedIds.isEmpty()) {
            Integer apiType = typeResolutionService.resolveTypeValue(ctx.tenantId, "resource_type", ResourceTypeCode.API);
            if (apiType != null && ctx.existingPermissions.stream().anyMatch(row -> touchedIds.contains(row.getId())
                && apiType.equals(row.getResourceType()))) {
                GrantPlanContext.rejectApiGrant(ResourceTypeCode.API);
            }
        }

        Set<Long> referencedIds = new LinkedHashSet<>();
        referencedIds.addAll(ctx.updateIds);
        referencedIds.addAll(ctx.removeIdSet);
        ctx.createItems.stream().map(ApplyGrantPlanReq.CreateItem::parentPermissionId)
            .filter(Objects::nonNull).forEach(referencedIds::add);
        for (Long referencedId : referencedIds) {
            if (!ctx.existingById.containsKey(referencedId)) {
                AccessErrorCode code = ctx.createItems.stream()
                    .anyMatch(item -> Objects.equals(item.parentPermissionId(), referencedId))
                    ? AccessErrorCode.PARENT_PERMISSION_NOT_FOUND
                    : AccessErrorCode.PERMISSION_NOT_FOUND;
                throw GrantPlanContext.biz(code, "Permission id not found: " + referencedId);
            }
        }

        // 2026-10-06 bootstrap 校验方案 A（拍板）：固定图墓碑身份写守卫——updates/removes/
        // 挂子权限三触点（referencedIds 全集）不可触达「存在 BOOTSTRAP_SEED 墓碑身份」的非种子行。
        assertNotTombstonedSeedIdentity(ctx.tenantId, ctx.roleId, ctx.existingById, referencedIds);

        for (Long id : ctx.updateIds) {
            assertMutable(ctx.existingById.get(id));
            RoleResourcePermission permission = ctx.existingById.get(id);
            // 子权限 update 一律 20043（契约 §11.4 错误优先级②：先于空变更/父被删等其余拒绝路径）
            if (permission.getDependOn() != null) {
                throw GrantPlanContext.biz(AccessErrorCode.SUB_PERMISSION_ATTRIBUTE_NOT_ALLOWED,
                    "Cannot update a child permission: " + id);
            }
        }
        for (Long id : ctx.removeIdSet) {
            assertMutable(ctx.existingById.get(id));
        }
    }

    /** 阶段 3 新建项的键：按请求顺序逐项判定父子结构与子权限属性，最后校验键的形状。 */
    void validateCreateItemRules(GrantPlanContext ctx) {
        ctx.allKeys = new ArrayList<>();
        for (ApplyGrantPlanReq.CreateItem create : ctx.createItems) {
            if (create.parentPermissionId() != null && !create.childItems().isEmpty()) {
                throw GrantPlanContext.validation("A child create cannot contain children");
            }
            if (create.parentPermissionId() != null) {
                RoleResourcePermission parent = ctx.existingById.get(create.parentPermissionId());
                if (parent.getDependOn() != null) {
                    throw GrantPlanContext.biz(AccessErrorCode.PARENT_PERMISSION_NOT_TOP_LEVEL);
                }
                if (ctx.removeIdSet.contains(parent.getId())) {
                    throw GrantPlanContext.biz(AccessErrorCode.PARENT_PERMISSION_NOT_FOUND,
                        "Cannot add a child to a removed parent permission");
                }
                // 向 AUTO_DEP 父挂子权限同属 AUTO_DEP 只读边界（自动补全记录不承载手动子权限）
                assertMutable(parent);
            }
            // 子权限属性系统不变量（先于 toPermission 内主权限 20041 判定）：
            // 两种子权限 create 形态的 conditionCode/inlineCondition 必须 null、canGrant 必须 false
            if (create.parentPermissionId() != null) {
                assertChildKeyAttributes(create.key());
            }
            for (ApplyGrantPlanReq.GrantRecordKey childKey : create.childItems()) {
                assertChildKeyAttributes(childKey);
            }
            ctx.allKeys.add(create.key());
            ctx.allKeys.addAll(create.childItems());
        }
        validateKeyShapes(ctx.allKeys);
    }

    /** 阶段 6 唯一性与子权限：直接授权唯一性（按 removes 生效后的状态查重）、子权限类型策略与资源关联绑定。 */
    void assertUniquenessAndSubPermissions(GrantPlanContext ctx) {
        permissionGrantDomainService.validateSingleManualGrants(
            ctx.existingPermissions, ctx.directCreates, ctx.removeIdSet);
        for (PreparedCreate create : ctx.preparedCreates) {
            if (!create.children().isEmpty()) {
                permissionGrantDomainService.validateSingleManualGrants(
                    List.of(), create.children(), Set.of());
            }
        }

        validateSubPermissions(ctx.tenantId, ctx.preparedCreates, ctx.existingById, ctx.typeValues);
    }

    private void assertNotTombstonedSeedIdentity(Long tenantId, Long roleId,
                                                 Map<Long, RoleResourcePermission> existingById,
                                                 Collection<Long> touchedIds) {
        List<RoleResourcePermission> touched = touchedIds.stream()
            .map(existingById::get)
            .filter(Objects::nonNull)
            .filter(p -> !GrantSource.BOOTSTRAP_SEED.getValue().equals(p.getGrantSource()))
            .toList();
        if (touched.isEmpty()) {
            return;
        }
        AbstractRole role = subjectDomainService.selectValidRoleById(tenantId, roleId);
        if (role == null || !BootstrapGraphDefinition.ADMIN_ROLE_EXTERNAL_ID.equals(role.getExternalId())) {
            return;
        }
        Set<TombstoneIdentity> tombstoned = new HashSet<>();
        for (RoleResourcePermission tombstone : rolePermissionMapper
            .selectSoftDeletedByRoleIds(tenantId, Set.of(roleId))) {
            if (GrantSource.BOOTSTRAP_SEED.getValue().equals(tombstone.getGrantSource())) {
                tombstoned.add(TombstoneIdentity.of(tombstone));
            }
        }
        for (RoleResourcePermission row : touched) {
            if (tombstoned.contains(TombstoneIdentity.of(row))) {
                throw GrantPlanContext.biz(AccessErrorCode.BOOTSTRAP_TOMBSTONE_TWIN_READONLY,
                    "Fixed-graph tombstoned seed identity row: " + row.getId());
            }
        }
    }

    private static void validateKeyShapes(List<ApplyGrantPlanReq.GrantRecordKey> keys) {
        for (ApplyGrantPlanReq.GrantRecordKey key : keys) {
            if (key == null || key.resourceTypeCode() == null || key.resourceTypeCode().isBlank()
                || key.operationCode() == null || key.operationCode().isBlank()
                || key.scopeMode() == null) {
                throw GrantPlanContext.validation("Invalid grant record key");
            }
            if (GrantPlanContext.isScopeAll(key)) {
                if (key.resourceCode() != null || key.codeType() != null) {
                    throw GrantPlanContext.validation("ALL scope requires null resourceCode and codeType");
                }
            } else {
                if (key.resourceCode() == null || key.resourceCode().isBlank()) {
                    throw GrantPlanContext.biz(AccessErrorCode.RESOURCE_CODE_REQUIRED);
                }
                if (key.codeType() == null || key.codeType().isBlank()) {
                    throw GrantPlanContext.validation("INSTANCE scope requires codeType");
                }
            }
            if (key.conditionCode() != null && key.conditionCode().isBlank()) {
                throw GrantPlanContext.biz(AccessErrorCode.CONDITION_NOT_FOUND,
                    "Create conditionCode cannot be blank");
            }
            // 条件绑定二选一：conditionCode（引用轨）与 inlineCondition（内联轨）
            // 同记录同时出现拒绝——引用语义与内联定义语义互斥
            if (key.conditionCode() != null && key.inlineCondition() != null) {
                throw GrantPlanContext.validation("conditionCode and inlineCondition are mutually exclusive");
            }
        }
    }

    private static void assertChildKeyAttributes(ApplyGrantPlanReq.GrantRecordKey key) {
        if (key.conditionCode() != null || key.inlineCondition() != null || Boolean.TRUE.equals(key.canGrant())) {
            throw new BizException(AccessErrorCode.SUB_PERMISSION_ATTRIBUTE_NOT_ALLOWED.getCode(),
                "Child permission does not carry conditionCode/canGrant: "
                    + key.resourceTypeCode() + "/" + key.operationCode());
        }
    }

    private static void assertMutable(RoleResourcePermission permission) {
        if (permission == null) {
            return;
        }
        if (GrantSource.AUTO_DEP.getValue().equals(permission.getGrantSource())) {
            throw GrantPlanContext.biz(AccessErrorCode.AUTO_DEP_READONLY);
        }
        if (GrantSource.AUTHORITY_ROOT.getValue().equals(permission.getGrantSource())) {
            throw GrantPlanContext.biz(AccessErrorCode.AUTHORITY_ROOT_READONLY);
        }
        if (GrantSource.BOOTSTRAP_SEED.getValue().equals(permission.getGrantSource())) {
            throw GrantPlanContext.biz(AccessErrorCode.BOOTSTRAP_SEED_READONLY);
        }
    }

    private void validateSubPermissions(
        Long tenantId,
        List<PreparedCreate> creates,
        Map<Long, RoleResourcePermission> existingById,
        Map<String, Integer> typeValues) {
        List<ParentChildTypes> relations = new ArrayList<>();
        List<GrantBinding> bindings = new ArrayList<>();
        Map<Integer, String> requestedTypeCodesByValue = typeValues.entrySet().stream()
            .collect(Collectors.toMap(Map.Entry::getValue, Map.Entry::getKey, (left, right) -> left));
        Set<Integer> unresolvedParentTypes = creates.stream()
            .filter(create -> create.permission().getDependOn() != null)
            .map(create -> existingById.get(create.permission().getDependOn()).getResourceType())
            .filter(type -> !requestedTypeCodesByValue.containsKey(type))
            .collect(Collectors.toSet());
        if (!unresolvedParentTypes.isEmpty()) {
            requestedTypeCodesByValue.putAll(typeResolutionService.batchResolveTypeCodes(
                tenantId, "resource_type", unresolvedParentTypes));
        }
        for (PreparedCreate create : creates) {
            if (create.permission().getDependOn() != null) {
                RoleResourcePermission parent = existingById.get(create.permission().getDependOn());
                bindings.add(binding(parent, create.permission()));
                relations.add(new ParentChildTypes(
                    requestedTypeCodesByValue.get(parent.getResourceType()),
                    List.of(requestedTypeCodesByValue.get(create.permission().getResourceType()))));
            }
            if (!create.children().isEmpty()) {
                create.children().forEach(child -> bindings.add(binding(create.permission(), child)));
                relations.add(new ParentChildTypes(
                    requestedTypeCodesByValue.get(create.permission().getResourceType()),
                    create.children().stream()
                        .map(child -> requestedTypeCodesByValue.get(child.getResourceType())).toList()));
            }
        }
        if (relations.isEmpty()) {
            return;
        }
        Set<String> parentTypeCodes = relations.stream().map(ParentChildTypes::parentTypeCode)
            .filter(Objects::nonNull)
            .map(c -> c.toUpperCase(Locale.ROOT))
            .collect(Collectors.toSet());
        Map<String, SubPermissionPolicy> policyByParent = resolveSubPermissionPoliciesBatch(tenantId, parentTypeCodes);
        for (ParentChildTypes relation : relations) {
            String normalizedParent = relation.parentTypeCode() == null ? null : relation.parentTypeCode().toUpperCase(Locale.ROOT);
            SubPermissionPolicy policy = policyByParent.getOrDefault(
                normalizedParent,
                new SubPermissionPolicy(SubPermissionPolicy.Mode.ALLOW_NONE, "PARENT_NOT_CONFIGURED", List.of()));
            for (String childTypeCode : relation.childTypeCodes()) {
                if (!policy.allows(childTypeCode)) {
                    throw GrantPlanContext.biz(AccessErrorCode.SUB_PERMISSION_RESOURCE_TYPE_NOT_ALLOWED,
                        "Child type " + childTypeCode + " is not allowed for parent type " + relation.parentTypeCode()
                            + " (" + policy.mode() + (policy.reason() == null ? "" : "/" + policy.reason()) + ")");
                }
            }
        }
        associations.validateGrantBindings(tenantId, bindings);
    }

    private static GrantBinding binding(RoleResourcePermission parent, RoleResourcePermission child) {
        return new GrantBinding(
            parent.getResourceType(), parent.getResourceEntityId(), child.getResourceType(), child.getResourceEntityId());
    }

    private Map<String, SubPermissionPolicy> resolveSubPermissionPoliciesBatch(Long tenantId, Set<String> parentTypeCodes) {
        if (parentTypeCodes.isEmpty()) {
            return Map.of();
        }
        List<TypeDefinition> parentTypes = typeDefinitionDomainService.selectResourceTypesByCodes(tenantId, parentTypeCodes);
        if (parentTypes.isEmpty()) {
            return Map.of();
        }
        Set<Long> parentIds = parentTypes.stream().map(TypeDefinition::getId).collect(Collectors.toSet());
        Map<Long, List<String>> childCodesByParentId = resourceTypeRelationDomainService
            .findChildTypeCodesByParentTypeIds(tenantId, parentIds, null);
        Map<String, SubPermissionPolicy> result = new HashMap<>();
        for (TypeDefinition parentType : parentTypes) {
            List<String> allowed = childCodesByParentId.getOrDefault(parentType.getId(), List.of());
            result.put(parentType.getTypeCode().toUpperCase(Locale.ROOT), GrantPlanContext.toSubPermissionPolicy(allowed));
        }
        return result;
    }

    /** 固定图墓碑身份（资源类型、范围、资源实体、操作；对齐 bootstrap 侧 GrantIdentity 语义）。 */
    private record TombstoneIdentity(Integer resourceType, boolean scopeAll, Long resourceEntityId,
                                     Long operationPermissionId) {
        static TombstoneIdentity of(RoleResourcePermission p) {
            return new TombstoneIdentity(p.getResourceType(), Boolean.TRUE.equals(p.getScopeAll()),
                p.getResourceEntityId(), p.getOperationPermissionId());
        }
    }

    private record ParentChildTypes(String parentTypeCode, List<String> childTypeCodes) {}
}
