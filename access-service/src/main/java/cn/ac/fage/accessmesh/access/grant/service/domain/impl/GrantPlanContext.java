package cn.ac.fage.accessmesh.access.grant.service.domain.impl;

import cn.ac.fage.accessmesh.access.engine.util.ScopeModeSupport;
import cn.ac.fage.accessmesh.access.grant.dto.req.ApplyGrantPlanReq;
import cn.ac.fage.accessmesh.access.grant.entity.RoleResourcePermission;
import cn.ac.fage.accessmesh.access.grant.service.domain.PermissionGrantDomainService;
import cn.ac.fage.accessmesh.access.grant.service.domain.PermissionGrantPlanDomainService;
import cn.ac.fage.accessmesh.access.grant.service.domain.PermissionGrantPlanDomainService.SubPermissionPolicy;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.resource.dto.req.ResourceResolveKey;
import cn.ac.fage.accessmesh.access.resource.entity.ResourceEntity;
import cn.ac.fage.accessmesh.access.rule.entity.PermissionCondition;
import cn.ac.fage.accessmesh.access.type.entity.OperationPermission;
import cn.ac.fage.accessmesh.access.type.enums.ResourceTypeCode;
import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.ac.fage.accessmesh.perm.common.cel.CompiledCelCondition;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 单次 {@link PermissionGrantPlanDomainServiceImpl#prepare} 的阶段间上下文与共用纯函数（包私有）。
 * <p>
 * 仅在单次预检调用内创建与传递，供四个独立包私有组件（{@link PlanStructureValidator}、
 * {@link PlanAssembler}、{@link PlanRuleGuard}、{@link DelegationVerifier}）按预检阶段顺序读写。
 * </p>
 */
final class GrantPlanContext {

    final Long tenantId;
    final Long subjectId;
    final Long roleId;
    final String domainCode;
    final ApplyGrantPlanReq.GrantPlan plan;

    // 阶段 1 计划形状
    List<ApplyGrantPlanReq.CreateItem> createItems;
    List<ApplyGrantPlanReq.UpdateItem> updateItems;
    List<Long> removeIds;
    Set<Long> updateIds;
    Set<Long> removeIdSet;

    // 阶段 2 既有行
    List<RoleResourcePermission> existingPermissions;
    Map<Long, RoleResourcePermission> existingById;

    // 阶段 3 新建项的键 / 阶段 4 身份解析
    List<ApplyGrantPlanReq.GrantRecordKey> allKeys;
    Map<String, Integer> typeValues;
    Map<ResourceResolveKey, Long> resourceIds;
    Set<Integer> updateTypeValues;
    List<OperationPermission> operations;
    Map<String, PermissionCondition> conditionsByCode;
    Map<Long, PermissionCondition> currentConditionsById;
    /** create 键 → 内联条件编译结果（同一请求键只编译一次；表达式随行承载，不做跨条目合并） */
    final Map<ApplyGrantPlanReq.GrantRecordKey, CompiledCelCondition> inlineByCreateKey = new HashMap<>();

    // 阶段 5/8 构建产物
    LocalDateTime now;
    final List<PermissionGrantPlanDomainService.PreparedCreate> preparedCreates = new ArrayList<>();
    final List<RoleResourcePermission> directCreates = new ArrayList<>();
    final Set<PermissionGrantDomainService.GrantCheckKey> delegationKeys = new LinkedHashSet<>();
    final List<String> createItemRefs = new ArrayList<>();
    final List<RoleResourcePermission> preparedUpdates = new ArrayList<>();

    // 阶段 7 更新行定义解析
    Map<Integer, String> updateTypeCodes;
    Map<Long, ResourceEntity> updateResources;

    GrantPlanContext(Long tenantId, Long subjectId, Long roleId, String domainCode,
                     ApplyGrantPlanReq.GrantPlan plan) {
        this.tenantId = tenantId;
        this.subjectId = subjectId;
        this.roleId = roleId;
        this.domainCode = domainCode;
        this.plan = plan;
    }

    static boolean isScopeAll(ApplyGrantPlanReq.GrantRecordKey key) {
        return ScopeModeSupport.toScopeAllForGrant(
            key.scopeMode(), key.resourceCode(), key.codeType());
    }

    static void rejectApiGrant(String resourceTypeCode) {
        if (ResourceTypeCode.API.equalsIgnoreCase(resourceTypeCode)) {
            throw biz(AccessErrorCode.PERM_INVALID_PARAM, "API 类型仅用于接口登记，不支持授权");
        }
    }

    static PermissionGrantDomainService.GrantCheckKey toGrantCheckKey(ApplyGrantPlanReq.GrantRecordKey key) {
        return new PermissionGrantDomainService.GrantCheckKey(
            key.resourceTypeCode(), key.resourceCode(), key.codeType(), key.operationCode(),
            isScopeAll(key));
    }

    static List<ApplyGrantPlanReq.GrantRecordKey> withChildren(ApplyGrantPlanReq.CreateItem create) {
        List<ApplyGrantPlanReq.GrantRecordKey> keys = new ArrayList<>(1 + create.childItems().size());
        keys.add(create.key());
        keys.addAll(create.childItems());
        return keys;
    }

    /** 把编译后的内联条件写进行：规范化表达式 + SHA-256 哈希 + 可下发位，公共条件绑定同时解除。 */
    static void applyInlineCondition(RoleResourcePermission permission, CompiledCelCondition compiled) {
        permission.setConditionId(null);
        permission.setInlineCondition(compiled.normalizedExpression());
        permission.setInlineConditionHash(compiled.hash());
        permission.setInlineGatewayEvaluable(compiled.gatewayEvaluable());
    }

    /** 清除行上的内联条件（三列同步置空）。 */
    static void clearInlineCondition(RoleResourcePermission permission) {
        permission.setInlineCondition(null);
        permission.setInlineConditionHash(null);
        permission.setInlineGatewayEvaluable(null);
    }

    /** 20042 条件启用状态：写入/变更的目标公共条件必须 enabled=true（存量保留豁免由调用方判定） */
    static void assertConditionEnabled(PermissionCondition condition, String conditionCode) {
        if (!Boolean.TRUE.equals(condition.getEnabled())) {
            throw new BizException(AccessErrorCode.CONDITION_DISABLED.getCode(),
                "conditionCode is disabled: " + conditionCode);
        }
    }

    static SubPermissionPolicy toSubPermissionPolicy(List<String> allowed) {
        if (allowed == null || allowed.isEmpty()) {
            return new SubPermissionPolicy(SubPermissionPolicy.Mode.ALLOW_NONE, "PARENT_NOT_CONFIGURED", List.of());
        }
        return new SubPermissionPolicy(SubPermissionPolicy.Mode.ALLOW_LIST, null, List.copyOf(allowed));
    }

    static BizException validation(String message) {
        return new BizException(AccessErrorCode.VALIDATION_FAILED.getCode(), message);
    }

    static BizException biz(AccessErrorCode errorCode) {
        return new BizException(errorCode.getCode(), errorCode.getMessage());
    }

    static BizException biz(AccessErrorCode errorCode, String message) {
        return new BizException(errorCode.getCode(), message);
    }
}
