package cn.ac.fage.accessmesh.access.grant.service.domain.impl;

import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceAssociationDomainService;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceAssociationDomainService.GrantBinding;

import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.ac.fage.accessmesh.access.grant.dto.req.ApplyGrantPlanReq;
import cn.ac.fage.accessmesh.access.resource.dto.req.ResourceResolveKey;
import cn.ac.fage.accessmesh.access.resource.dto.req.ResourceResolveRequest;
import cn.ac.fage.accessmesh.access.type.entity.OperationPermission;
import cn.ac.fage.accessmesh.access.type.entity.TypeDefinition;
import cn.ac.fage.accessmesh.access.rule.entity.PermissionCondition;
import cn.ac.fage.accessmesh.access.resource.entity.ResourceEntity;
import cn.ac.fage.accessmesh.access.grant.entity.RoleResourcePermission;
import cn.ac.fage.accessmesh.access.rule.enums.ConditionSource;
import cn.ac.fage.accessmesh.access.grant.enums.GrantSource;
import cn.ac.fage.accessmesh.access.type.enums.ResourceTypeCode;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.type.service.domain.OperationPermissionDomainService;
import cn.ac.fage.accessmesh.access.type.service.domain.ResourceTypeRelationDomainService;
import cn.ac.fage.accessmesh.access.type.service.domain.TypeDefinitionDomainService;
import cn.ac.fage.accessmesh.access.grant.mapper.RoleResourcePermissionMapper;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceEntityDomainService;
import cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConditionDomainService;
import cn.ac.fage.accessmesh.access.grant.service.domain.PermissionGrantDomainService;
import cn.ac.fage.accessmesh.access.grant.service.domain.PermissionGrantPlanDomainService;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.access.grant.util.DatabaseExceptionSupport;
import cn.ac.fage.accessmesh.access.engine.util.ScopeModeSupport;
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
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 聚合授权计划领域实现：先一次性解析并校验完整计划，再执行记录级变更。预检管线由 {@link #prepare}
 * 按预检阶段顺序编排四个内部组件（结构校验、解析装配、规则守卫、委托校验）。
 */
@Service
public class PermissionGrantPlanDomainServiceImpl implements PermissionGrantPlanDomainService {

    private final TypeResolutionService typeResolutionService;
    private final PermissionGrantDomainService permissionGrantDomainService;
    private final PermissionConditionDomainService conditionDomainService;
    private final RoleResourcePermissionMapper rolePermissionMapper;
    private final ResourceEntityDomainService resourceEntityDomainService;
    private final OperationPermissionDomainService operationPermissionDomainService;
    private final TypeDefinitionDomainService typeDefinitionDomainService;
    private final ResourceTypeRelationDomainService resourceTypeRelationDomainService;
    private final cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService subjectDomainService;
    private final ResourceAssociationDomainService associations;
    private final cn.ac.fage.accessmesh.access.grant.service.domain.RoleGrantVersionDomainService roleGrantVersionDomainService;

    public PermissionGrantPlanDomainServiceImpl(
            TypeResolutionService typeResolutionService,
            PermissionGrantDomainService permissionGrantDomainService,
            PermissionConditionDomainService conditionDomainService,
            RoleResourcePermissionMapper rolePermissionMapper,
            ResourceEntityDomainService resourceEntityDomainService,
            OperationPermissionDomainService operationPermissionDomainService,
            TypeDefinitionDomainService typeDefinitionDomainService,
            ResourceTypeRelationDomainService resourceTypeRelationDomainService,
            cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService subjectDomainService,
            ResourceAssociationDomainService associations,
            cn.ac.fage.accessmesh.access.grant.service.domain.RoleGrantVersionDomainService roleGrantVersionDomainService) {
        this.typeResolutionService = typeResolutionService;
        this.permissionGrantDomainService = permissionGrantDomainService;
        this.conditionDomainService = conditionDomainService;
        this.rolePermissionMapper = rolePermissionMapper;
        this.resourceEntityDomainService = resourceEntityDomainService;
        this.operationPermissionDomainService = operationPermissionDomainService;
        this.typeDefinitionDomainService = typeDefinitionDomainService;
        this.resourceTypeRelationDomainService = resourceTypeRelationDomainService;
        this.subjectDomainService = subjectDomainService;
        this.associations = associations;
        this.roleGrantVersionDomainService = roleGrantVersionDomainService;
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

    // ======================================================================
    // 授权计划预检管线（T-ACCESS-171）：prepare 只负责按阶段编排，步骤方法按四个内部组件分组——
    // 结构校验（只读请求本身）、解析装配（装载既有行、解析身份与定义、构建计划行）、
    // 规则守卫（对已装载事实的拒绝判定）与委托校验。步骤顺序即引擎实现「预检阶段顺序」表。
    // ======================================================================

    /**
     * 授权计划预检管线（保存与预览共用）：按预检阶段顺序编排四个内部组件的步骤。任一步骤拒绝即抛出
     * 该步骤的错误码，后续步骤不再执行；阶段内容、顺序与错误码见引擎实现「预检阶段顺序」表与契约 §11.4。
     */
    @Override
    public PermissionGrantPlanDomainService.PlannedGrantPlan prepare(Long tenantId, Long subjectId, Long roleId,
                                                                     String domainCode,
                                                                     ApplyGrantPlanReq.GrantPlan plan) {
        PlanContext ctx = new PlanContext(tenantId, subjectId, roleId, domainCode, plan);
        validatePlanShape(ctx);
        loadExistingRows(ctx);
        assertTouchedRowsEditable(ctx);
        validateCreateItemRules(ctx);
        resolveIdentities(ctx);
        buildCreates(ctx);
        assertUniquenessAndSubPermissions(ctx);
        resolveUpdateDefinitions(ctx);
        buildUpdates(ctx);
        collectRemoveRecycleCandidates(ctx);
        checkDelegation(ctx);
        return toPlannedPlan(ctx);
    }

    // ----------------------------------------------------------------------
    // 内部组件一：结构校验——只读请求本身，不触库
    // ----------------------------------------------------------------------

    /** 阶段 1 计划形状：API 类型拒绝、空计划、updates/removes 各自不重复且互斥。 */
    private void validatePlanShape(PlanContext ctx) {
        List<ApplyGrantPlanReq.CreateItem> createItems = ctx.plan.createItems();
        for (ApplyGrantPlanReq.CreateItem create : createItems) {
            rejectApiGrant(create.key().resourceTypeCode());
            create.childItems().forEach(child -> rejectApiGrant(child.resourceTypeCode()));
        }
        List<ApplyGrantPlanReq.UpdateItem> updateItems = ctx.plan.updateItems();
        List<Long> removeIds = ctx.plan.removeIds();
        if (createItems.isEmpty() && updateItems.isEmpty() && removeIds.isEmpty()) {
            throw biz(AccessErrorCode.GRANT_REQUEST_EMPTY);
        }

        assertDistinct(updateItems.stream().map(ApplyGrantPlanReq.UpdateItem::id).toList(),
            "plan.updates contains duplicate id");
        assertDistinct(removeIds, "plan.removes contains duplicate id");
        ctx.createItems = createItems;
        ctx.updateItems = updateItems;
        ctx.removeIds = removeIds;
        ctx.updateIds = updateItems.stream().map(ApplyGrantPlanReq.UpdateItem::id)
            .collect(Collectors.toSet());
        ctx.removeIdSet = new HashSet<>(removeIds);
        if (!java.util.Collections.disjoint(ctx.updateIds, ctx.removeIdSet)) {
            throw validation("The same permission id cannot be updated and removed");
        }
    }

    private void assertDistinct(Collection<Long> ids, String message) {
        if (ids.stream().anyMatch(Objects::isNull) || new HashSet<>(ids).size() != ids.size()) {
            throw validation(message);
        }
    }

    private void rejectApiGrant(String resourceTypeCode) {
        if (ResourceTypeCode.API.equalsIgnoreCase(resourceTypeCode)) {
            throw biz(AccessErrorCode.PERM_INVALID_PARAM, "API 类型仅用于接口登记，不支持授权");
        }
    }
    // ----------------------------------------------------------------------
    // 内部组件二：解析装配——装载既有行、解析身份与定义、构建计划行
    // ----------------------------------------------------------------------

    /** 阶段 2 装载：角色现有授权行，后续步骤按 id 取用。 */
    private void loadExistingRows(PlanContext ctx) {
        ctx.existingPermissions = rolePermissionMapper.selectValidByRoleId(ctx.tenantId, ctx.roleId);
        ctx.existingById = ctx.existingPermissions.stream()
            .collect(Collectors.toMap(RoleResourcePermission::getId, Function.identity()));
    }

    /** 阶段 4 身份解析：资源类型值与资源实例、操作定义、条件（引用轨与内联轨的合成身份）及现绑定条件。 */
    private void resolveIdentities(PlanContext ctx) {
        Set<String> resourceTypeCodes = ctx.allKeys.stream()
            .map(ApplyGrantPlanReq.GrantRecordKey::resourceTypeCode)
            .collect(Collectors.toCollection(LinkedHashSet::new));
        Map<String, Integer> rawTypeValues = typeResolutionService.batchResolveTypeValues(
            ctx.tenantId, "resource_type", resourceTypeCodes);
        ctx.typeValues = rawTypeValues;
        for (String typeCode : resourceTypeCodes) {
            if (!ctx.typeValues.containsKey(typeCode)) {
                throw biz(AccessErrorCode.RESOURCE_TYPE_NOT_FOUND,
                    "resourceTypeCode not found: " + typeCode);
            }
        }

        List<ResourceResolveRequest> resourceRequests = ctx.allKeys.stream()
            .filter(key -> !isScopeAll(key))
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
        // 适用性判定与被更新行按操作位反查操作码共用这一份结果；集合为空时不产生 SQL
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
        // 可变 map：内联轨随后并入同批创建的内联条件（T-PERM-048）
        ctx.conditionsByCode = new LinkedHashMap<>();
        if (!conditionCodes.isEmpty()) {
            for (PermissionCondition condition : conditionDomainService.selectValidConditionsByCodes(ctx.tenantId, conditionCodes)) {
                // 双轨制定案①（T-PERM-048）：conditionCode 引用轨值域=MANAGED——内联条件 1:1
                // 属于创建它的授权记录，不可被显式 code 引用或共享（1:1 的 API 焊点）
                if (ConditionSource.INLINE.getValue().equals(condition.getSource())) {
                    throw biz(AccessErrorCode.CONDITION_INLINE_NOT_MANAGEABLE,
                        "conditionCode 不可引用内联条件（1:1 属于创建它的授权记录）: " + condition.getCode());
                }
                ctx.conditionsByCode.put(condition.getCode(), condition);
            }
        }
        for (String conditionCode : conditionCodes) {
            if (!ctx.conditionsByCode.containsKey(conditionCode)) {
                throw biz(AccessErrorCode.CONDITION_NOT_FOUND,
                    "conditionCode not found: " + conditionCode);
            }
        }
        // 内联创建轨（T-PERM-048 定案①；T-PERM-073 纯准备化）：create 键携带的内联定义
        // 不再先落库——按请求条目分配负数合成 ID 作为条件身份（同表达式不同条目不合并，
        // 契约 §11.4.1 PREVIEW_INLINE 语义），保存阶段由 materializeInlineConditions 物化；
        // 门禁随授权入口 ROLE:MANAGE 携带（定案②，本域不做条件写门禁）
        for (int index = 0; index < ctx.createItems.size(); index++) {
            ApplyGrantPlanReq.GrantRecordKey key = ctx.createItems.get(index).key();
            if (key.inlineCondition() != null && !ctx.conditionIdByCreateKey.containsKey(key)) {
                // 内联定义校验前移（2026-09-21 用户定案）：纯准备即拒畸形规则，预览/保存同源；
                // 写入仍由 materializeInlineConditions 承担（createInlineCondition 内同款校验幂等）
                conditionDomainService.assertConditionRulesValid(key.inlineCondition().conditionRules(),
                    Boolean.TRUE.equals(key.inlineCondition().gatewayEvaluable()));
                ctx.conditionIdByCreateKey.put(key, ctx.nextSynthetic);
                ctx.syntheticConditionRefs.put(ctx.nextSynthetic, "creates[" + index + "]");
                ctx.nextSynthetic--;
            }
        }

        // 更新/删除行的现绑定条件批量装载（T-PERM-048 内联轨）：update 轨编辑/换绑判定
        // 与 removes 回收候选都要读原 condition_id 的来源；级联子权限 conditionId 恒 null
        //（20043 不变量）不入装载面
        Set<Long> currentConditionIds = new LinkedHashSet<>();
        for (ApplyGrantPlanReq.UpdateItem update : ctx.updateItems) {
            Long conditionId = ctx.existingById.get(update.id()).getConditionId();
            if (conditionId != null) {
                currentConditionIds.add(conditionId);
            }
        }
        for (Long removeId : ctx.removeIdSet) {
            Long conditionId = ctx.existingById.get(removeId).getConditionId();
            if (conditionId != null) {
                currentConditionIds.add(conditionId);
            }
        }
        ctx.currentConditionsById = currentConditionIds.isEmpty() ? Map.of()
            : conditionDomainService.selectValidConditionsByIds(ctx.tenantId, currentConditionIds).stream()
                .collect(Collectors.toMap(PermissionCondition::getId, Function.identity()));
    }

    /** 阶段 5 构建新建行：按 creates 顺序逐项构建主权限与子权限，收集委托键与待物化的内联条件。 */
    private void buildCreates(PlanContext ctx) {
        ctx.now = LocalDateTime.now();
        for (int index = 0; index < ctx.createItems.size(); index++) {
            ApplyGrantPlanReq.CreateItem create = ctx.createItems.get(index);
            RoleResourcePermission permission = toPermission(ctx.tenantId, ctx.roleId, ctx.domainCode,
                create.key(), create.parentPermissionId(), ctx.typeValues, ctx.resourceIds,
                ctx.operations, ctx.conditionsByCode, ctx.conditionIdByCreateKey, ctx.now);
            List<RoleResourcePermission> children = create.childItems().stream()
                .map(key -> toPermission(ctx.tenantId, ctx.roleId, ctx.domainCode, key, null,
                    ctx.typeValues, ctx.resourceIds, ctx.operations,
                    ctx.conditionsByCode, ctx.conditionIdByCreateKey, ctx.now))
                .toList();
            ctx.preparedCreates.add(new PreparedCreate(permission, children));
            ctx.directCreates.add(permission);
            ctx.delegationKeys.add(toGrantCheckKey(create.key()));
            create.childItems().stream().map(this::toGrantCheckKey).forEach(ctx.delegationKeys::add);
            ctx.createItemRefs.add("creates[" + index + "]");
            if (create.key().inlineCondition() != null) {
                ctx.inlineCreates.add(new PermissionGrantPlanDomainService.PendingInlineCreate(
                    permission, create.key().inlineCondition(), "creates[" + index + "]"));
            }
        }
    }

    /** 阶段 7 更新行定义解析：被更新行的类型码与资源实例（「权限定义已变更」守卫与委托键解析用）。 */
    private void resolveUpdateDefinitions(PlanContext ctx) {
        ctx.updateTypeCodes = typeResolutionService.batchResolveTypeCodes(
            ctx.tenantId, "resource_type", ctx.updateTypeValues);
        Set<Long> updateResourceIds = ctx.updateItems.stream()
            .map(item -> ctx.existingById.get(item.id()).getResourceEntityId())
            .filter(Objects::nonNull).collect(Collectors.toSet());
        ctx.updateResources = updateResourceIds.isEmpty() ? Map.of()
            : resourceEntityDomainService.selectValidByIds(ctx.tenantId, updateResourceIds).stream()
                .collect(Collectors.toMap(ResourceEntity::getId, Function.identity()));
    }

    /** 阶段 8/9 构建更新行：在装载行副本上应用变更并逐项判定，换绑或清除的原绑定条件记为内联回收候选。 */
    private void buildUpdates(PlanContext ctx) {
        for (int index = 0; index < ctx.updateItems.size(); index++) {
            ApplyGrantPlanReq.UpdateItem update = ctx.updateItems.get(index);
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
            RoleResourcePermission permission = copyOf(ctx.existingById.get(update.id()));
            Long originalConditionId = permission.getConditionId();
            if (update.canGrant() != null) {
                permission.setCanGrant(update.canGrant());
            }
            if (update.conditionCode() != null) {
                permission.setConditionId(update.conditionCode().isEmpty()
                    ? null : ctx.conditionsByCode.get(update.conditionCode()).getId());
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
                    : ctx.currentConditionsById.get(originalConditionId);
                if (current != null && ConditionSource.INLINE.getValue().equals(current.getSource())) {
                    permission.setConditionId(current.getId());
                    ctx.inlineUpdates.add(new PermissionGrantPlanDomainService.PendingInlineUpdate(
                        permission, update.inlineCondition(), "updates[" + index + "]", true, current));
                } else {
                    long synthetic = ctx.nextSynthetic--;
                    permission.setConditionId(synthetic);
                    ctx.syntheticConditionRefs.put(synthetic, "updates[" + index + "]");
                    ctx.inlineUpdates.add(new PermissionGrantPlanDomainService.PendingInlineUpdate(
                        permission, update.inlineCondition(), "updates[" + index + "]", false, current));
                }
            }
            permissionGrantDomainService.validateGrantAttributes(permission);
            // 20042 条件启用状态（T-PERM-041）：仅 conditionCode 变更时校验——新条件 id
            // 与改前绑定一致视为存量保留（2026-08-30 设计定案：同 id 重写豁免，
            // 与前端 v3.1「未修改 conditionCode 允许保留」同口径）；清除与缺省不触发；
            // 内联轨不触发（内联条件 enabled 恒 true）
            if (update.conditionCode() != null && !update.conditionCode().isEmpty()) {
                PermissionCondition changedCondition = ctx.conditionsByCode.get(update.conditionCode());
                if (!Objects.equals(changedCondition.getId(), originalConditionId)) {
                    assertConditionEnabled(changedCondition, update.conditionCode());
                }
            }
            // 内联回收候选（T-PERM-048）：原绑定条件随换绑/清除失去本行引用 → 记候选
            //（MANAGED 来源候选由回收侧过滤跳过，不影响管理页条件）
            if (originalConditionId != null && !originalConditionId.equals(permission.getConditionId())) {
                ctx.inlineRecycleCandidates.add(originalConditionId);
            }
            permission.setUpdatedAt(ctx.now);
            ctx.preparedUpdates.add(permission);

            ResourceEntity resource = permission.getResourceEntityId() == null ? null
                : ctx.updateResources.get(permission.getResourceEntityId());
            OperationPermission operation = resolveOperationByBit(
                ctx.operations, permission.getResourceType(), permission.getGrantedBits());
            String resourceTypeCode = ctx.updateTypeCodes.get(permission.getResourceType());
            if (resourceTypeCode == null || operation == null
                || (!Boolean.TRUE.equals(permission.getScopeAll()) && resource == null)) {
                throw biz(AccessErrorCode.PERMISSION_NOT_FOUND,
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

    /** 阶段 9 内联回收候选：被删除行的原绑定条件随行删除失去引用。 */
    private void collectRemoveRecycleCandidates(PlanContext ctx) {
        for (Long removeId : ctx.removeIds) {
            Long removedConditionId = ctx.existingById.get(removeId).getConditionId();
            if (removedConditionId != null) {
                ctx.inlineRecycleCandidates.add(removedConditionId);
            }
        }
    }

    /** 组装计划：引用轨与现绑定轨的全部真实条件并入预览 EXISTING 渲染面。 */
    private static PermissionGrantPlanDomainService.PlannedGrantPlan toPlannedPlan(PlanContext ctx) {
        Map<Long, PermissionCondition> resolvedConditions = new LinkedHashMap<>();
        ctx.conditionsByCode.values().forEach(condition -> resolvedConditions.put(condition.getId(), condition));
        ctx.currentConditionsById.values().forEach(condition -> resolvedConditions.put(condition.getId(), condition));
        return new PermissionGrantPlanDomainService.PlannedGrantPlan(ctx.tenantId, ctx.roleId,
            List.copyOf(ctx.preparedCreates), List.copyOf(ctx.createItemRefs),
            List.copyOf(ctx.preparedUpdates),
            List.copyOf(ctx.removeIds), Set.copyOf(ctx.delegationKeys),
            Set.copyOf(ctx.inlineRecycleCandidates), List.copyOf(ctx.inlineCreates), List.copyOf(ctx.inlineUpdates),
            Map.copyOf(ctx.syntheticConditionRefs), Map.copyOf(resolvedConditions));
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
            Map<ApplyGrantPlanReq.GrantRecordKey, Long> conditionIdByCreateKey,
            LocalDateTime now) {
        Integer resourceType = typeValues.get(key.resourceTypeCode());
        OperationPermission operation = resolveOperation(operations, resourceType, key.operationCode());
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

    /** 新建项的操作定义解析：只匹配目标类型的同码定义，该类型下没有同码定义返回 20005
     *  （不区分操作码是否存在于其他资源类型，T-PERM-125） */
    private OperationPermission resolveOperation(List<OperationPermission> operations,
                                                 Integer resourceType,
                                                 String operationCode) {
        // 操作位空间按类型完全隔离（全局操作概念已退役）：仅匹配目标类型的专属定义
        // （入参与 DB 码均 raw 比对——大写由 DTO @Pattern 与定义侧锁保证，T-PERM-066）
        return operations.stream()
            .filter(operation -> Objects.equals(operation.getResourceType(), resourceType))
            .filter(operation -> operationCode.equals(operation.getCode()))
            .findFirst()
            .orElseThrow(() -> biz(AccessErrorCode.OPERATION_NOT_FOUND,
                "operationCode not found: " + operationCode));
    }

    private OperationPermission resolveOperationByBit(List<OperationPermission> operations,
                                                      Integer resourceType,
                                                      Long grantedBits) {
        return operations.stream()
            .filter(operation -> Objects.equals(operation.getResourceType(), resourceType))
            .filter(operation -> Objects.equals(operation.getBinaryBit(), grantedBits))
            .findFirst().orElse(null);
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
    // ----------------------------------------------------------------------
    // 内部组件三：规则守卫——对已装载事实的拒绝判定
    // ----------------------------------------------------------------------

    /** 阶段 2 守卫：触达的 API 类型行、被引用 id 的存在性、墓碑孪生行、只读来源行与子权限更新。 */
    private void assertTouchedRowsEditable(PlanContext ctx) {
        Set<Long> touchedIds = new HashSet<>(ctx.removeIdSet);
        touchedIds.addAll(ctx.updateIds);
        ctx.createItems.stream().map(ApplyGrantPlanReq.CreateItem::parentPermissionId)
            .filter(Objects::nonNull).forEach(touchedIds::add);
        if (!touchedIds.isEmpty()) {
            Integer apiType = typeResolutionService.resolveTypeValue(ctx.tenantId, "resource_type", ResourceTypeCode.API);
            if (apiType != null && ctx.existingPermissions.stream().anyMatch(row -> touchedIds.contains(row.getId())
                && apiType.equals(row.getResourceType()))) {
                rejectApiGrant(ResourceTypeCode.API);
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
                throw biz(code, "Permission id not found: " + referencedId);
            }
        }

        // 2026-10-06 bootstrap 校验方案 A（拍板）：固定图墓碑身份写守卫——updates/removes/
        // 挂子权限三触点（referencedIds 全集）不可触达「存在 BOOTSTRAP_SEED 墓碑身份」的非种子行。
        // 防护与危险点重合（全实例全形态生效，不依赖 bootstrap 开关）；真旧库无墓碑天然不触发，
        // 由启动检查兜底。对齐 T-ACCESS-062「条件化启动检查+无条件写路径兜底」既有模式
        assertNotTombstonedSeedIdentity(ctx.tenantId, ctx.roleId, ctx.existingById, referencedIds);

        for (Long id : ctx.updateIds) {
            assertMutable(ctx.existingById.get(id));
            RoleResourcePermission permission = ctx.existingById.get(id);
            // 子权限 update 一律 20043（契约 §11.4 错误优先级②：先于空变更/父被删等其余拒绝路径）
            if (permission.getDependOn() != null) {
                throw biz(AccessErrorCode.SUB_PERMISSION_ATTRIBUTE_NOT_ALLOWED,
                    "Cannot update a child permission: " + id);
            }
        }
        for (Long id : ctx.removeIdSet) {
            assertMutable(ctx.existingById.get(id));
        }
    }

    /** 阶段 3 新建项的键：按请求顺序逐项判定父子结构与子权限属性，最后校验键的形状。 */
    private void validateCreateItemRules(PlanContext ctx) {
        ctx.allKeys = new ArrayList<>();
        for (ApplyGrantPlanReq.CreateItem create : ctx.createItems) {
            if (create.parentPermissionId() != null && !create.childItems().isEmpty()) {
                throw validation("A child create cannot contain children");
            }
            if (create.parentPermissionId() != null) {
                RoleResourcePermission parent = ctx.existingById.get(create.parentPermissionId());
                if (parent.getDependOn() != null) {
                    throw biz(AccessErrorCode.PARENT_PERMISSION_NOT_TOP_LEVEL);
                }
                if (ctx.removeIdSet.contains(parent.getId())) {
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
            ctx.allKeys.add(create.key());
            ctx.allKeys.addAll(create.childItems());
        }
        validateKeyShapes(ctx.allKeys);
    }

    /** 阶段 6 唯一性与子权限：直接授权唯一性（按 removes 生效后的状态查重）、子权限类型策略与资源关联绑定。 */
    private void assertUniquenessAndSubPermissions(PlanContext ctx) {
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

    /**
     * 固定图墓碑身份（资源类型、范围、资源实体；对齐 bootstrap 侧 GrantIdentity 语义）。墓碑按身份归并出
     * 被离线撤销的种子操作位：同一资源上其他操作的合法授权行不因单个操作的墓碑被锁定（T-ACCESS-171）；
     * 操作位掩码去除后，操作维度改以 operationPermissionId 表达（T-ACCESS-172）。
     */
    private record TombstoneIdentity(Integer resourceType, boolean scopeAll, Long resourceEntityId) {
        static TombstoneIdentity of(RoleResourcePermission p) {
            return new TombstoneIdentity(p.getResourceType(), Boolean.TRUE.equals(p.getScopeAll()),
                p.getResourceEntityId());
        }
    }

    /**
     * 固定图墓碑身份写守卫（2026-10-06 bootstrap 校验方案 A，用户拍板）。
     * <p>
     * 管理角色上，操作位命中「BOOTSTRAP_SEED 软删墓碑身份」上被撤销操作位的非种子行（离线撤销
     * 种子后经授权页重授形成的孪生行）不可再撤/改/挂子权限——放任编辑会静默固化固定图冲突形态。仅当触达行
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
        // 身份 → 该身份上被离线撤销的种子操作位（同身份多枚墓碑按位合并）
        Map<TombstoneIdentity, Long> tombstonedBits = new HashMap<>();
        for (RoleResourcePermission tombstone : rolePermissionMapper
            .selectSoftDeletedByRoleIds(tenantId, java.util.Set.of(roleId))) {
            if (GrantSource.BOOTSTRAP_SEED.getValue().equals(tombstone.getGrantSource())) {
                tombstonedBits.merge(TombstoneIdentity.of(tombstone),
                    Objects.requireNonNullElse(tombstone.getGrantedBits(), 0L), (left, right) -> left | right);
            }
        }
        for (RoleResourcePermission row : touched) {
            long revokedBits = tombstonedBits.getOrDefault(TombstoneIdentity.of(row), 0L);
            if ((Objects.requireNonNullElse(row.getGrantedBits(), 0L) & revokedBits) != 0L) {
                throw biz(AccessErrorCode.BOOTSTRAP_TOMBSTONE_TWIN_READONLY,
                    "Fixed-graph tombstoned seed identity row: " + row.getId());
            }
        }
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

    /** 子权限属性系统不变量（2026-08-08 产品确认）：create 形态的 conditionCode 必须 null、canGrant 必须 false；
     * 20043 同口径覆盖内联条件（T-PERM-048）：子权限不承载任何形态的条件绑定 */
    private static void assertChildKeyAttributes(ApplyGrantPlanReq.GrantRecordKey key) {
        if (key.conditionCode() != null || key.inlineCondition() != null || Boolean.TRUE.equals(key.canGrant())) {
            throw new BizException(AccessErrorCode.SUB_PERMISSION_ATTRIBUTE_NOT_ALLOWED.getCode(),
                "Child permission does not carry conditionCode/canGrant: "
                    + key.resourceTypeCode() + "/" + key.operationCode());
        }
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

    /** 20042 条件启用状态：写入/变更的目标条件必须 enabled=true（存量保留豁免由调用方判定） */
    private static void assertConditionEnabled(PermissionCondition condition, String conditionCode) {
        if (!Boolean.TRUE.equals(condition.getEnabled())) {
            throw new BizException(AccessErrorCode.CONDITION_DISABLED.getCode(),
                "conditionCode is disabled: " + conditionCode);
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
                    throw biz(AccessErrorCode.SUB_PERMISSION_RESOURCE_TYPE_NOT_ALLOWED,
                        "Child type " + childTypeCode + " is not allowed for parent type " + relation.parentTypeCode()
                            + " (" + policy.mode() + (policy.reason() == null ? "" : "/" + policy.reason()) + ")");
                }
            }
        }
        associations.validateGrantBindings(tenantId, bindings);
    }

    private static GrantBinding binding(
            RoleResourcePermission parent, RoleResourcePermission child) {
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
            result.put(parentType.getTypeCode().toUpperCase(Locale.ROOT), toSubPermissionPolicy(allowed));
        }
        return result;
    }

    private static SubPermissionPolicy toSubPermissionPolicy(List<String> allowed) {
        if (allowed == null || allowed.isEmpty()) {
            return new SubPermissionPolicy(SubPermissionPolicy.Mode.ALLOW_NONE, "PARENT_NOT_CONFIGURED", List.of());
        }
        return new SubPermissionPolicy(SubPermissionPolicy.Mode.ALLOW_LIST, null, List.copyOf(allowed));
    }
    // ----------------------------------------------------------------------
    // 内部组件四：委托校验
    // ----------------------------------------------------------------------

    /** 阶段 10 委托校验：creates 与 updates 的委托键同批校验。 */
    private void checkDelegation(PlanContext ctx) {
        verifyDelegation(ctx.tenantId, ctx.subjectId, ctx.domainCode, ctx.delegationKeys);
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

    private PermissionGrantDomainService.GrantCheckKey toGrantCheckKey(
            ApplyGrantPlanReq.GrantRecordKey key) {
        return new PermissionGrantDomainService.GrantCheckKey(
            key.resourceTypeCode(), key.resourceCode(), key.codeType(), key.operationCode(),
            isScopeAll(key));
    }
    // ----------------------------------------------------------------------
    // 子权限类型策略（公开解析入口，规则守卫与外部调用共用）
    // ----------------------------------------------------------------------

    /**
     * 子权限允许类型策略唯一解析入口（T-ACCESS-169）：
     * 从 {@code resource_type_relation} 合并读取该父类型的 {@code ASSOCIATION_PARENT} 与 {@code SUB_PERM_CHILD}，
     * 取消通配 {@code *}（{@code ALLOW_ALL}），不按业务域分叉；读写同源。
     *
     * @throws BizException parentResourceTypeCode 资源类型不存在（20007）
     */
    @Override
    public SubPermissionPolicy resolveSubPermissionPolicy(Long tenantId, String parentResourceTypeCode) {
        String normalized = parentResourceTypeCode == null ? null : parentResourceTypeCode.trim().toUpperCase(Locale.ROOT);
        if (normalized == null || normalized.isEmpty()) {
            throw biz(AccessErrorCode.RESOURCE_TYPE_NOT_FOUND,
                "parentResourceTypeCode not found: " + parentResourceTypeCode);
        }
        List<TypeDefinition> matched = typeDefinitionDomainService.selectResourceTypesByCodes(tenantId, Set.of(normalized));
        if (matched.isEmpty()) {
            throw biz(AccessErrorCode.RESOURCE_TYPE_NOT_FOUND,
                "parentResourceTypeCode not found: " + parentResourceTypeCode);
        }
        TypeDefinition parentType = matched.getFirst();
        List<String> allowed = resourceTypeRelationDomainService
            .findChildTypeCodesByParentTypeIds(tenantId, Set.of(parentType.getId()), null)
            .getOrDefault(parentType.getId(), List.of());
        return toSubPermissionPolicy(allowed);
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
        apply(new PreparedGrantPlan(tenantId, roleId, creates, List.of(), List.of(), Set.of(), Set.of()));
        // 种子行落库同事务递增角色授权版本（T-ACCESS-171）：固定图补种与类型授权根变更都是改权事实；
        // 上方幂等跳过（toInsert 为空）的路径不递增
        roleGrantVersionDomainService.incrementAll(tenantId, Set.of(roleId));
    }

    /** 种子身份键（uk_role_resource_permission 身份列；不含可变属性 condition_id/can_grant） */
    private record SeedIdentity(Long resourceEntityId, Integer resourceType, Long grantedBits, Long dependOn,
                                boolean scopeAll, String grantSource) {
        static SeedIdentity of(RoleResourcePermission p) {
            return new SeedIdentity(p.getResourceEntityId(), p.getResourceType(), p.getGrantedBits(),
                p.getDependOn(), Boolean.TRUE.equals(p.getScopeAll()), p.getGrantSource());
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
    // ----------------------------------------------------------------------
    // 阶段状态与共用工具
    // ----------------------------------------------------------------------

    /**
     * 单次 {@link #prepare} 的阶段间状态：各阶段步骤按预检阶段顺序读写，只在单次计划内有效。
     * 字段按首次写入的阶段排列；集合与可变 map 由构造器建好，步骤只追加。
     */
    private static final class PlanContext {
        private final Long tenantId;
        private final Long subjectId;
        private final Long roleId;
        private final String domainCode;
        private final ApplyGrantPlanReq.GrantPlan plan;

        // 阶段 1 计划形状
        private List<ApplyGrantPlanReq.CreateItem> createItems;
        private List<ApplyGrantPlanReq.UpdateItem> updateItems;
        private List<Long> removeIds;
        private Set<Long> updateIds;
        private Set<Long> removeIdSet;

        // 阶段 2 既有行
        private List<RoleResourcePermission> existingPermissions;
        private Map<Long, RoleResourcePermission> existingById;

        // 阶段 3 新建项的键 / 阶段 4 身份解析
        private List<ApplyGrantPlanReq.GrantRecordKey> allKeys;
        private Map<String, Integer> typeValues;
        private Map<ResourceResolveKey, Long> resourceIds;
        private Set<Integer> updateTypeValues;
        private List<OperationPermission> operations;
        private Map<String, PermissionCondition> conditionsByCode;
        private Map<Long, PermissionCondition> currentConditionsById;
        // 内联轨（T-PERM-048）：create 键 → 负数合成条件 ID（保存阶段物化为真实 ID）
        private final Map<ApplyGrantPlanReq.GrantRecordKey, Long> conditionIdByCreateKey = new HashMap<>();
        private final Map<Long, String> syntheticConditionRefs = new LinkedHashMap<>();
        private long nextSynthetic = -1L;

        // 阶段 5/8 构建产物
        private LocalDateTime now;
        private final List<PermissionGrantPlanDomainService.PreparedCreate> preparedCreates = new ArrayList<>();
        private final List<RoleResourcePermission> directCreates = new ArrayList<>();
        private final Set<PermissionGrantDomainService.GrantCheckKey> delegationKeys = new LinkedHashSet<>();
        private final List<String> createItemRefs = new ArrayList<>();
        private final List<PermissionGrantPlanDomainService.PendingInlineCreate> inlineCreates = new ArrayList<>();
        private final List<PermissionGrantPlanDomainService.PendingInlineUpdate> inlineUpdates = new ArrayList<>();
        // 内联回收候选（T-PERM-048 定案①回收轨）：换绑/清除/删行后失去引用的原绑定条件
        private final Set<Long> inlineRecycleCandidates = new LinkedHashSet<>();
        private final List<RoleResourcePermission> preparedUpdates = new ArrayList<>();

        // 阶段 7 更新行定义解析
        private Map<Integer, String> updateTypeCodes;
        private Map<Long, ResourceEntity> updateResources;

        private PlanContext(Long tenantId, Long subjectId, Long roleId, String domainCode,
                            ApplyGrantPlanReq.GrantPlan plan) {
            this.tenantId = tenantId;
            this.subjectId = subjectId;
            this.roleId = roleId;
            this.domainCode = domainCode;
            this.plan = plan;
        }
    }

    private boolean isScopeAll(ApplyGrantPlanReq.GrantRecordKey key) {
        return ScopeModeSupport.toScopeAllForGrant(
            key.scopeMode(), key.resourceCode(), key.codeType());
    }

    private BizException validation(String message) {
        return new BizException(AccessErrorCode.VALIDATION_FAILED.getCode(), message);
    }

    private BizException biz(AccessErrorCode errorCode) {
        return new BizException(errorCode.getCode(), errorCode.getMessage());
    }

    private BizException biz(AccessErrorCode errorCode, String message) {
        return new BizException(errorCode.getCode(), message);
    }

    private record ParentChildTypes(String parentTypeCode, List<String> childTypeCodes) {}
}