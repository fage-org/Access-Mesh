package cn.ac.fage.accessmesh.access.grant.service.domain.impl;

import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceAssociationDomainService;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceAssociationDomainService.GrantBinding;

import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.ac.fage.accessmesh.access.grant.dto.req.ApplyGrantPlanReq;
import cn.ac.fage.accessmesh.access.resource.dto.req.ResourceResolveKey;
import cn.ac.fage.accessmesh.access.resource.dto.req.ResourceResolveRequest;
import cn.ac.fage.accessmesh.access.domain.entity.DomainConfig;
import cn.ac.fage.accessmesh.access.type.entity.OperationPermission;
import cn.ac.fage.accessmesh.access.rule.entity.PermissionCondition;
import cn.ac.fage.accessmesh.access.resource.entity.ResourceEntity;
import cn.ac.fage.accessmesh.access.grant.entity.RoleResourcePermission;
import cn.ac.fage.accessmesh.access.rule.enums.ConditionSource;
import cn.ac.fage.accessmesh.access.domain.enums.ConfigType;
import cn.ac.fage.accessmesh.access.grant.enums.GrantSource;
import cn.ac.fage.accessmesh.access.type.enums.ResourceTypeCode;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.domain.service.domain.DomainConfigDomainService;
import cn.ac.fage.accessmesh.access.type.service.domain.OperationPermissionDomainService;
import cn.ac.fage.accessmesh.access.grant.mapper.RoleResourcePermissionMapper;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceEntityDomainService;
import cn.ac.fage.accessmesh.access.domain.service.domain.DomainClassifyService;
import cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConditionDomainService;
import cn.ac.fage.accessmesh.access.grant.service.domain.PermissionGrantDomainService;
import cn.ac.fage.accessmesh.access.grant.service.domain.PermissionGrantPlanDomainService;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.access.grant.util.DatabaseExceptionSupport;
import cn.ac.fage.accessmesh.access.engine.util.ScopeModeSupport;
import cn.ac.fage.accessmesh.perm.common.enums.ScopeMode;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 聚合授权计划领域实现：先一次性解析并校验完整计划，再执行记录级变更。
 */
@Service
public class PermissionGrantPlanDomainServiceImpl implements PermissionGrantPlanDomainService {

    private final TypeResolutionService typeResolutionService;
    private final DomainClassifyService domainClassifyService;
    private final PermissionGrantDomainService permissionGrantDomainService;
    private final PermissionConditionDomainService conditionDomainService;
    private final RoleResourcePermissionMapper rolePermissionMapper;
    private final ResourceEntityDomainService resourceEntityDomainService;
    private final OperationPermissionDomainService operationPermissionDomainService;
    private final DomainConfigDomainService domainConfigDomainService;
    private final ObjectMapper objectMapper;
    private final cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService subjectDomainService;
    private final ResourceAssociationDomainService associations;

    public PermissionGrantPlanDomainServiceImpl(
            TypeResolutionService typeResolutionService,
            DomainClassifyService domainClassifyService,
            PermissionGrantDomainService permissionGrantDomainService,
            PermissionConditionDomainService conditionDomainService,
            RoleResourcePermissionMapper rolePermissionMapper,
            ResourceEntityDomainService resourceEntityDomainService,
            OperationPermissionDomainService operationPermissionDomainService,
            DomainConfigDomainService domainConfigDomainService,
            ObjectMapper objectMapper,
            cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService subjectDomainService,
            ResourceAssociationDomainService associations) {
        this.typeResolutionService = typeResolutionService;
        this.domainClassifyService = domainClassifyService;
        this.permissionGrantDomainService = permissionGrantDomainService;
        this.conditionDomainService = conditionDomainService;
        this.rolePermissionMapper = rolePermissionMapper;
        this.resourceEntityDomainService = resourceEntityDomainService;
        this.operationPermissionDomainService = operationPermissionDomainService;
        this.domainConfigDomainService = domainConfigDomainService;
        this.objectMapper = objectMapper;
        this.subjectDomainService = subjectDomainService;
        this.associations = associations;
    }

    /**
     * 保存专用预检（T-PERM-073 起 = {@link #prepare} + INLINE 同事务物化）：
     * 校验与预览完全同源；INLINE 条件在全部校验通过后才落库（原实现先建后校，
     * 纯准备拆分后同批畸形计划不再产生瞬态内联行）。
     */
    @Override
    public PreparedGrantPlan prevalidate(Long tenantId, Long subjectId, Long roleId, String domainCode,
                                         ApplyGrantPlanReq.GrantPlan plan) {
        PlannedGrantPlan planned = prepare(tenantId, subjectId, roleId, domainCode, plan);
        materializeInlineConditions(tenantId, subjectId, planned);
        return planned.toPrepared();
    }

    /**
     * 把纯准备结果中的合成条件 ID 物化为真实 INLINE 条件行（保存阶段专用）。
     * <p>create 轨逐条新建；update 轨就地编辑（保持原 id）或换绑新建。完成后断言
     * 计划行不再残留负数合成 ID——防御物化遗漏把合成值写入 condition_id。</p>
     */
    private void materializeInlineConditions(Long tenantId, Long subjectId, PlannedGrantPlan planned) {
        for (PermissionGrantPlanDomainService.PendingInlineCreate pending : planned.inlineCreates()) {
            PermissionCondition created = conditionDomainService
                .createInlineCondition(tenantId, subjectId, pending.definition());
            pending.permission().setConditionId(created.getId());
        }
        for (PermissionGrantPlanDomainService.PendingInlineUpdate pending : planned.inlineUpdates()) {
            if (pending.inPlaceEdit()) {
                conditionDomainService.editInlineCondition(
                    tenantId, subjectId, pending.currentCondition(), pending.definition());
                pending.permission().setConditionId(pending.currentCondition().getId());
            } else {
                PermissionCondition created = conditionDomainService
                    .createInlineCondition(tenantId, subjectId, pending.definition());
                pending.permission().setConditionId(created.getId());
            }
        }
        for (PermissionGrantPlanDomainService.PreparedCreate create : planned.creates()) {
            assertNoSyntheticCondition(create.permission());
            for (RoleResourcePermission child : create.children()) {
                assertNoSyntheticCondition(child);
            }
        }
        for (RoleResourcePermission update : planned.updates()) {
            assertNoSyntheticCondition(update);
        }
    }

    private static void assertNoSyntheticCondition(RoleResourcePermission permission) {
        if (permission.getConditionId() != null && permission.getConditionId() < 0L) {
            throw new IllegalStateException(
                "synthetic inline condition id leaked into a save-path plan row: " + permission.getConditionId());
        }
    }

    /** 授权身份键（对齐 bootstrap 侧 GrantIdentity 语义：(resourceType, scopeAll, resourceEntityId)，不含 bits）。 */
    private record TombstoneIdentity(Integer resourceType, boolean scopeAll, Long resourceEntityId) {
        static TombstoneIdentity of(RoleResourcePermission p) {
            return new TombstoneIdentity(p.getResourceType(), Boolean.TRUE.equals(p.getScopeAll()),
                p.getResourceEntityId());
        }
    }

    /**
     * 固定图墓碑身份写守卫（2026-10-06 bootstrap 校验方案 A，用户拍板）。
     * <p>
     * 管理角色上，占据「存在 BOOTSTRAP_SEED 软删墓碑身份」的非种子行（离线撤销种子后经授权页
     * 重授形成的孪生行）不可再撤/改/挂子权限——放任编辑会静默固化固定图冲突形态。仅当触达行
     * 含非种子行且目标角色为 bootstrap 管理角色时才查墓碑（每次 prepare 至多一次批量查询，
     * 普通角色/无墓碑库零额外查询面）。
     * </p>
     */
    private void assertNotTombstonedSeedIdentity(Long tenantId, Long roleId,
                                                 Map<Long, RoleResourcePermission> existingById,
                                                 java.util.Collection<Long> touchedIds) {
        List<RoleResourcePermission> touched = touchedIds.stream()
            .map(existingById::get)
            .filter(Objects::nonNull)
            .filter(p -> !GrantSource.BOOTSTRAP_SEED.getValue().equals(p.getGrantSource()))
            .toList();
        if (touched.isEmpty()) {
            return;
        }
        cn.ac.fage.accessmesh.access.role.entity.AbstractRole role =
            subjectDomainService.selectValidRoleById(tenantId, roleId);
        if (role == null
            || !cn.ac.fage.accessmesh.access.bootstrap.BootstrapGraphDefinition.ADMIN_ROLE_EXTERNAL_ID
                .equals(role.getExternalId())) {
            return;
        }
        Set<TombstoneIdentity> tombstones = rolePermissionMapper
            .selectSoftDeletedByRoleIds(tenantId, java.util.Set.of(roleId)).stream()
            .filter(p -> GrantSource.BOOTSTRAP_SEED.getValue().equals(p.getGrantSource()))
            .map(TombstoneIdentity::of)
            .collect(Collectors.toSet());
        for (RoleResourcePermission row : touched) {
            if (tombstones.contains(TombstoneIdentity.of(row))) {
                throw biz(AccessErrorCode.BOOTSTRAP_TOMBSTONE_TWIN_READONLY,
                    "Fixed-graph tombstoned seed identity row: " + row.getId());
            }
        }
    }

    @Override
    public PermissionGrantPlanDomainService.PlannedGrantPlan prepare(Long tenantId, Long subjectId, Long roleId,
                                                                     String domainCode,
                                                                     ApplyGrantPlanReq.GrantPlan plan) {
        List<ApplyGrantPlanReq.CreateItem> createItems = plan.createItems();
        for (ApplyGrantPlanReq.CreateItem create : createItems) {
            rejectApiGrant(create.key().resourceTypeCode());
            create.childItems().forEach(child -> rejectApiGrant(child.resourceTypeCode()));
        }
        List<ApplyGrantPlanReq.UpdateItem> updateItems = plan.updateItems();
        List<Long> removeIds = plan.removeIds();
        if (createItems.isEmpty() && updateItems.isEmpty() && removeIds.isEmpty()) {
            throw biz(AccessErrorCode.GRANT_REQUEST_EMPTY);
        }

        assertDistinct(updateItems.stream().map(ApplyGrantPlanReq.UpdateItem::id).toList(),
            "plan.updates contains duplicate id");
        assertDistinct(removeIds, "plan.removes contains duplicate id");
        Set<Long> updateIds = updateItems.stream().map(ApplyGrantPlanReq.UpdateItem::id)
            .collect(Collectors.toSet());
        Set<Long> removeIdSet = new HashSet<>(removeIds);
        if (!java.util.Collections.disjoint(updateIds, removeIdSet)) {
            throw validation("The same permission id cannot be updated and removed");
        }

        List<RoleResourcePermission> existingPermissions = rolePermissionMapper
            .selectValidByRoleId(tenantId, roleId);
        Map<Long, RoleResourcePermission> existingById = existingPermissions.stream()
            .collect(Collectors.toMap(RoleResourcePermission::getId, Function.identity()));

        Set<Long> touchedIds = new HashSet<>(removeIdSet);
        touchedIds.addAll(updateIds);
        createItems.stream().map(ApplyGrantPlanReq.CreateItem::parentPermissionId)
            .filter(Objects::nonNull).forEach(touchedIds::add);
        if (!touchedIds.isEmpty()) {
            Integer apiType = typeResolutionService.resolveTypeValue(tenantId, "resource_type", ResourceTypeCode.API);
            if (apiType != null && existingPermissions.stream().anyMatch(row -> touchedIds.contains(row.getId())
                && apiType.equals(row.getResourceType()))) {
                rejectApiGrant(ResourceTypeCode.API);
            }
        }

        Set<Long> referencedIds = new LinkedHashSet<>();
        referencedIds.addAll(updateIds);
        referencedIds.addAll(removeIdSet);
        createItems.stream().map(ApplyGrantPlanReq.CreateItem::parentPermissionId)
            .filter(Objects::nonNull).forEach(referencedIds::add);
        for (Long referencedId : referencedIds) {
            if (!existingById.containsKey(referencedId)) {
                AccessErrorCode code = createItems.stream()
                    .anyMatch(item -> Objects.equals(item.parentPermissionId(), referencedId))
                    ? AccessErrorCode.PARENT_PERMISSION_NOT_FOUND
                    : AccessErrorCode.PERMISSION_NOT_FOUND;
                throw biz(code, "Permission id not found: " + referencedId);
            }
        }

        // 2026-10-06 bootstrap 校验方案 A（拍板）：固定图墓碑身份写守卫——updates/removes/
        // 挂子权限三触点（referencedIds 全集）不可触达「存在 BOOTSTRAP_SEED 墓碑身份」的非种子行。
        // 防护与危险点重合（全实例全形态生效，不依赖 bootstrap 开关）；真旧库无墓碑天然不触发，
        // 由启动检查兜底。对齐 T-ACCESS-062「条件化启动检查+无条件写路径兜底」既有模式
        assertNotTombstonedSeedIdentity(tenantId, roleId, existingById, referencedIds);

        for (Long id : updateIds) {
            assertMutable(existingById.get(id));
            RoleResourcePermission permission = existingById.get(id);
            // 子权限 update 一律 20043（契约 §11.4 错误优先级②：先于空变更/父被删等其余拒绝路径）
            if (permission.getDependOn() != null) {
                throw biz(AccessErrorCode.SUB_PERMISSION_ATTRIBUTE_NOT_ALLOWED,
                    "Cannot update a child permission: " + id);
            }
        }
        for (Long id : removeIdSet) {
            assertMutable(existingById.get(id));
        }

        List<ApplyGrantPlanReq.GrantRecordKey> allKeys = new ArrayList<>();
        for (ApplyGrantPlanReq.CreateItem create : createItems) {
            if (create.parentPermissionId() != null && !create.childItems().isEmpty()) {
                throw validation("A child create cannot contain children");
            }
            if (create.parentPermissionId() != null) {
                RoleResourcePermission parent = existingById.get(create.parentPermissionId());
                if (parent.getDependOn() != null) {
                    throw biz(AccessErrorCode.PARENT_PERMISSION_NOT_TOP_LEVEL);
                }
                if (removeIdSet.contains(parent.getId())) {
                    throw biz(AccessErrorCode.PARENT_PERMISSION_NOT_FOUND,
                        "Cannot add a child to a removed parent permission");
                }
                // 向 AUTO_DEP 父挂子权限同属 AUTO_DEP 只读边界（自动补全记录不承载手动子权限）
                assertMutable(parent);
            }
            // 子权限属性系统不变量（先于 toPermission 内主权限 20041 判定）：
            // 两种子权限 create 形态的 conditionCode 必须 null、canGrant 必须 false
            if (create.parentPermissionId() != null) {
                assertChildKeyAttributes(create.key());
            }
            for (ApplyGrantPlanReq.GrantRecordKey childKey : create.childItems()) {
                assertChildKeyAttributes(childKey);
            }
            allKeys.add(create.key());
            allKeys.addAll(create.childItems());
        }
        validateKeyShapes(allKeys);

        Set<String> resourceTypeCodes = allKeys.stream()
            .map(ApplyGrantPlanReq.GrantRecordKey::resourceTypeCode)
            .collect(Collectors.toCollection(LinkedHashSet::new));
        Map<String, Integer> rawTypeValues = typeResolutionService.batchResolveTypeValues(
            tenantId, "resource_type", resourceTypeCodes);
        Map<String, Integer> typeValues = rawTypeValues;
        for (String typeCode : resourceTypeCodes) {
            if (!typeValues.containsKey(typeCode)) {
                throw biz(AccessErrorCode.RESOURCE_TYPE_NOT_FOUND,
                    "resourceTypeCode not found: " + typeCode);
            }
        }

        List<ResourceResolveRequest> resourceRequests = allKeys.stream()
            .filter(key -> !isScopeAll(key))
            .map(key -> new ResourceResolveRequest(
                key.resourceTypeCode(), key.resourceCode(), key.codeType(), domainCode))
            .distinct()
            .toList();
        Map<ResourceResolveKey, Long> resourceIds = typeResolutionService
            .batchResolveResourceIds(tenantId, resourceRequests);

        List<OperationPermission> allOperations = operationPermissionDomainService
            .selectAllOperationsByTenant(tenantId);
        Set<String> knownOperationCodes = allOperations.stream()
            .map(OperationPermission::getCode).filter(Objects::nonNull)
            .collect(Collectors.toSet());

        Set<String> conditionCodes = new LinkedHashSet<>();
        // 空白串按非空收集：仅精确空串表示清除（契约三态），空白串走 20006 存在性预检
        // fail-closed（create 轨同口径——validateKeyShapes 拒空白，不静默清除）
        allKeys.stream().map(ApplyGrantPlanReq.GrantRecordKey::conditionCode)
            .filter(code -> code != null && !code.isEmpty()).forEach(conditionCodes::add);
        updateItems.stream().map(ApplyGrantPlanReq.UpdateItem::conditionCode)
            .filter(code -> code != null && !code.isEmpty()).forEach(conditionCodes::add);
        // 可变 map：内联轨随后并入同批创建的内联条件（T-PERM-048）
        Map<String, PermissionCondition> conditionsByCode = new LinkedHashMap<>();
        if (!conditionCodes.isEmpty()) {
            for (PermissionCondition condition : conditionDomainService.selectValidConditionsByCodes(tenantId, conditionCodes)) {
                // 双轨制定案①（T-PERM-048）：conditionCode 引用轨值域=MANAGED——内联条件 1:1
                // 属于创建它的授权记录，不可被显式 code 引用或共享（1:1 的 API 焊点）
                if (ConditionSource.INLINE.getValue().equals(condition.getSource())) {
                    throw biz(AccessErrorCode.CONDITION_INLINE_NOT_MANAGEABLE,
                        "conditionCode 不可引用内联条件（1:1 属于创建它的授权记录）: " + condition.getCode());
                }
                conditionsByCode.put(condition.getCode(), condition);
            }
        }
        for (String conditionCode : conditionCodes) {
            if (!conditionsByCode.containsKey(conditionCode)) {
                throw biz(AccessErrorCode.CONDITION_NOT_FOUND,
                    "conditionCode not found: " + conditionCode);
            }
        }
        // 内联创建轨（T-PERM-048 定案①；T-PERM-073 纯准备化）：create 键携带的内联定义
        // 不再先落库——按请求条目分配负数合成 ID 作为条件身份（同表达式不同条目不合并，
        // 契约 §11.4.1 PREVIEW_INLINE 语义），保存阶段由 materializeInlineConditions 物化；
        // 门禁随授权入口 ROLE:MANAGE 携带（定案②，本域不做条件写门禁）
        Map<ApplyGrantPlanReq.GrantRecordKey, Long> conditionIdByCreateKey = new HashMap<>();
        Map<Long, String> syntheticConditionRefs = new LinkedHashMap<>();
        List<PermissionGrantPlanDomainService.PendingInlineCreate> inlineCreates = new ArrayList<>();
        List<PermissionGrantPlanDomainService.PendingInlineUpdate> inlineUpdates = new ArrayList<>();
        List<String> createItemRefs = new ArrayList<>();
        long nextSynthetic = -1L;
        for (int index = 0; index < createItems.size(); index++) {
            ApplyGrantPlanReq.GrantRecordKey key = createItems.get(index).key();
            if (key.inlineCondition() != null && !conditionIdByCreateKey.containsKey(key)) {
                // 内联定义校验前移（2026-09-21 用户定案）：纯准备即拒畸形规则，预览/保存同源；
                // 写入仍由 materializeInlineConditions 承担（createInlineCondition 内同款校验幂等）
                conditionDomainService.assertConditionRulesValid(key.inlineCondition().conditionRules(),
                    Boolean.TRUE.equals(key.inlineCondition().gatewayEvaluable()));
                conditionIdByCreateKey.put(key, nextSynthetic);
                syntheticConditionRefs.put(nextSynthetic, "creates[" + index + "]");
                nextSynthetic--;
            }
        }

        // 更新/删除行的现绑定条件批量装载（T-PERM-048 内联轨）：update 轨编辑/换绑判定
        // 与 removes 回收候选都要读原 condition_id 的来源；级联子权限 conditionId 恒 null
        //（20043 不变量）不入装载面
        Set<Long> currentConditionIds = new LinkedHashSet<>();
        for (ApplyGrantPlanReq.UpdateItem update : updateItems) {
            Long conditionId = existingById.get(update.id()).getConditionId();
            if (conditionId != null) {
                currentConditionIds.add(conditionId);
            }
        }
        for (Long removeId : removeIdSet) {
            Long conditionId = existingById.get(removeId).getConditionId();
            if (conditionId != null) {
                currentConditionIds.add(conditionId);
            }
        }
        Map<Long, PermissionCondition> currentConditionsById = currentConditionIds.isEmpty() ? Map.of()
            : conditionDomainService.selectValidConditionsByIds(tenantId, currentConditionIds).stream()
                .collect(Collectors.toMap(PermissionCondition::getId, Function.identity()));
        // 内联回收候选（T-PERM-048 定案①回收轨）：原绑定条件随换绑/清除/删行失去引用的，
        // 收集其 id 交 apply 段在 removes/updates 落库后判定归零回收（来源过滤在回收侧）
        Set<Long> inlineRecycleCandidates = new LinkedHashSet<>();

        List<PreparedCreate> preparedCreates = new ArrayList<>();
        List<RoleResourcePermission> directCreates = new ArrayList<>();
        Set<PermissionGrantDomainService.GrantCheckKey> delegationKeys = new LinkedHashSet<>();
        List<PermissionGrantPlanDomainService.AuditPermissionKey> auditKeys = new ArrayList<>();
        LocalDateTime now = LocalDateTime.now();
        for (int index = 0; index < createItems.size(); index++) {
            ApplyGrantPlanReq.CreateItem create = createItems.get(index);
            RoleResourcePermission permission = toPermission(tenantId, roleId, domainCode,
                create.key(), create.parentPermissionId(), typeValues, resourceIds,
                allOperations, knownOperationCodes, conditionsByCode, conditionIdByCreateKey, now);
            List<RoleResourcePermission> children = create.childItems().stream()
                .map(key -> toPermission(tenantId, roleId, domainCode, key, null,
                    typeValues, resourceIds, allOperations, knownOperationCodes,
                    conditionsByCode, conditionIdByCreateKey, now))
                .toList();
            preparedCreates.add(new PreparedCreate(permission, children));
            directCreates.add(permission);
            delegationKeys.add(toGrantCheckKey(create.key()));
            create.childItems().stream().map(this::toGrantCheckKey).forEach(delegationKeys::add);
            auditKeys.add(toAuditKey("ADD", create.key()));
            create.childItems().forEach(key -> auditKeys.add(toAuditKey("ADD", key)));
            createItemRefs.add("creates[" + index + "]");
            if (create.key().inlineCondition() != null) {
                inlineCreates.add(new PermissionGrantPlanDomainService.PendingInlineCreate(
                    permission, create.key().inlineCondition(), "creates[" + index + "]"));
            }
        }

        permissionGrantDomainService.validateSingleManualGrants(
            existingPermissions, directCreates, removeIdSet);
        for (PreparedCreate create : preparedCreates) {
            if (!create.children().isEmpty()) {
                permissionGrantDomainService.validateSingleManualGrants(
                    List.of(), create.children(), Set.of());
            }
        }

        validateSubPermissions(tenantId, preparedCreates, existingById, typeValues);

        // 级联删除的子权限：apply 随主权限一并软删 depend_on 命中的行（租户口径，
        // 与 cascadeSoftDeleteChildren 一致），预检期快照其业务键；显式删除项去重
        List<RoleResourcePermission> cascadedChildren = removeIdSet.isEmpty() ? List.of()
            : rolePermissionMapper.selectValidByDependOns(tenantId, removeIdSet).stream()
                .filter(child -> !removeIdSet.contains(child.getId()))
                .toList();

        Set<Integer> updateTypeValues = updateItems.stream()
            .map(item -> existingById.get(item.id()).getResourceType())
            .filter(Objects::nonNull).collect(Collectors.toSet());
        for (Long removeId : removeIdSet) {
            Integer removeType = existingById.get(removeId).getResourceType();
            if (removeType != null) {
                updateTypeValues.add(removeType);
            }
        }
        for (RoleResourcePermission child : cascadedChildren) {
            if (child.getResourceType() != null) {
                updateTypeValues.add(child.getResourceType());
            }
        }
        Map<Integer, String> updateTypeCodes = typeResolutionService.batchResolveTypeCodes(
            tenantId, "resource_type", updateTypeValues);
        Set<Long> updateResourceIds = updateItems.stream()
            .map(item -> existingById.get(item.id()).getResourceEntityId())
            .filter(Objects::nonNull).collect(Collectors.toSet());
        for (Long removeId : removeIdSet) {
            Long removeResourceId = existingById.get(removeId).getResourceEntityId();
            if (removeResourceId != null) {
                updateResourceIds.add(removeResourceId);
            }
        }
        for (RoleResourcePermission child : cascadedChildren) {
            if (child.getResourceEntityId() != null) {
                updateResourceIds.add(child.getResourceEntityId());
            }
        }
        Map<Long, ResourceEntity> updateResources = updateResourceIds.isEmpty() ? Map.of()
            : resourceEntityDomainService.selectValidByIds(tenantId, updateResourceIds).stream()
                .collect(Collectors.toMap(ResourceEntity::getId, Function.identity()));

        List<RoleResourcePermission> preparedUpdates = new ArrayList<>();
        for (int index = 0; index < updateItems.size(); index++) {
            ApplyGrantPlanReq.UpdateItem update = updateItems.get(index);
            if (update.canGrant() == null && update.conditionCode() == null && update.inlineCondition() == null) {
                throw validation("An update must change canGrant, conditionCode or inlineCondition");
            }
            // 条件绑定二选一（T-PERM-048，与 validateKeyShapes 的 create 轨同款）：
            // conditionCode 非空（引用轨）与 inlineCondition（内联轨）同传拒绝——
            // 精确空串（""）+ inlineCondition 组合=换绑为内联，允许
            if (update.conditionCode() != null && !update.conditionCode().isEmpty()
                && update.inlineCondition() != null) {
                throw validation("conditionCode and inlineCondition are mutually exclusive");
            }
            // 计划变更在装载行的副本上构建：预览与保存共用本方法，预览的 before 视图与计划
            // 构建同事务同会话装载（MyBatis SESSION 一级缓存对同语句返回同一批实例），
            // 原地修改装载实体会污染调用方持有的改前快照（beforeDesired 按 C2 而非 C1 推导）
            RoleResourcePermission permission = copyOf(existingById.get(update.id()));
            Long originalConditionId = permission.getConditionId();
            if (update.canGrant() != null) {
                permission.setCanGrant(update.canGrant());
            }
            if (update.conditionCode() != null) {
                permission.setConditionId(update.conditionCode().isEmpty()
                    ? null : conditionsByCode.get(update.conditionCode()).getId());
            }
            // 内联编辑/换绑轨（T-PERM-048 定案①；T-PERM-073 纯准备化）：inlineCondition 非空 =
            // 该记录最终条件为该内联定义——现绑定为 INLINE → 就地编辑规则（1:1 保持，同 id，
            // 预览身份=EXISTING）；现绑定为 null/MANAGED → 换绑新建（合成 ID，预览身份=
            // PREVIEW_INLINE；上方互斥校验保证 conditionCode 此时为 null/精确空串）。
            // 定义写入延后到保存阶段 materializeInlineConditions；MANAGED 引用随换绑解除不回收
            if (update.inlineCondition() != null) {
                // 内联定义校验前移（2026-09-21 用户定案，同 create 轨）
                conditionDomainService.assertConditionRulesValid(update.inlineCondition().conditionRules(),
                    Boolean.TRUE.equals(update.inlineCondition().gatewayEvaluable()));
                PermissionCondition current = originalConditionId == null ? null
                    : currentConditionsById.get(originalConditionId);
                if (current != null && ConditionSource.INLINE.getValue().equals(current.getSource())) {
                    permission.setConditionId(current.getId());
                    inlineUpdates.add(new PermissionGrantPlanDomainService.PendingInlineUpdate(
                        permission, update.inlineCondition(), "updates[" + index + "]", true, current));
                } else {
                    long synthetic = nextSynthetic--;
                    permission.setConditionId(synthetic);
                    syntheticConditionRefs.put(synthetic, "updates[" + index + "]");
                    inlineUpdates.add(new PermissionGrantPlanDomainService.PendingInlineUpdate(
                        permission, update.inlineCondition(), "updates[" + index + "]", false, current));
                }
            }
            permissionGrantDomainService.validateGrantAttributes(permission);
            // 20042 条件启用状态（T-PERM-041）：仅 conditionCode 变更时校验——新条件 id
            // 与改前绑定一致视为存量保留（2026-08-30 设计定案：同 id 重写豁免，
            // 与前端 v3.1「未修改 conditionCode 允许保留」同口径）；清除与缺省不触发；
            // 内联轨不触发（内联条件 enabled 恒 true）
            if (update.conditionCode() != null && !update.conditionCode().isEmpty()) {
                PermissionCondition changedCondition = conditionsByCode.get(update.conditionCode());
                if (!Objects.equals(changedCondition.getId(), originalConditionId)) {
                    assertConditionEnabled(changedCondition, update.conditionCode());
                }
            }
            // 内联回收候选（T-PERM-048）：原绑定条件随换绑/清除失去本行引用 → 记候选
            //（MANAGED 来源候选由回收侧过滤跳过，不影响管理页条件）
            if (originalConditionId != null && !originalConditionId.equals(permission.getConditionId())) {
                inlineRecycleCandidates.add(originalConditionId);
            }
            permission.setUpdatedAt(now);
            preparedUpdates.add(permission);

            ResourceEntity resource = permission.getResourceEntityId() == null ? null
                : updateResources.get(permission.getResourceEntityId());
            OperationPermission operation = resolveOperationByBit(
                allOperations, permission.getResourceType(), permission.getGrantedBits());
            String resourceTypeCode = updateTypeCodes.get(permission.getResourceType());
            if (resourceTypeCode == null || operation == null
                || (!Boolean.TRUE.equals(permission.getScopeAll()) && resource == null)) {
                throw biz(AccessErrorCode.PERMISSION_NOT_FOUND,
                    "Permission definition has changed: " + permission.getId());
            }
            delegationKeys.add(new PermissionGrantDomainService.GrantCheckKey(
                resourceTypeCode,
                resource == null ? null : resource.getCode(),
                resource == null ? null : resource.getCodeType(),
                operation.getCode(),
                Boolean.TRUE.equals(permission.getScopeAll())
            ));
            auditKeys.add(new PermissionGrantPlanDomainService.AuditPermissionKey("UPDATE",
                resourceTypeCode, resource == null ? null : resource.getCode(),
                resource == null ? null : resource.getCodeType(), operation.getCode(),
                Boolean.TRUE.equals(permission.getScopeAll()) ? ScopeMode.ALL : ScopeMode.INSTANCE));
        }

        // removes 业务键快照（行随后被软删，事后不可回查；§5.8 diff_snapshot 规范聚合（原 §6.8）形状装配）。
        // 悬挂引用（资源实体/操作定义已不存在）降级为 null 键字段：删除不得被
        // 死引用阻塞（清理死引用正是删除的合法场景），update 路径维持既有严格判定
        for (Long removeId : removeIds) {
            auditKeys.add(buildRemoveAuditKey(
                existingById.get(removeId), updateResources, updateTypeCodes, allOperations));
            // 内联回收候选（T-PERM-048）：被删行的原绑定条件失去引用 → 记候选
            Long removedConditionId = existingById.get(removeId).getConditionId();
            if (removedConditionId != null) {
                inlineRecycleCandidates.add(removedConditionId);
            }
        }
        // 级联删除的子权限同记 REMOVE（实际被删除的行都要能按业务键检索到本次变更）
        for (RoleResourcePermission child : cascadedChildren) {
            auditKeys.add(buildRemoveAuditKey(child, updateResources, updateTypeCodes, allOperations));
        }

        verifyDelegation(tenantId, subjectId, domainCode, delegationKeys);
        // 本计划解析到的全部真实条件（引用轨 + 现绑定轨）——预览 EXISTING 渲染面
        Map<Long, PermissionCondition> resolvedConditions = new LinkedHashMap<>();
        conditionsByCode.values().forEach(condition -> resolvedConditions.put(condition.getId(), condition));
        currentConditionsById.values().forEach(condition -> resolvedConditions.put(condition.getId(), condition));
        return new PermissionGrantPlanDomainService.PlannedGrantPlan(tenantId, roleId,
            List.copyOf(preparedCreates), List.copyOf(createItemRefs),
            List.copyOf(preparedUpdates),
            List.copyOf(removeIds), Set.copyOf(delegationKeys), List.copyOf(auditKeys),
            Set.copyOf(inlineRecycleCandidates), List.copyOf(inlineCreates), List.copyOf(inlineUpdates),
            Map.copyOf(syntheticConditionRefs), Map.copyOf(resolvedConditions));
    }

    @Override
    public void apply(PreparedGrantPlan plan) {
        LocalDateTime now = LocalDateTime.now();
        if (!plan.removes().isEmpty()) {
            int affected = rolePermissionMapper.softDeleteBatch(plan.tenantId(), plan.removes(), now);
            if (affected != plan.removes().size()) {
                throw biz(AccessErrorCode.PERMISSION_NOT_FOUND);
            }
            rolePermissionMapper.cascadeSoftDeleteChildren(plan.tenantId(), plan.removes(), now);
        }
        for (RoleResourcePermission update : plan.updates()) {
            if (rolePermissionMapper.updateGrantAttributes(
                plan.tenantId(), plan.roleId(), update.getId(), update.getCanGrant(),
                update.getConditionId(), update.getUpdatedAt()) != 1) {
                throw biz(AccessErrorCode.PERMISSION_NOT_FOUND);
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
        // 内联回收（T-PERM-048 定案①回收轨）：removes/updates 已落库后判定引用归零的
        // INLINE 条件行同事务软删（apply 与 prevalidate 同处调用方单事务，取消/失败零残留）
        if (!plan.inlineRecycleCandidates().isEmpty()) {
            conditionDomainService.recycleOrphanInlineConditions(plan.tenantId(), plan.inlineRecycleCandidates());
        }
    }

    @Override
    public void seedGrants(Long tenantId, Long roleId, List<RoleResourcePermission> grants) {
        if (grants == null || grants.isEmpty()) {
            return;
        }
        Integer apiType = typeResolutionService.resolveTypeValue(tenantId, "resource_type", ResourceTypeCode.API);
        if (apiType != null && grants.stream().anyMatch(row -> apiType.equals(row.getResourceType()))) {
            rejectApiGrant(ResourceTypeCode.API);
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
        apply(new PreparedGrantPlan(tenantId, roleId, creates, List.of(), List.of(), Set.of(), List.of(), Set.of()));
    }

    /** 种子身份键（uk_role_resource_permission 身份列；不含可变属性 condition_id/can_grant） */
    private record SeedIdentity(Long resourceEntityId, Integer resourceType, Long grantedBits, Long dependOn,
                                boolean scopeAll, String grantSource) {
        static SeedIdentity of(RoleResourcePermission p) {
            return new SeedIdentity(p.getResourceEntityId(), p.getResourceType(), p.getGrantedBits(),
                p.getDependOn(), Boolean.TRUE.equals(p.getScopeAll()), p.getGrantSource());
        }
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
            Set<String> knownOperationCodes,
            Map<String, PermissionCondition> conditionsByCode,
            Map<ApplyGrantPlanReq.GrantRecordKey, Long> conditionIdByCreateKey,
            LocalDateTime now) {
        Integer resourceType = typeValues.get(key.resourceTypeCode());
        OperationPermission operation = resolveOperation(
            operations, resourceType, key.operationCode(), knownOperationCodes);
        boolean scopeAll = isScopeAll(key);
        Long resourceId = null;
        if (!scopeAll) {
            resourceId = resourceIds.get(new ResourceResolveKey(
                key.resourceTypeCode(), key.resourceCode(), key.codeType(), domainCode));
            if (resourceId == null) {
                throw biz(AccessErrorCode.RESOURCE_NOT_FOUND,
                    "resource not found: " + key.resourceCode());
            }
        }
        // 条件绑定二选一（T-PERM-048）：conditionCode（引用轨，值域 MANAGED）或
        // inlineCondition（内联轨——纯准备=负数合成 ID，保存阶段物化为真实 ID）
        Long conditionId = key.conditionCode() != null
            ? conditionsByCode.get(key.conditionCode()).getId()
            : conditionIdByCreateKey.get(key);
        RoleResourcePermission permission = new RoleResourcePermission();
        permission.setTenantId(tenantId);
        permission.setAbstractRoleId(roleId);
        permission.setResourceEntityId(resourceId);
        permission.setGrantedBits(operation.getBinaryBit());
        permission.setResourceType(resourceType);
        permission.setDependOn(parentPermissionId);
        permission.setScopeAll(scopeAll);
        permission.setCanGrant(Boolean.TRUE.equals(key.canGrant()));
        permission.setConditionId(conditionId);
        permission.setGrantSource(GrantSource.MANUAL.getValue());
        permission.setCreatedAt(now);
        permission.setUpdatedAt(now);
        permission.setDeleteFlag(0L);
        permissionGrantDomainService.validateGrantAttributes(permission);
        // 20042 条件启用状态（T-PERM-041）：create 新写入的条件必须启用中
        // （子权限带条件已被 20043 先行拦截，能携带条件到此处的均为主权限；
        // 仅引用轨判定——内联条件创建即 enabled=true 恒满足）
        if (key.conditionCode() != null) {
            assertConditionEnabled(conditionsByCode.get(key.conditionCode()), key.conditionCode());
        }
        return permission;
    }

    private void validateKeyShapes(List<ApplyGrantPlanReq.GrantRecordKey> keys) {
        for (ApplyGrantPlanReq.GrantRecordKey key : keys) {
            if (key == null || key.resourceTypeCode() == null || key.resourceTypeCode().isBlank()
                || key.operationCode() == null || key.operationCode().isBlank()
                || key.scopeMode() == null) {
                throw validation("Invalid grant record key");
            }
            if (isScopeAll(key)) {
                if (key.resourceCode() != null || key.codeType() != null) {
                    throw validation("ALL scope requires null resourceCode and codeType");
                }
            } else {
                if (key.resourceCode() == null || key.resourceCode().isBlank()) {
                    throw biz(AccessErrorCode.RESOURCE_CODE_REQUIRED);
                }
                if (key.codeType() == null || key.codeType().isBlank()) {
                    throw validation("INSTANCE scope requires codeType");
                }
            }
            if (key.conditionCode() != null && key.conditionCode().isBlank()) {
                throw biz(AccessErrorCode.CONDITION_NOT_FOUND,
                    "Create conditionCode cannot be blank");
            }
            // 条件绑定二选一（T-PERM-048）：conditionCode（引用轨）与 inlineCondition
            //（内联轨）同记录同时出现拒绝——引用语义与内联定义语义互斥
            if (key.conditionCode() != null && key.inlineCondition() != null) {
                throw validation("conditionCode and inlineCondition are mutually exclusive");
            }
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
            .filter(Objects::nonNull).collect(Collectors.toSet());
        Map<String, Long> domainIds = domainClassifyService.findDomainIdsByTypeCodes(
            tenantId, parentTypeCodes);
        Map<Long, DomainConfig> subPermByDomain = domainConfigDomainService.selectByTenantId(tenantId).stream()
            .filter(config -> ConfigType.SUB_PERM.getValue().equals(config.getConfigType()))
            .collect(Collectors.toMap(DomainConfig::getBizDomainId, Function.identity(),
                (left, right) -> left));
        for (ParentChildTypes relation : relations) {
            Long domainId = domainIds.get(relation.parentTypeCode());
            DomainConfig config = domainId == null ? null : subPermByDomain.get(domainId);
            for (String childTypeCode : relation.childTypeCodes()) {
                assertSubPermissionAllowed(config, relation.parentTypeCode(), childTypeCode);
            }
        }
        associations.validateGrantBindings(tenantId, bindings);
    }

    private static GrantBinding binding(
            RoleResourcePermission parent, RoleResourcePermission child) {
        return new GrantBinding(
            parent.getResourceType(), parent.getResourceEntityId(), child.getResourceType(), child.getResourceEntityId());
    }

    private void assertSubPermissionAllowed(DomainConfig config, String parentTypeCode,
                                            String childTypeCode) {
        // 写链路复用读接口同一策略解析器（读写同源，契约 §11.5 实现约束）
        SubPermissionPolicy policy = parseSubPermissionPolicy(config, parentTypeCode);
        if (!policy.allows(childTypeCode)) {
            throw biz(AccessErrorCode.SUB_PERMISSION_RESOURCE_TYPE_NOT_ALLOWED,
                "Child type " + childTypeCode + " is not allowed for parent type " + parentTypeCode
                    + " (" + policy.mode() + (policy.reason() == null ? "" : "/" + policy.reason()) + ")");
        }
    }

    /**
     * SUB_PERM 策略唯一解析入口（读接口直接序列化，写链路 prevalidate 复用 allows()）。
     * <p>
     * 判定优先级固定（契约 §11.5）：0 配置存在性（CONFIG_MISSING/CONFIG_EMPTY）→
     * 1 顶层通配 "*" → ALLOW_ALL；2 全量结构校验（JSON 失败或任一 allowed 项
     * parent_type 非非空字符串 / child_types 非数组 → CONFIG_INVALID）→
     * 3 无匹配 parent_type → PARENT_NOT_CONFIGURED；4 匹配项 child_types 含 "*" →
     * ALLOW_ALL；5 并集去重非空 → ALLOW_LIST（配置原文，不做码转换）；
     * 6 并集为空 → CHILD_TYPES_EMPTY。比较均大小写不敏感。
     * </p>
     *
     * @throws BizException parentResourceTypeCode 资源类型不存在（20007）
     */
    @Override
    public SubPermissionPolicy resolveSubPermissionPolicy(Long tenantId, String parentResourceTypeCode) {
        if (typeResolutionService.resolveTypeValue(tenantId, "resource_type", parentResourceTypeCode) == null) {
            throw biz(AccessErrorCode.RESOURCE_TYPE_NOT_FOUND,
                "parentResourceTypeCode not found: " + parentResourceTypeCode);
        }
        DomainConfig config = findSubPermConfigForParentType(tenantId, parentResourceTypeCode);
        return parseSubPermissionPolicy(config, parentResourceTypeCode);
    }

    /** 按父资源类型定位其所属域的 SUB_PERM 配置（域分类 + 全局域兜底口径同写链路批量路径） */
    private DomainConfig findSubPermConfigForParentType(Long tenantId, String parentTypeCode) {
        Map<String, Long> domainIds = domainClassifyService.findDomainIdsByTypeCodes(
            tenantId, Set.of(parentTypeCode));
        Long domainId = domainIds.get(parentTypeCode);
        if (domainId == null) {
            return null;
        }
        return domainConfigDomainService.selectByTenantId(tenantId).stream()
            .filter(existing -> ConfigType.SUB_PERM.getValue().equals(existing.getConfigType()))
            .filter(existing -> domainId.equals(existing.getBizDomainId()))
            .findFirst().orElse(null);
    }

    /** 从单条 SUB_PERM 配置解析策略（契约 §11.5 优先级 0-6；读写同源；包内可见供同包单测直测判定表） */
    SubPermissionPolicy parseSubPermissionPolicy(DomainConfig config, String parentTypeCode) {
        if (config == null) {
            return new SubPermissionPolicy(SubPermissionPolicy.Mode.ALLOW_NONE,
                "CONFIG_MISSING", List.of());
        }
        String extra = config.getExtra();
        if (extra == null || extra.isBlank()) {
            return new SubPermissionPolicy(SubPermissionPolicy.Mode.ALLOW_NONE,
                "CONFIG_EMPTY", List.of());
        }
        if ("*".equals(extra.trim())) {
            return new SubPermissionPolicy(SubPermissionPolicy.Mode.ALLOW_ALL, null, List.of());
        }
        List<String> matchedChildTypes = new ArrayList<>();
        boolean parentMatched = false;
        try {
            JsonNode allowed = objectMapper.readTree(extra).get("allowed");
            if (allowed == null || !allowed.isArray()) {
                throw new IllegalArgumentException("allowed must be an array");
            }
            for (JsonNode item : allowed) {
                // 全量结构校验：非匹配项不容错（无法证明属于其他父类型，属全局结构错误）；
                // parent_type 必须为非空字符串、child_types 必须为字符串数组（数字/布尔等
                // 非字符串标量按契约 §11.5 优先级 2 落 CONFIG_INVALID，不 asText 容错收编）
                JsonNode parentNode = item.path("parent_type");
                JsonNode childTypes = item.get("child_types");
                if (!parentNode.isTextual() || parentNode.asText().isBlank()
                    || childTypes == null || !childTypes.isArray()) {
                    throw new IllegalArgumentException("invalid allowed item");
                }
                for (JsonNode childType : childTypes) {
                    if (!childType.isTextual()) {
                        throw new IllegalArgumentException("invalid allowed child_type");
                    }
                }
                String configuredParent = parentNode.asText();
                if (!configuredParent.equalsIgnoreCase(parentTypeCode)) {
                    continue;
                }
                parentMatched = true;
                for (JsonNode childType : childTypes) {
                    matchedChildTypes.add(childType.asText());
                }
            }
        } catch (IllegalArgumentException exception) {
            return new SubPermissionPolicy(SubPermissionPolicy.Mode.ALLOW_NONE,
                "CONFIG_INVALID", List.of());
        } catch (Exception exception) {
            return new SubPermissionPolicy(SubPermissionPolicy.Mode.ALLOW_NONE,
                "CONFIG_INVALID", List.of());
        }
        if (!parentMatched) {
            return new SubPermissionPolicy(SubPermissionPolicy.Mode.ALLOW_NONE,
                "PARENT_NOT_CONFIGURED", List.of());
        }
        if (matchedChildTypes.stream().anyMatch("*"::equals)) {
            return new SubPermissionPolicy(SubPermissionPolicy.Mode.ALLOW_ALL, null, List.of());
        }
        // 并集去重（大小写不敏感，保留配置原文首次出现顺序）
        List<String> union = new ArrayList<>();
        for (String childType : matchedChildTypes) {
            if (childType == null || childType.isBlank()) {
                continue;
            }
            boolean duplicated = union.stream().anyMatch(existing -> existing.equalsIgnoreCase(childType));
            if (!duplicated) {
                union.add(childType);
            }
        }
        if (union.isEmpty()) {
            return new SubPermissionPolicy(SubPermissionPolicy.Mode.ALLOW_NONE,
                "CHILD_TYPES_EMPTY", List.of());
        }
        return new SubPermissionPolicy(SubPermissionPolicy.Mode.ALLOW_LIST, null, List.copyOf(union));
    }

    /** 子权限属性系统不变量（2026-08-08 产品确认）：create 形态的 conditionCode 必须 null、canGrant 必须 false；
     * 20043 同口径覆盖内联条件（T-PERM-048）：子权限不承载任何形态的条件绑定 */
    private static void assertChildKeyAttributes(ApplyGrantPlanReq.GrantRecordKey key) {
        if (key.conditionCode() != null || key.inlineCondition() != null || Boolean.TRUE.equals(key.canGrant())) {
            throw new BizException(AccessErrorCode.SUB_PERMISSION_ATTRIBUTE_NOT_ALLOWED.getCode(),
                "Child permission does not carry conditionCode/canGrant: "
                    + key.resourceTypeCode() + "/" + key.operationCode());
        }
    }

    /** 20042 条件启用状态：写入/变更的目标条件必须 enabled=true（存量保留豁免由调用方判定） */
    private static void assertConditionEnabled(PermissionCondition condition, String conditionCode) {
        if (!Boolean.TRUE.equals(condition.getEnabled())) {
            throw new BizException(AccessErrorCode.CONDITION_DISABLED.getCode(),
                "conditionCode is disabled: " + conditionCode);
        }
    }

    private OperationPermission resolveOperation(List<OperationPermission> operations,
                                                 Integer resourceType,
                                                 String operationCode,
                                                 Set<String> knownOperationCodes) {
        // 操作位空间按类型完全隔离（全局操作概念已退役）：仅匹配目标类型的专属定义
        // （入参与 DB 码均 raw 比对——大写由 DTO @Pattern 与定义侧锁保证，T-PERM-066）
        OperationPermission resolved = operations.stream()
            .filter(operation -> Objects.equals(operation.getResourceType(), resourceType))
            .filter(operation -> operationCode.equals(operation.getCode()))
            .findFirst().orElse(null);
        if (resolved != null) {
            return resolved;
        }
        if (knownOperationCodes.contains(operationCode)) {
            throw biz(AccessErrorCode.RESOURCE_TYPE_OPERATION_MISMATCH,
                "operationCode does not apply to resourceTypeCode: " + operationCode);
        }
        throw biz(AccessErrorCode.OPERATION_NOT_FOUND,
            "operationCode not found: " + operationCode);
    }

    private OperationPermission resolveOperationByBit(List<OperationPermission> operations,
                                                      Integer resourceType,
                                                      Long grantedBits) {
        return operations.stream()
            .filter(operation -> Objects.equals(operation.getResourceType(), resourceType))
            .filter(operation -> Objects.equals(operation.getBinaryBit(), grantedBits))
            .findFirst().orElse(null);
    }

    /** create 请求键 → 变更日志业务键快照（ADD） */
    private static PermissionGrantPlanDomainService.AuditPermissionKey toAuditKey(
            String changeType, ApplyGrantPlanReq.GrantRecordKey key) {
        return new PermissionGrantPlanDomainService.AuditPermissionKey(changeType,
            key.resourceTypeCode(), key.resourceCode(), key.codeType(),
            key.operationCode(), key.scopeMode());
    }

    /** 被删除行（显式 removes 与级联子权限共用）→ 变更日志业务键快照（REMOVE，悬挂引用降级 null 键字段） */
    private PermissionGrantPlanDomainService.AuditPermissionKey buildRemoveAuditKey(
            RoleResourcePermission permission,
            Map<Long, ResourceEntity> updateResources,
            Map<Integer, String> updateTypeCodes,
            List<OperationPermission> allOperations) {
        ResourceEntity resource = permission.getResourceEntityId() == null ? null
            : updateResources.get(permission.getResourceEntityId());
        OperationPermission operation = resolveOperationByBit(
            allOperations, permission.getResourceType(), permission.getGrantedBits());
        String resourceTypeCode = updateTypeCodes.get(permission.getResourceType());
        return new PermissionGrantPlanDomainService.AuditPermissionKey("REMOVE",
            resourceTypeCode, resource == null ? null : resource.getCode(),
            resource == null ? null : resource.getCodeType(),
            operation == null ? null : operation.getCode(),
            Boolean.TRUE.equals(permission.getScopeAll()) ? ScopeMode.ALL : ScopeMode.INSTANCE);
    }

    private PermissionGrantDomainService.GrantCheckKey toGrantCheckKey(
            ApplyGrantPlanReq.GrantRecordKey key) {
        return new PermissionGrantDomainService.GrantCheckKey(
            key.resourceTypeCode(), key.resourceCode(), key.codeType(), key.operationCode(),
            isScopeAll(key));
    }

    private void verifyDelegation(
            Long tenantId,
            Long subjectId,
            String domainCode,
            Set<PermissionGrantDomainService.GrantCheckKey> keys) {
        if (keys.isEmpty()) {
            return;
        }
        // 结果键=GrantCheckKey 元组本身（T-PERM-096：旧五段拼接串有碰撞对无法区分）；
        // 拒绝 message 中以 record toString 呈现完整键（契约锁 "Cannot delegate <key>; reason=" 形态）
        Map<PermissionGrantDomainService.GrantCheckKey, PermissionGrantDomainService.GrantCheckResult> results =
            permissionGrantDomainService.checkCanGrant(tenantId, subjectId, keys, domainCode);
        for (PermissionGrantDomainService.GrantCheckKey key : keys) {
            PermissionGrantDomainService.GrantCheckResult result = results.get(key);
            if (result == null || !result.canGrant()) {
                throw biz(AccessErrorCode.GRANT_CANNOT_DELEGATE,
                    "Cannot delegate " + key
                        + "; reason=" + (result == null ? "UNKNOWN" : result.reason()));
            }
        }
    }

    private boolean isScopeAll(ApplyGrantPlanReq.GrantRecordKey key) {
        return ScopeModeSupport.toScopeAllForGrant(
            key.scopeMode(), key.resourceCode(), key.codeType());
    }

    private void assertMutable(RoleResourcePermission permission) {
        if (permission == null) {
            return;
        }
        if (GrantSource.AUTO_DEP.getValue().equals(permission.getGrantSource())) {
            throw biz(AccessErrorCode.AUTO_DEP_READONLY);
        }
        // T-PERM-062：授权根种子同属只读边界——updates/removes/向其挂子权限一律拒绝；
        // 种子行经类型生命周期通道维护（创建/追加操作补种、所有者变更迁移、类型删除级联清理）
        if (GrantSource.AUTHORITY_ROOT.getValue().equals(permission.getGrantSource())) {
            throw biz(AccessErrorCode.AUTHORITY_ROOT_READONLY);
        }
        if (GrantSource.BOOTSTRAP_SEED.getValue().equals(permission.getGrantSource())) {
            throw biz(AccessErrorCode.BOOTSTRAP_SEED_READONLY);
        }
    }

    private void assertDistinct(Collection<Long> ids, String message) {
        if (ids.stream().anyMatch(Objects::isNull) || new HashSet<>(ids).size() != ids.size()) {
            throw validation(message);
        }
    }

    private void insertOne(RoleResourcePermission permission) {
        try {
            if (rolePermissionMapper.insert(permission) != 1) {
                throw biz(AccessErrorCode.PERMISSION_NOT_FOUND,
                    "Permission create did not affect exactly one row");
            }
        } catch (DataIntegrityViolationException exception) {
            throw translateUniqueViolation(exception);
        }
    }

    private void insertBatch(List<RoleResourcePermission> permissions) {
        try {
            if (rolePermissionMapper.insertBatch(permissions) != permissions.size()) {
                throw biz(AccessErrorCode.PERMISSION_NOT_FOUND,
                    "Permission create count does not match the plan");
            }
        } catch (DataIntegrityViolationException exception) {
            throw translateUniqueViolation(exception);
        }
    }

    private RuntimeException translateUniqueViolation(DataIntegrityViolationException exception) {
        if (DatabaseExceptionSupport.isUniqueViolation(exception,
            "uk_role_resource_permission_manual_direct", "uk_role_resource_permission")) {
            return biz(AccessErrorCode.DIRECT_PERMISSION_CONFLICT);
        }
        return exception;
    }

    private BizException validation(String message) {
        return new BizException(AccessErrorCode.VALIDATION_FAILED.getCode(), message);
    }

    private void rejectApiGrant(String resourceTypeCode) {
        if (ResourceTypeCode.API.equalsIgnoreCase(resourceTypeCode)) {
            throw biz(AccessErrorCode.PERM_INVALID_PARAM, "API 类型仅用于接口登记，不支持授权");
        }
    }

    private BizException biz(AccessErrorCode errorCode) {
        return new BizException(errorCode.getCode(), errorCode.getMessage());
    }

    private BizException biz(AccessErrorCode errorCode, String message) {
        return new BizException(errorCode.getCode(), message);
    }

    /** 计划构建专用行副本（全字段复制）：update 轨变更不回写 mapper 装载实体，保持调用方快照语义。 */
    private static RoleResourcePermission copyOf(RoleResourcePermission source) {
        RoleResourcePermission copy = new RoleResourcePermission();
        copy.setId(source.getId());
        copy.setTenantId(source.getTenantId());
        copy.setAbstractRoleId(source.getAbstractRoleId());
        copy.setResourceEntityId(source.getResourceEntityId());
        copy.setGrantedBits(source.getGrantedBits());
        copy.setResourceType(source.getResourceType());
        copy.setDependOn(source.getDependOn());
        copy.setScopeAll(source.getScopeAll());
        copy.setCanGrant(source.getCanGrant());
        copy.setConditionId(source.getConditionId());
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

    private record ParentChildTypes(String parentTypeCode, List<String> childTypeCodes) {}
}
