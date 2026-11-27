package cn.ac.fage.accessmesh.access.grant.service.domain.impl;

import tools.jackson.databind.json.JsonMapper;

import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.ac.fage.accessmesh.access.grant.dto.req.ApplyGrantPlanReq;
import cn.ac.fage.accessmesh.access.resource.dto.req.ResourceResolveKey;
import cn.ac.fage.accessmesh.access.domain.entity.DomainConfig;
import cn.ac.fage.accessmesh.access.type.entity.OperationPermission;
import cn.ac.fage.accessmesh.access.rule.entity.PermissionCondition;
import cn.ac.fage.accessmesh.access.resource.entity.ResourceEntity;
import cn.ac.fage.accessmesh.access.grant.entity.RoleResourcePermission;
import cn.ac.fage.accessmesh.access.domain.service.domain.DomainConfigDomainService;
import cn.ac.fage.accessmesh.access.type.service.domain.OperationPermissionDomainService;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceEntityDomainService;
import cn.ac.fage.accessmesh.access.grant.mapper.RoleResourcePermissionMapper;
import cn.ac.fage.accessmesh.access.domain.service.domain.DomainClassifyService;
import cn.ac.fage.accessmesh.access.grant.service.domain.PermissionGrantDomainService;
import cn.ac.fage.accessmesh.access.grant.service.domain.PermissionGrantPlanDomainService;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.perm.common.enums.ScopeMode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T-PERM-034 授权计划预检测试矩阵（非笛卡尔积，按适用命令覆盖）：成功路径 6 / 子权限属性反例（20043）/
 * 主权限条件不变量（20041 最终态 + 20042 启用状态，T-PERM-041）/
 * 不变量反例（互斥/重复/存在性/AUTO_DEP 只读/父归属）/ SUB_PERM 四格（INSTANCE/ALL × 具体域/全局域）/
 * 查询次数断言 / SubPermissionPolicy 判定优先级 0-6。
 */
@ExtendWith(MockitoExtension.class)
class PermissionGrantPlanDomainServiceImplTest {

    private static final Long TENANT = 1L;
    private static final Long SUBJECT = 10L;
    private static final Long ROLE = 20L;

    @Mock private TypeResolutionService typeResolutionService;
    @Mock private DomainClassifyService domainClassifyService;
    // 具体实现类 mock：主权限条件不变量用例经 doCallRealMethod 执行真实 20041 校验
    // （validateGrantAttributes 不触达实例字段，安全）；其余方法保持默认 no-op stub
    @Mock private PermissionGrantDomainServiceImpl permissionGrantDomainService;
    // T-PERM-048 内联轨：接口 mock（默认 no-op——既有用例不触内联；内联专项用例单独装配）
    @Mock private cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConditionDomainService conditionDomainService;
    @Mock private RoleResourcePermissionMapper rolePermissionMapper;
    @Mock private ResourceEntityDomainService resourceEntityDomainService;
    @Mock private OperationPermissionDomainService operationPermissionMapper;
    @Mock private DomainConfigDomainService domainConfigMapper;
    @Mock private cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService subjectDomainService;

    private PermissionGrantPlanDomainServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new PermissionGrantPlanDomainServiceImpl(
            typeResolutionService, domainClassifyService, permissionGrantDomainService,
            conditionDomainService, rolePermissionMapper, resourceEntityDomainService, operationPermissionMapper,
            domainConfigMapper, JsonMapper.builder().configureForJackson2().build(), subjectDomainService,
            org.mockito.Mockito.mock(cn.ac.fage.accessmesh.access.resource.service.domain.ResourceAssociationDomainService.class));
    }

    // ---- 2026-10-06 bootstrap 校验方案 A（用户拍板）：固定图墓碑身份写守卫 ----

    @Test
    @DisplayName("墓碑孪生行写守卫：管理角色上墓碑身份的 MANUAL 行不可撤/改（20075，旧实现无守卫必红）")
    void tombstonedSeedIdentityTwinRowRejectedOnAdminRole() {
        var twin = new RoleResourcePermission();
        twin.setId(9001L);
        twin.setResourceType(30);
        twin.setScopeAll(true);
        twin.setGrantedBits(2L);
        twin.setGrantSource("MANUAL");
        when(rolePermissionMapper.selectValidByRoleId(TENANT, ROLE)).thenReturn(List.of(twin));

        var tombstone = new RoleResourcePermission();
        tombstone.setId(9000L);
        tombstone.setResourceType(30);
        tombstone.setScopeAll(true);
        tombstone.setGrantedBits(2L);
        tombstone.setGrantSource("BOOTSTRAP_SEED");
        when(rolePermissionMapper.selectSoftDeletedByRoleIds(eq(TENANT), anySet()))
            .thenReturn(List.of(tombstone));

        var role = new cn.ac.fage.accessmesh.access.role.entity.AbstractRole();
        role.setId(ROLE);
        role.setExternalId(cn.ac.fage.accessmesh.access.bootstrap.BootstrapGraphDefinition.ADMIN_ROLE_EXTERNAL_ID);
        when(subjectDomainService.selectValidRoleById(TENANT, ROLE)).thenReturn(role);

        var plan = new ApplyGrantPlanReq.GrantPlan(List.of(), List.of(), List.of(9001L));
        BizException error = assertThrows(BizException.class,
            () -> service.prevalidate(TENANT, SUBJECT, ROLE, null, plan));
        assertEquals(cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode
                .BOOTSTRAP_TOMBSTONE_TWIN_READONLY.getCode(), error.getErrorCode());
        org.mockito.Mockito.verifyNoInteractions(permissionGrantDomainService);
    }

    @Test
    @DisplayName("守卫不误伤：非管理角色同身份 MANUAL 行正常可编辑（普通角色零墓碑查询面）")
    void tombstoneGuardSkippedForNonAdminRole() {
        var twin = new RoleResourcePermission();
        twin.setId(9001L);
        twin.setResourceType(30);
        twin.setScopeAll(true);
        twin.setGrantedBits(2L);
        twin.setGrantSource("MANUAL");
        when(rolePermissionMapper.selectValidByRoleId(TENANT, ROLE)).thenReturn(List.of(twin));

        var role = new cn.ac.fage.accessmesh.access.role.entity.AbstractRole();
        role.setId(ROLE);
        role.setExternalId("custom-role");
        when(subjectDomainService.selectValidRoleById(TENANT, ROLE)).thenReturn(role);

        var plan = new ApplyGrantPlanReq.GrantPlan(List.of(), List.of(), List.of(9001L));
        // 普通角色不触发守卫：remove 计划进入正常删除编排（mock no-op 放行，无异常即过守卫）
        service.prevalidate(TENANT, SUBJECT, ROLE, null, plan);
        verify(rolePermissionMapper, never()).selectSoftDeletedByRoleIds(any(), anySet());
    }

    // ========== 辅助 ==========

    @Test
    void shouldRejectApiGrantBeforeWriting_whenPreparingPlan() {
        var api = new ApplyGrantPlanReq.GrantRecordKey("API", null, null, "ACCESS", ScopeMode.ALL, null, null, false);
        var plan = new ApplyGrantPlanReq.GrantPlan(
            List.of(new ApplyGrantPlanReq.CreateItem(api, null, List.of())), List.of(), List.of());
        BizException error = assertThrows(BizException.class,
            () -> service.prevalidate(TENANT, SUBJECT, ROLE, null, plan));
        assertEquals(20044, error.getErrorCode());
        assertEquals("API 类型仅用于接口登记，不支持授权", error.getMessage());
        org.mockito.Mockito.verifyNoInteractions(rolePermissionMapper, conditionDomainService);
    }

    @Test
    void shouldRejectApiChild_whenPreviewingBusinessGrant() {
        var api = new ApplyGrantPlanReq.GrantRecordKey("API", "route", "default", "ACCESS", ScopeMode.INSTANCE, null, null, false);
        var plan = new ApplyGrantPlanReq.GrantPlan(List.of(new ApplyGrantPlanReq.CreateItem(
            key("report:sales", ScopeMode.INSTANCE, null, false), null, List.of(api))), List.of(), List.of());
        BizException error = assertThrows(BizException.class, () -> service.prepare(TENANT, SUBJECT, ROLE, null, plan));
        assertEquals(20044, error.getErrorCode());
        org.mockito.Mockito.verifyNoInteractions(rolePermissionMapper, conditionDomainService);
    }

    @Test
    void shouldRejectApiGrant_whenSystemSeedTriesToRecreateIt() {
        when(typeResolutionService.resolveTypeValue(TENANT, "resource_type", "API")).thenReturn(4);
        var api = existing(1L, null, "AUTHORITY_ROOT");
        BizException error = assertThrows(BizException.class, () -> service.seedGrants(TENANT, ROLE, List.of(api)));
        assertEquals(20044, error.getErrorCode());
        org.mockito.Mockito.verifyNoInteractions(rolePermissionMapper);
    }

    @Test
    void shouldRejectTouchedLegacyApiRow_whenPlanUpdatesOrRemovesIt() {
        // T-ACCESS-062：update/remove/父引用触达的既有行若是已退役的 API 授权，同样拒绝——
        // 旧库迁移已停止支持，存量 API 行不经授权页 update/removes 通道放行
        when(rolePermissionMapper.selectValidByRoleId(TENANT, ROLE)).thenReturn(List.of(existing(1L, null, "MANUAL")));
        when(typeResolutionService.resolveTypeValue(TENANT, "resource_type", "API")).thenReturn(4);
        var plan = new ApplyGrantPlanReq.GrantPlan(List.of(), List.of(), List.of(1L));
        BizException error = assertThrows(BizException.class, () -> service.prepare(TENANT, SUBJECT, ROLE, null, plan));
        assertEquals(20044, error.getErrorCode());
        org.mockito.Mockito.verify(rolePermissionMapper, org.mockito.Mockito.never()).insert(any());
        org.mockito.Mockito.verify(rolePermissionMapper, org.mockito.Mockito.never()).insertBatch(org.mockito.ArgumentMatchers.anyList());
        org.mockito.Mockito.verify(rolePermissionMapper, org.mockito.Mockito.never()).softDeleteBatch(any(), any(), any());
    }

    private static ApplyGrantPlanReq.GrantRecordKey key(String resourceCode, ScopeMode scopeMode,
                                                        String conditionCode, Boolean canGrant) {
        return new ApplyGrantPlanReq.GrantRecordKey(
            "DATA", resourceCode, scopeMode == ScopeMode.ALL ? null : "default",
            "VIEW", scopeMode, conditionCode, null, canGrant);
    }

    private static RoleResourcePermission existing(long id, Long dependOn, String grantSource) {
        RoleResourcePermission permission = new RoleResourcePermission();
        permission.setId(id);
        permission.setTenantId(TENANT);
        permission.setAbstractRoleId(ROLE);
        permission.setResourceType(4);
        permission.setResourceEntityId(101L);
        permission.setGrantedBits(2L);
        permission.setScopeAll(false);
        permission.setDependOn(dependOn);
        permission.setGrantSource(grantSource);
        permission.setCanGrant(false);
        permission.setDeleteFlag(0L);
        return permission;
    }

    private static ResourceEntity resource(long id, String code) {
        ResourceEntity entity = new ResourceEntity();
        entity.setId(id);
        entity.setTenantId(TENANT);
        entity.setCode(code);
        entity.setCodeType("default");
        return entity;
    }

    private void stubCreateBase() {
        when(rolePermissionMapper.selectValidByRoleId(TENANT, ROLE)).thenReturn(List.of());
        when(typeResolutionService.batchResolveTypeValues(TENANT, "resource_type", java.util.Set.of("DATA")))
            .thenReturn(Map.of("DATA", 4));
        when(typeResolutionService.batchResolveResourceIds(eq(TENANT), any()))
            .thenReturn(Map.of(
                new ResourceResolveKey("DATA", "report:sales", "default", null), 101L,
                new ResourceResolveKey("DATA", "city:shanghai", "default", null), 102L));
        when(operationPermissionMapper.selectByTenantAndResourceTypes(TENANT, java.util.Set.of(4)))
            .thenReturn(List.of(dataView()));
    }

    /** DATA(4) 类型的 VIEW 专属操作定义（全局操作概念已退役，类型轨唯一形态） */
    private static OperationPermission dataView() {
        OperationPermission view = new OperationPermission();
        view.setId(9L);
        view.setResourceType(4);
        view.setCode("VIEW");
        view.setBinaryBit(2L);
        view.setInheritMask(0L);
        return view;
    }

    /** 指定类型+码的操作定义（bit 自定，构造缺码或多类型场景用） */
    private static OperationPermission typedOp(Integer resourceType, String code, long bit) {
        OperationPermission op = new OperationPermission();
        op.setId(90L);
        op.setResourceType(resourceType);
        op.setCode(code);
        op.setBinaryBit(bit);
        op.setInheritMask(0L);
        return op;
    }

    private void stubDelegationAllowed() {
        when(permissionGrantDomainService.checkCanGrant(eq(TENANT), eq(SUBJECT), any(), eq(null)))
            .thenAnswer(invocation -> {
                java.util.Set<PermissionGrantDomainService.GrantCheckKey> keys = invocation.getArgument(2);
                return keys.stream().collect(java.util.stream.Collectors.toMap(
                    java.util.function.Function.identity(),
                    k -> new PermissionGrantDomainService.GrantCheckResult(true, null)));
            });
    }

    /** 只含 updates/removes 的计划基线：既有行均为 DATA(4)。类型解析以空类型码集合调用并返回空——
     *  操作定义读取的类型集合只能来自既有行，宽泛的 anySet 桩会让「只读新建项类型」的错误实现漏检 */
    private void stubUpdateRemoveBase(RoleResourcePermission... existingRows) {
        when(rolePermissionMapper.selectValidByRoleId(TENANT, ROLE)).thenReturn(List.of(existingRows));
        when(typeResolutionService.batchResolveTypeValues(TENANT, "resource_type", java.util.Set.of()))
            .thenReturn(Map.of());
        when(typeResolutionService.batchResolveTypeCodes(eq(TENANT), eq("resource_type"), anySet()))
            .thenReturn(Map.of(4, "DATA"));
        ResourceEntity resource = new ResourceEntity();
        resource.setId(101L);
        resource.setTenantId(TENANT);
        resource.setCode("report:sales");
        resource.setCodeType("default");
        when(resourceEntityDomainService.selectValidByIds(eq(TENANT), anySet()))
            .thenReturn(List.of(resource));
        when(operationPermissionMapper.selectByTenantAndResourceTypes(TENANT, java.util.Set.of(4)))
            .thenReturn(List.of(dataView()));
    }

    private void stubSubPermConfig(String extra, Long domainId) {
        DomainConfig subPerm = new DomainConfig();
        subPerm.setBizDomainId(domainId);
        subPerm.setConfigType("SUB_PERM");
        subPerm.setExtra(extra);
        when(domainClassifyService.findDomainIdsByTypeCodes(TENANT, java.util.Set.of("DATA")))
            .thenReturn(Map.of("DATA", domainId));
        when(domainConfigMapper.selectByTenantId(TENANT)).thenReturn(List.of(subPerm));
    }

    private ApplyGrantPlanReq.GrantPlan nestedCreatePlan() {
        return new ApplyGrantPlanReq.GrantPlan(
            List.of(new ApplyGrantPlanReq.CreateItem(
                key("report:sales", ScopeMode.INSTANCE, null, false), null,
                List.of(key("city:shanghai", ScopeMode.INSTANCE, null, false)))),
            List.of(), List.of());
    }

    // ========== 成功路径 ==========

    @Nested
    class SuccessPaths {

        @Test
        void shouldPrepareMainPermissionCreate() {
            stubCreateBase();
            stubDelegationAllowed();

            PermissionGrantPlanDomainService.PreparedGrantPlan prepared = service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(new ApplyGrantPlanReq.CreateItem(
                    key("report:sales", ScopeMode.INSTANCE, null, false), null, List.of())),
                    List.of(), List.of()));

            assertEquals(1, prepared.creates().size());
            assertTrue(prepared.creates().get(0).children().isEmpty());
            assertEquals(1, prepared.auditKeys().size());
            assertEquals("ADD", prepared.auditKeys().get(0).changeType());
            assertEquals("report:sales", prepared.auditKeys().get(0).resourceCode());
            assertEquals(ScopeMode.INSTANCE, prepared.auditKeys().get(0).scopeMode());
        }

        @Test
        void shouldPrepareNestedChildWithExplicitWildcardSubPermConfig() {
            stubCreateBase();
            stubDelegationAllowed();
            stubSubPermConfig("*", 7L);

            PermissionGrantPlanDomainService.PreparedGrantPlan prepared = service.prevalidate(
                TENANT, SUBJECT, ROLE, null, nestedCreatePlan());

            assertEquals(1, prepared.creates().size());
            assertEquals(1, prepared.creates().get(0).children().size());
            assertEquals(2, prepared.delegationKeys().size());
            assertEquals(2, prepared.auditKeys().size());
        }

        @Test
        void shouldPrepareChildCreateReferencingExistingParent() {
            when(rolePermissionMapper.selectValidByRoleId(TENANT, ROLE))
                .thenReturn(List.of(existing(5L, null, "MANUAL")));
            when(typeResolutionService.batchResolveTypeValues(TENANT, "resource_type", java.util.Set.of("DATA")))
                .thenReturn(Map.of("DATA", 4));
            when(typeResolutionService.batchResolveTypeCodes(eq(TENANT), eq("resource_type"), anySet()))
                .thenReturn(Map.of(4, "DATA"));
            when(typeResolutionService.batchResolveResourceIds(eq(TENANT), any()))
                .thenReturn(Map.of(new ResourceResolveKey("DATA", "city:shanghai", "default", null), 102L));
            when(operationPermissionMapper.selectByTenantAndResourceTypes(TENANT, java.util.Set.of(4)))
                .thenReturn(List.of(dataView()));
            stubDelegationAllowed();
            stubSubPermConfig("*", 7L);

            PermissionGrantPlanDomainService.PreparedGrantPlan prepared = service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(new ApplyGrantPlanReq.CreateItem(
                    key("city:shanghai", ScopeMode.INSTANCE, null, false), 5L, List.of())),
                    List.of(), List.of()));

            assertEquals(5L, prepared.creates().get(0).permission().getDependOn());
            assertEquals(1, prepared.auditKeys().size());
            assertEquals("ADD", prepared.auditKeys().get(0).changeType());
        }

        @Test
        void shouldPrepareMainPermissionUpdateWithCanGrantChange() {
            // 只含更新的计划：被更新行的类型必须在操作定义读取入参内，否则操作位反查不到、被 20036 误拒
            //（T-PERM-125 按类型读取的回归锁——桩的入参集合精确匹配 DATA(4)）
            stubUpdateRemoveBase(existing(5L, null, "MANUAL"));
            stubDelegationAllowed();

            PermissionGrantPlanDomainService.PreparedGrantPlan prepared = service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(),
                    List.of(new ApplyGrantPlanReq.UpdateItem(5L, Boolean.TRUE, null, null)), List.of()));

            assertEquals(1, prepared.updates().size());
            assertEquals(1, prepared.auditKeys().size());
            assertEquals("UPDATE", prepared.auditKeys().get(0).changeType());
            assertEquals("DATA", prepared.auditKeys().get(0).resourceTypeCode());
            assertEquals("report:sales", prepared.auditKeys().get(0).resourceCode());
            assertEquals("VIEW", prepared.auditKeys().get(0).operationCode());
        }

        @Test
        void shouldKeepLoadedRowSnapshotWhenPreparingConditionUpdate() {
            // 预览与保存共用 prepare：预览的 before 视图与计划构建同事务同会话装载
            //（MyBatis SESSION 一级缓存对同语句返回同一批实例），计划变更必须落在副本上
            RoleResourcePermission row = existing(5L, null, "MANUAL");
            row.setConditionId(77L);
            stubUpdateRemoveBase(row);
            stubDelegationAllowed();
            PermissionCondition current = new PermissionCondition();
            current.setId(77L);
            current.setCode("cond-keep");
            current.setSource("MANAGED");
            current.setEnabled(true);
            PermissionCondition changed = new PermissionCondition();
            changed.setId(88L);
            changed.setCode("cond-next");
            changed.setSource("MANAGED");
            changed.setEnabled(true);
            when(conditionDomainService.selectValidConditionsByCodes(TENANT, java.util.Set.of("cond-next")))
                .thenReturn(List.of(changed));
            when(conditionDomainService.selectValidConditionsByIds(TENANT, java.util.Set.of(77L)))
                .thenReturn(List.of(current));

            PermissionGrantPlanDomainService.PlannedGrantPlan planned = service.prepare(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(),
                    List.of(new ApplyGrantPlanReq.UpdateItem(5L, null, "cond-next", null)), List.of()));

            // 计划行携带变更后条件；装载行保持改前快照（原地修改会污染预览 beforeDesired）
            assertEquals(88L, planned.updates().get(0).getConditionId());
            assertEquals(77L, row.getConditionId());
            assertEquals(Boolean.FALSE, row.getCanGrant());
        }

        @Test
        void shouldPrepareChildRemoveWithBusinessKeySnapshot() {
            stubUpdateRemoveBase(existing(6L, 5L, "MANUAL"));

            PermissionGrantPlanDomainService.PreparedGrantPlan prepared = service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(), List.of(), List.of(6L)));

            assertEquals(List.of(6L), prepared.removes());
            assertEquals(1, prepared.auditKeys().size());
            // removes 业务键快照在预检期装配（行随后被软删，事后不可回查）
            assertEquals("REMOVE", prepared.auditKeys().get(0).changeType());
            assertEquals("report:sales", prepared.auditKeys().get(0).resourceCode());
            assertEquals("VIEW", prepared.auditKeys().get(0).operationCode());
        }

        @Test
        void shouldSnapshotCascadedChildrenOnMainPermissionRemove() {
            when(rolePermissionMapper.selectValidByRoleId(TENANT, ROLE))
                .thenReturn(List.of(existing(5L, null, "MANUAL")));
            when(typeResolutionService.batchResolveTypeValues(TENANT, "resource_type", java.util.Set.of()))
                .thenReturn(Map.of());
            when(typeResolutionService.batchResolveTypeCodes(eq(TENANT), eq("resource_type"), anySet()))
                .thenReturn(Map.of(4, "DATA"));
            when(resourceEntityDomainService.selectValidByIds(eq(TENANT), anySet()))
                .thenReturn(List.of(resource(101L, "report:sales"), resource(102L, "city:shanghai")));
            when(operationPermissionMapper.selectByTenantAndResourceTypes(TENANT, java.util.Set.of(4)))
                .thenReturn(List.of(dataView()));
            RoleResourcePermission cascadedChild = existing(6L, 5L, "MANUAL");
            cascadedChild.setResourceEntityId(102L);
            when(rolePermissionMapper.selectValidByDependOns(TENANT, java.util.Set.of(5L)))
                .thenReturn(List.of(cascadedChild));

            PermissionGrantPlanDomainService.PreparedGrantPlan prepared = service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(), List.of(), List.of(5L)));

            assertEquals(List.of(5L), prepared.removes());
            // 主权限 + 级联删除的子权限都进 diff_snapshot（实际被删除的行可按业务键检索本次变更）
            assertEquals(2, prepared.auditKeys().size());
            assertTrue(prepared.auditKeys().stream().allMatch(key -> "REMOVE".equals(key.changeType())));
            assertTrue(prepared.auditKeys().stream().anyMatch(key -> "report:sales".equals(key.resourceCode())));
            assertTrue(prepared.auditKeys().stream().anyMatch(key -> "city:shanghai".equals(key.resourceCode())));
            // 主权限与级联子权限的操作码都取自按类型读取的定义（T-PERM-125：级联子权限的类型在读取入参内）
            assertTrue(prepared.auditKeys().stream().allMatch(key -> "VIEW".equals(key.operationCode())));
            verify(rolePermissionMapper).selectValidByDependOns(TENANT, java.util.Set.of(5L));
        }

        @Test
        void shouldNotDuplicateChildAlreadyRemovedExplicitly() {
            when(rolePermissionMapper.selectValidByRoleId(TENANT, ROLE))
                .thenReturn(List.of(existing(5L, null, "MANUAL"), existing(6L, 5L, "MANUAL")));
            when(typeResolutionService.batchResolveTypeValues(TENANT, "resource_type", java.util.Set.of()))
                .thenReturn(Map.of());
            when(typeResolutionService.batchResolveTypeCodes(eq(TENANT), eq("resource_type"), anySet()))
                .thenReturn(Map.of(4, "DATA"));
            when(resourceEntityDomainService.selectValidByIds(eq(TENANT), anySet()))
                .thenReturn(List.of(resource(101L, "report:sales")));
            when(operationPermissionMapper.selectByTenantAndResourceTypes(TENANT, java.util.Set.of(4)))
                .thenReturn(List.of(dataView()));
            // 级联查询同样命中子权限 6（depend_on=5），但其已在显式 removes 中：业务键只快照一次
            when(rolePermissionMapper.selectValidByDependOns(TENANT, java.util.Set.of(5L, 6L)))
                .thenReturn(List.of(existing(6L, 5L, "MANUAL")));

            PermissionGrantPlanDomainService.PreparedGrantPlan prepared = service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(), List.of(), List.of(5L, 6L)));

            assertEquals(2, prepared.auditKeys().size());
            assertTrue(prepared.auditKeys().stream().allMatch(key -> "REMOVE".equals(key.changeType())));
        }

        @Test
        void shouldCascadeSoftDeleteChildrenOnMainPermissionRemove() {
            PermissionGrantPlanDomainService.PreparedGrantPlan prepared =
                new PermissionGrantPlanDomainService.PreparedGrantPlan(
                    TENANT, ROLE, List.of(), List.of(), List.of(5L), java.util.Set.of(), List.of(), java.util.Set.of());
            when(rolePermissionMapper.softDeleteBatch(eq(TENANT), eq(List.of(5L)), any()))
                .thenReturn(1);

            service.apply(prepared);

            verify(rolePermissionMapper).cascadeSoftDeleteChildren(eq(TENANT), eq(List.of(5L)), any());
        }
    }

    // ========== 子权限属性系统不变量（20043，先于 20041） ==========

    @Nested
    class ChildAttributeInvariant {

        @Test
        void shouldRejectNestedChildCreateWithConditionCode() {
            when(rolePermissionMapper.selectValidByRoleId(TENANT, ROLE)).thenReturn(List.of());

            BizException exception = assertThrows(BizException.class, () -> service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(new ApplyGrantPlanReq.CreateItem(
                    key("report:sales", ScopeMode.INSTANCE, null, false), null,
                    List.of(key("city:shanghai", ScopeMode.INSTANCE, "cond-1", false)))),
                    List.of(), List.of())));

            assertEquals(20043, exception.getErrorCode());
        }

        @Test
        void shouldRejectNestedChildCreateWithCanGrantTrue() {
            when(rolePermissionMapper.selectValidByRoleId(TENANT, ROLE)).thenReturn(List.of());

            BizException exception = assertThrows(BizException.class, () -> service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(new ApplyGrantPlanReq.CreateItem(
                    key("report:sales", ScopeMode.INSTANCE, null, false), null,
                    List.of(key("city:shanghai", ScopeMode.INSTANCE, null, true)))),
                    List.of(), List.of())));

            assertEquals(20043, exception.getErrorCode());
        }

        @Test
        void shouldRejectParentAttachedChildCreateWithConditionCodeBeforeMainInvariant() {
            when(rolePermissionMapper.selectValidByRoleId(TENANT, ROLE))
                .thenReturn(List.of(existing(5L, null, "MANUAL")));

            // 同时携带 conditionCode + canGrant=true：子权限分类先行 -> 20043（而非主权限 20041）
            BizException exception = assertThrows(BizException.class, () -> service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(new ApplyGrantPlanReq.CreateItem(
                    key("city:shanghai", ScopeMode.INSTANCE, "cond-1", true), 5L, List.of())),
                    List.of(), List.of())));

            assertEquals(20043, exception.getErrorCode());
        }

        @Test
        void shouldRejectUpdateTargetingChildPermissionEvenWhenChangeIsEmpty() {
            // 契约「子权限 update 一律 20043」：空变更（canGrant/conditionCode 均 null）
            // 亦不得被 VALIDATION_FAILED 抢占——20043 判定已前置于预检循环
            when(rolePermissionMapper.selectValidByRoleId(TENANT, ROLE))
                .thenReturn(List.of(existing(6L, 5L, "MANUAL")));

            BizException exception = assertThrows(BizException.class, () -> service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(),
                    List.of(new ApplyGrantPlanReq.UpdateItem(6L, null, null, null)), List.of())));

            assertEquals(20043, exception.getErrorCode());
        }

        @Test
        void shouldRejectUpdateTargetingChildPermissionWhoseParentIsRemovedInSamePlan() {
            // 同款：父在 removes 中的子权限 update，20043 先于「父被删」拒绝路径
            when(rolePermissionMapper.selectValidByRoleId(TENANT, ROLE))
                .thenReturn(List.of(existing(5L, null, "MANUAL"), existing(6L, 5L, "MANUAL")));

            BizException exception = assertThrows(BizException.class, () -> service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(),
                    List.of(new ApplyGrantPlanReq.UpdateItem(6L, Boolean.TRUE, null, null)), List.of(5L))));

            assertEquals(20043, exception.getErrorCode());
        }

        @Test
        void shouldRejectUpdateTargetingChildPermissionCanGrantOnly() {
            // 20043 已前置于预检循环，类型/资源解析不再触达——最小 stub
            when(rolePermissionMapper.selectValidByRoleId(TENANT, ROLE))
                .thenReturn(List.of(existing(6L, 5L, "MANUAL")));

            BizException exception = assertThrows(BizException.class, () -> service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(),
                    List.of(new ApplyGrantPlanReq.UpdateItem(6L, Boolean.TRUE, null, null)), List.of())));

            assertEquals(20043, exception.getErrorCode());
        }

        @Test
        void shouldRejectUpdateTargetingChildPermissionConditionOnly() {
            when(rolePermissionMapper.selectValidByRoleId(TENANT, ROLE))
                .thenReturn(List.of(existing(6L, 5L, "MANUAL")));
            cn.ac.fage.accessmesh.access.rule.entity.PermissionCondition condition =
                new cn.ac.fage.accessmesh.access.rule.entity.PermissionCondition();
            condition.setId(3L);
            condition.setCode("cond-1");

            BizException exception = assertThrows(BizException.class, () -> service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(),
                    List.of(new ApplyGrantPlanReq.UpdateItem(6L, null, "cond-1", null)), List.of())));

            assertEquals(20043, exception.getErrorCode());
        }
    }

    // ========== 主权限条件不变量（T-PERM-041：20041 最终态 + 20042 启用状态） ==========

    @Nested
    class MainPermissionConditionInvariants {

        /** 计划级用例走真实 validateGrantAttributes（20041），不再依赖被 mock 的 no-op stub */
        private void callRealGrantAttributes() {
            doCallRealMethod().when(permissionGrantDomainService).validateGrantAttributes(any());
        }

        private static PermissionCondition condition(String code, long id, boolean enabled) {
            PermissionCondition item = new PermissionCondition();
            item.setId(id);
            item.setTenantId(TENANT);
            item.setCode(code);
            item.setEnabled(enabled);
            return item;
        }

        private void stubConditions(PermissionCondition... items) {
            when(conditionDomainService.selectValidConditionsByCodes(eq(TENANT), anySet()))
                .thenReturn(List.of(items));
        }

        @Test
        void shouldRejectMainCreateWithConditionAndCanGrantTrue() {
            stubCreateBase();
            stubConditions(condition("work-time", 31L, true));
            callRealGrantAttributes();

            BizException exception = assertThrows(BizException.class, () -> service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(new ApplyGrantPlanReq.CreateItem(
                    key("report:sales", ScopeMode.INSTANCE, "work-time", true), null, List.of())),
                    List.of(), List.of())));

            assertEquals(20041, exception.getErrorCode());
        }

        @Test
        void shouldRejectUpdateChangingConditionAndCanGrantTogether() {
            stubUpdateRemoveBase(existing(5L, null, "MANUAL"));
            stubConditions(condition("work-time", 31L, true));
            callRealGrantAttributes();

            BizException exception = assertThrows(BizException.class, () -> service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(),
                    List.of(new ApplyGrantPlanReq.UpdateItem(5L, Boolean.TRUE, "work-time", null)), List.of())));

            assertEquals(20041, exception.getErrorCode());
        }

        @Test
        void shouldRejectUpdateConditionOnlyWhenRecordAlreadyCanGrant() {
            // 只改 conditionCode：覆盖到当前 canGrant=true 的记录，最终态仍拒绝
            RoleResourcePermission current = existing(5L, null, "MANUAL");
            current.setCanGrant(true);
            stubUpdateRemoveBase(current);
            stubConditions(condition("work-time", 31L, true));
            callRealGrantAttributes();

            BizException exception = assertThrows(BizException.class, () -> service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(),
                    List.of(new ApplyGrantPlanReq.UpdateItem(5L, null, "work-time", null)), List.of())));

            assertEquals(20041, exception.getErrorCode());
        }

        @Test
        void shouldRejectUpdateCanGrantOnlyWhenRecordAlreadyHasCondition() {
            // 只改 canGrant=true：已有条件的记录变为可转授，最终态拒绝（计划不携带 conditionCode，条件不加载）
            RoleResourcePermission current = existing(5L, null, "MANUAL");
            current.setConditionId(31L);
            stubUpdateRemoveBase(current);
            callRealGrantAttributes();

            BizException exception = assertThrows(BizException.class, () -> service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(),
                    List.of(new ApplyGrantPlanReq.UpdateItem(5L, Boolean.TRUE, null, null)), List.of())));

            assertEquals(20041, exception.getErrorCode());
        }

        @Test
        void shouldPrefer20041WhenBothInvariantsViolated() {
            // 契约优先级（api-contract 总册 §11.4）：20041 -> 20042，停用条件 + canGrant=true 首个命中 20041
            stubCreateBase();
            stubConditions(condition("biz-hours", 30L, false));
            callRealGrantAttributes();

            BizException exception = assertThrows(BizException.class, () -> service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(new ApplyGrantPlanReq.CreateItem(
                    key("report:sales", ScopeMode.INSTANCE, "biz-hours", true), null, List.of())),
                    List.of(), List.of())));

            assertEquals(20041, exception.getErrorCode());
        }

        @Test
        void shouldAllowMainCreateWithConditionAndCanGrantFalse() {
            stubCreateBase();
            stubConditions(condition("work-time", 31L, true));
            callRealGrantAttributes();
            stubDelegationAllowed();

            PermissionGrantPlanDomainService.PreparedGrantPlan prepared = service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(new ApplyGrantPlanReq.CreateItem(
                    key("report:sales", ScopeMode.INSTANCE, "work-time", false), null, List.of())),
                    List.of(), List.of()));

            assertEquals(1, prepared.creates().size());
            assertEquals(31L, prepared.creates().get(0).permission().getConditionId());
        }

        @Test
        void shouldAllowUpdateClearingConditionOnCanGrantRecord() {
            // 清条件（conditionCode=""）后最终态无条件：canGrant=true 不再违反 20041
            RoleResourcePermission current = existing(5L, null, "MANUAL");
            current.setCanGrant(true);
            current.setConditionId(31L);
            stubUpdateRemoveBase(current);
            callRealGrantAttributes();
            stubDelegationAllowed();

            PermissionGrantPlanDomainService.PreparedGrantPlan prepared = service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(),
                    List.of(new ApplyGrantPlanReq.UpdateItem(5L, null, "", null)), List.of()));

            assertEquals(1, prepared.updates().size());
            assertNull(prepared.updates().get(0).getConditionId());
        }

        @Test
        void shouldAllowUpdateCanGrantFalseWithExistingCondition() {
            RoleResourcePermission current = existing(5L, null, "MANUAL");
            current.setCanGrant(true);
            current.setConditionId(31L);
            stubUpdateRemoveBase(current);
            callRealGrantAttributes();
            stubDelegationAllowed();

            PermissionGrantPlanDomainService.PreparedGrantPlan prepared = service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(),
                    List.of(new ApplyGrantPlanReq.UpdateItem(5L, Boolean.FALSE, null, null)), List.of()));

            assertEquals(1, prepared.updates().size());
            assertEquals(Boolean.FALSE, prepared.updates().get(0).getCanGrant());
        }

        @Test
        void shouldRejectMainCreateWithDisabledCondition() {
            stubCreateBase();
            stubConditions(condition("biz-hours", 30L, false));
            callRealGrantAttributes();

            BizException exception = assertThrows(BizException.class, () -> service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(new ApplyGrantPlanReq.CreateItem(
                    key("report:sales", ScopeMode.INSTANCE, "biz-hours", false), null, List.of())),
                    List.of(), List.of())));

            assertEquals(20042, exception.getErrorCode());
        }

        @Test
        void shouldRejectUpdateChangingToDisabledCondition() {
            // 当前无条件，变更到停用条件（canGrant 不变 false，不撞 20041）
            stubUpdateRemoveBase(existing(5L, null, "MANUAL"));
            stubConditions(condition("biz-hours", 30L, false));
            callRealGrantAttributes();

            BizException exception = assertThrows(BizException.class, () -> service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(),
                    List.of(new ApplyGrantPlanReq.UpdateItem(5L, null, "biz-hours", null)), List.of())));

            assertEquals(20042, exception.getErrorCode());
        }

        @Test
        void shouldRejectUpdateWithBlankConditionCodeAsNotFound() {
            // 契约三态仅精确空串=清除；全空白串按非空处理，落入 20006 fail-closed
            // （旧实现误按清除静默解绑条件，权限放宽为无条件——本用例锁住该修复）
            when(rolePermissionMapper.selectValidByRoleId(TENANT, ROLE))
                .thenReturn(List.of(existing(5L, null, "MANUAL")));
            when(typeResolutionService.batchResolveTypeValues(TENANT, "resource_type", java.util.Set.of()))
                .thenReturn(Map.of());
            when(operationPermissionMapper.selectByTenantAndResourceTypes(TENANT, java.util.Set.of(4)))
                .thenReturn(List.of(dataView()));
            when(conditionDomainService.selectValidConditionsByCodes(eq(TENANT), anySet()))
                .thenReturn(List.of());

            BizException exception = assertThrows(BizException.class, () -> service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(),
                    List.of(new ApplyGrantPlanReq.UpdateItem(5L, null, "   ", null)), List.of())));

            assertEquals(20006, exception.getErrorCode());
        }

        @Test
        void shouldAllowUpdateRewritingSameDisabledCondition() {
            // 同 id 重写 = 存量保留（2026-08-30 设计定案：按条件 id 比对豁免 20042）
            RoleResourcePermission current = existing(5L, null, "MANUAL");
            current.setConditionId(30L);
            stubUpdateRemoveBase(current);
            stubConditions(condition("biz-hours", 30L, false));
            callRealGrantAttributes();
            stubDelegationAllowed();

            PermissionGrantPlanDomainService.PreparedGrantPlan prepared = service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(),
                    List.of(new ApplyGrantPlanReq.UpdateItem(5L, Boolean.FALSE, "biz-hours", null)), List.of()));

            assertEquals(1, prepared.updates().size());
            assertEquals(30L, prepared.updates().get(0).getConditionId());
        }

        @Test
        void shouldAllowUpdateRebindingFromDisabledToEnabledCondition() {
            // 停用绑定改绑到启用条件：跨 id 变更、目标启用 -> 放行（正向锁，防豁免条件被写反）
            RoleResourcePermission current = existing(5L, null, "MANUAL");
            current.setConditionId(30L);
            stubUpdateRemoveBase(current);
            stubConditions(condition("biz-hours", 30L, false), condition("work-time", 31L, true));
            callRealGrantAttributes();
            stubDelegationAllowed();

            PermissionGrantPlanDomainService.PreparedGrantPlan prepared = service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(),
                    List.of(new ApplyGrantPlanReq.UpdateItem(5L, null, "work-time", null)), List.of()));

            assertEquals(1, prepared.updates().size());
            assertEquals(31L, prepared.updates().get(0).getConditionId());
        }

        @Test
        void shouldAllowUpdateLeavingDisabledBindingUntouched() {
            // 存量停用绑定未改 conditionCode：只改 canGrant 合法（计划不携带 conditionCode，条件不加载）
            RoleResourcePermission current = existing(5L, null, "MANUAL");
            current.setConditionId(30L);
            stubUpdateRemoveBase(current);
            callRealGrantAttributes();
            stubDelegationAllowed();

            PermissionGrantPlanDomainService.PreparedGrantPlan prepared = service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(),
                    List.of(new ApplyGrantPlanReq.UpdateItem(5L, Boolean.FALSE, null, null)), List.of()));

            assertEquals(1, prepared.updates().size());
        }
    }

    // ========== 操作适用性校验（总册 §11.4：类型隔离判定，本类型无同码定义一律 20005） ==========

    @Nested
    class OperationApplicabilityValidation {

        private static ApplyGrantPlanReq.GrantRecordKey dataKey(String resourceCode, String operationCode) {
            return new ApplyGrantPlanReq.GrantRecordKey(
                "DATA", resourceCode, "default", operationCode, ScopeMode.INSTANCE, null, null, false);
        }

        private void stubApplicabilityBase(java.util.List<OperationPermission> operations) {
            when(rolePermissionMapper.selectValidByRoleId(TENANT, ROLE)).thenReturn(List.of());
            when(typeResolutionService.batchResolveTypeValues(TENANT, "resource_type", java.util.Set.of("DATA")))
                .thenReturn(Map.of("DATA", 4));
            when(typeResolutionService.batchResolveResourceIds(eq(TENANT), any()))
                .thenReturn(Map.of(
                    new ResourceResolveKey("DATA", "report:sales", "default", null), 101L,
                    new ResourceResolveKey("DATA", "city:shanghai", "default", null), 102L));
            when(operationPermissionMapper.selectByTenantAndResourceTypes(TENANT, java.util.Set.of(4)))
                .thenReturn(operations);
        }

        @Test
        void shouldRejectCreateWithOperationOfAnotherType() {
            // VIEW 只在 USER(7) 下有定义，DATA 主权限写 VIEW：按类型读取只拿到 DATA 的定义
            //（有 EXPORT、没有 VIEW）→ 20005（T-PERM-125 前此处返回 20008）
            stubApplicabilityBase(List.of(typedOp(4, "EXPORT", 4L)));
            ApplyGrantPlanReq.GrantPlan plan = new ApplyGrantPlanReq.GrantPlan(
                List.of(new ApplyGrantPlanReq.CreateItem(
                    dataKey("report:sales", "VIEW"), null, List.of())),
                List.of(), List.of());

            BizException exception = assertThrows(BizException.class,
                () -> service.prevalidate(TENANT, SUBJECT, ROLE, null, plan));
            assertEquals(20005, exception.getErrorCode());
        }

        @Test
        void shouldRejectNestedChildCreateWithOperationOfAnotherType() {
            // 主权限 DATA/VIEW 命中；嵌套子权限 DATA/EXPORT 的 EXPORT 只在 USER(7) 下有定义，
            // DATA 的读取结果里没有 → 20005（T-PERM-125 前此处返回 20008）
            stubApplicabilityBase(List.of(typedOp(4, "VIEW", 2L)));
            ApplyGrantPlanReq.GrantPlan plan = new ApplyGrantPlanReq.GrantPlan(
                List.of(new ApplyGrantPlanReq.CreateItem(
                    dataKey("report:sales", "VIEW"), null,
                    List.of(dataKey("city:shanghai", "EXPORT")))),
                List.of(), List.of());

            BizException exception = assertThrows(BizException.class,
                () -> service.prevalidate(TENANT, SUBJECT, ROLE, null, plan));
            assertEquals(20005, exception.getErrorCode());
        }

        @Test
        void shouldRejectChildCreateByParentIdWithOperationOfAnotherType() {
            // parentPermissionId 挂父形态：VIEW 只在 USER(7) 下有定义，DATA 的读取结果为空 → 20005
            //（T-PERM-125 前此处返回 20008）
            when(rolePermissionMapper.selectValidByRoleId(TENANT, ROLE))
                .thenReturn(List.of(existing(1L, null, "MANUAL")));
            when(typeResolutionService.batchResolveTypeValues(TENANT, "resource_type", java.util.Set.of("DATA")))
                .thenReturn(Map.of("DATA", 4));
            when(typeResolutionService.batchResolveResourceIds(eq(TENANT), any()))
                .thenReturn(Map.of(new ResourceResolveKey("DATA", "report:sales", "default", null), 101L));
            when(operationPermissionMapper.selectByTenantAndResourceTypes(TENANT, java.util.Set.of(4)))
                .thenReturn(List.of());
            ApplyGrantPlanReq.GrantPlan plan = new ApplyGrantPlanReq.GrantPlan(
                List.of(new ApplyGrantPlanReq.CreateItem(
                    dataKey("report:sales", "VIEW"), 1L, List.of())),
                List.of(), List.of());

            BizException exception = assertThrows(BizException.class,
                () -> service.prevalidate(TENANT, SUBJECT, ROLE, null, plan));
            assertEquals(20005, exception.getErrorCode());
        }

        @Test
        void shouldRejectCreateWithUnknownOperationCodeAsOperationNotFound() {
            // SYNC 任何类型都没有 → 20005（与「存在于其他类型」同码，T-PERM-125 起不再区分）
            stubApplicabilityBase(List.of(typedOp(4, "VIEW", 2L)));
            ApplyGrantPlanReq.GrantPlan plan = new ApplyGrantPlanReq.GrantPlan(
                List.of(new ApplyGrantPlanReq.CreateItem(
                    dataKey("report:sales", "SYNC"), null, List.of())),
                List.of(), List.of());

            BizException exception = assertThrows(BizException.class,
                () -> service.prevalidate(TENANT, SUBJECT, ROLE, null, plan));
            assertEquals(20005, exception.getErrorCode());
        }
    }

    // ========== 操作定义读取范围（T-PERM-125：按类型集合读取） ==========

    @Nested
    class OperationDefinitionReadScope {

        /** 类型范围授权行（scopeAll，无资源实体）：类型值由用例指定 */
        private static RoleResourcePermission scopeAllRow(long id, int resourceType) {
            RoleResourcePermission row = existing(id, null, "MANUAL");
            row.setResourceType(resourceType);
            row.setResourceEntityId(null);
            row.setScopeAll(true);
            return row;
        }

        @Test
        void shouldReadOperationsOfCreateUpdateRemoveAndCascadedTypes() {
            // 读取入参 = 新建项的类型 DATA(4) + 被更新行 USER(7) + 被删除行 ROLE(5) + 级联子权限 MENU(21)。
            // 只读新建项的类型时，被更新行按操作位反查不到、被 20036 误拒，删除审计键丢失操作码
            when(rolePermissionMapper.selectValidByRoleId(TENANT, ROLE))
                .thenReturn(List.of(scopeAllRow(5L, 7), scopeAllRow(6L, 5)));
            when(typeResolutionService.batchResolveTypeValues(TENANT, "resource_type", java.util.Set.of("DATA")))
                .thenReturn(Map.of("DATA", 4));
            when(typeResolutionService.batchResolveResourceIds(eq(TENANT), any()))
                .thenReturn(Map.of(new ResourceResolveKey("DATA", "report:sales", "default", null), 101L));
            when(rolePermissionMapper.selectValidByDependOns(TENANT, java.util.Set.of(6L)))
                .thenReturn(List.of(scopeAllRow(7L, 21)));
            when(operationPermissionMapper.selectByTenantAndResourceTypes(TENANT, java.util.Set.of(4, 5, 7, 21)))
                .thenReturn(List.of(dataView(), typedOp(7, "VIEW", 2L), typedOp(5, "VIEW", 2L),
                    typedOp(21, "VIEW", 2L)));
            when(typeResolutionService.batchResolveTypeCodes(TENANT, "resource_type", java.util.Set.of(5, 7, 21)))
                .thenReturn(Map.of(5, "ROLE", 7, "USER", 21, "MENU"));
            stubDelegationAllowed();

            PermissionGrantPlanDomainService.PreparedGrantPlan prepared = service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(
                    List.of(new ApplyGrantPlanReq.CreateItem(
                        key("report:sales", ScopeMode.INSTANCE, null, false), null, List.of())),
                    List.of(new ApplyGrantPlanReq.UpdateItem(5L, Boolean.TRUE, null, null)), List.of(6L)));

            // 四类行的操作码都取自同一份按类型读取的结果（审计键顺序：新建、更新、显式删除、级联子权限）
            assertEquals(
                List.of("ADD DATA/VIEW", "UPDATE USER/VIEW", "REMOVE ROLE/VIEW", "REMOVE MENU/VIEW"),
                prepared.auditKeys().stream()
                    .map(auditKey -> auditKey.changeType() + " " + auditKey.resourceTypeCode()
                        + "/" + auditKey.operationCode())
                    .toList());
            verify(operationPermissionMapper).selectByTenantAndResourceTypes(TENANT, java.util.Set.of(4, 5, 7, 21));
        }

        @Test
        void shouldReadWithEmptyTypeSetWhenNoRowCarriesResourceType() {
            // 类型集合为空（只删一行，且该行资源类型为空）时以空集合调用读取——领域服务对空集合短路、
            // 不产生 SQL；删除审计键的操作码降级为 null，删除不被阻塞
            RoleResourcePermission legacy = existing(6L, null, "MANUAL");
            legacy.setResourceType(null);
            when(rolePermissionMapper.selectValidByRoleId(TENANT, ROLE)).thenReturn(List.of(legacy));

            PermissionGrantPlanDomainService.PreparedGrantPlan prepared = service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(), List.of(), List.of(6L)));

            assertNull(prepared.auditKeys().get(0).operationCode());
            verify(operationPermissionMapper).selectByTenantAndResourceTypes(TENANT, java.util.Set.of());
        }
    }

    // ========== 不变量反例 ==========

    @Nested
    class InvariantViolations {

        @Test
        void shouldRejectUpdateAndRemoveOnSameId() {

            BizException exception = assertThrows(BizException.class, () -> service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(),
                    List.of(new ApplyGrantPlanReq.UpdateItem(5L, Boolean.TRUE, null, null)), List.of(5L))));

            assertEquals(cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode
                .VALIDATION_FAILED.getCode(), exception.getErrorCode());
        }

        @Test
        void shouldRejectDuplicateRemoveIds() {
            BizException exception = assertThrows(BizException.class, () -> service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(), List.of(), List.of(5L, 5L))));

            assertEquals(cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode
                .VALIDATION_FAILED.getCode(), exception.getErrorCode());
        }

        @Test
        void shouldRejectUpdateWhenPermissionMissing() {
            when(rolePermissionMapper.selectValidByRoleId(TENANT, ROLE)).thenReturn(List.of());

            BizException exception = assertThrows(BizException.class, () -> service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(),
                    List.of(new ApplyGrantPlanReq.UpdateItem(99L, Boolean.TRUE, null, null)), List.of())));

            assertEquals(20036, exception.getErrorCode());
        }

        @Test
        void shouldRejectChildCreateWhenParentMissing() {
            when(rolePermissionMapper.selectValidByRoleId(TENANT, ROLE)).thenReturn(List.of());

            BizException exception = assertThrows(BizException.class, () -> service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(new ApplyGrantPlanReq.CreateItem(
                    key("city:shanghai", ScopeMode.INSTANCE, null, false), 99L, List.of())),
                    List.of(), List.of())));

            assertEquals(20009, exception.getErrorCode());
        }

        @Test
        void shouldRejectUpdateOnAutoDepRecord() {
            when(rolePermissionMapper.selectValidByRoleId(TENANT, ROLE))
                .thenReturn(List.of(existing(5L, null, "AUTO_DEP")));

            BizException exception = assertThrows(BizException.class, () -> service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(),
                    List.of(new ApplyGrantPlanReq.UpdateItem(5L, Boolean.TRUE, null, null)), List.of())));

            assertEquals(20034, exception.getErrorCode());
        }

        @Test
        void shouldRejectRemoveOnAutoDepRecord() {
            when(rolePermissionMapper.selectValidByRoleId(TENANT, ROLE))
                .thenReturn(List.of(existing(5L, null, "AUTO_DEP")));

            BizException exception = assertThrows(BizException.class, () -> service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(), List.of(), List.of(5L))));

            assertEquals(20034, exception.getErrorCode());
        }

        @Test
        void shouldRejectChildCreateUnderAutoDepParent() {
            when(rolePermissionMapper.selectValidByRoleId(TENANT, ROLE))
                .thenReturn(List.of(existing(5L, null, "AUTO_DEP")));

            BizException exception = assertThrows(BizException.class, () -> service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(new ApplyGrantPlanReq.CreateItem(
                    key("city:shanghai", ScopeMode.INSTANCE, null, false), 5L, List.of())),
                    List.of(), List.of())));

            assertEquals(20034, exception.getErrorCode());
        }

        // ========== T-PERM-062：AUTHORITY_ROOT 种子行只读（20061，对齐 AUTO_DEP 只读三面） ==========

        @org.junit.jupiter.params.ParameterizedTest
        @org.junit.jupiter.params.provider.ValueSource(strings = {"AUTHORITY_ROOT", "BOOTSTRAP_SEED"})
        void shouldRejectUpdateOnAuthorityRootRecord(String source) {
            when(rolePermissionMapper.selectValidByRoleId(TENANT, ROLE))
                .thenReturn(List.of(existing(5L, null, source)));

            BizException exception = assertThrows(BizException.class, () -> service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(),
                    List.of(new ApplyGrantPlanReq.UpdateItem(5L, Boolean.TRUE, null, null)), List.of())));

            assertEquals("BOOTSTRAP_SEED".equals(source) ? 20074 : 20061, exception.getErrorCode());
        }

        @org.junit.jupiter.params.ParameterizedTest
        @org.junit.jupiter.params.provider.ValueSource(strings = {"AUTHORITY_ROOT", "BOOTSTRAP_SEED"})
        void shouldRejectRemoveOnAuthorityRootRecord(String source) {
            when(rolePermissionMapper.selectValidByRoleId(TENANT, ROLE))
                .thenReturn(List.of(existing(5L, null, source)));

            BizException exception = assertThrows(BizException.class, () -> service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(), List.of(), List.of(5L))));

            assertEquals("BOOTSTRAP_SEED".equals(source) ? 20074 : 20061, exception.getErrorCode());
        }

        @org.junit.jupiter.params.ParameterizedTest
        @org.junit.jupiter.params.provider.ValueSource(strings = {"AUTHORITY_ROOT", "BOOTSTRAP_SEED"})
        void shouldRejectChildCreateUnderAuthorityRootParent(String source) {
            when(rolePermissionMapper.selectValidByRoleId(TENANT, ROLE))
                .thenReturn(List.of(existing(5L, null, source)));

            BizException exception = assertThrows(BizException.class, () -> service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(new ApplyGrantPlanReq.CreateItem(
                    key("city:shanghai", ScopeMode.INSTANCE, null, false), 5L, List.of())),
                    List.of(), List.of())));

            assertEquals("BOOTSTRAP_SEED".equals(source) ? 20074 : 20061, exception.getErrorCode());
        }

        @Test
        void shouldRejectRemoveWhenAffectedRowCountChanges() {
            PermissionGrantPlanDomainService.PreparedGrantPlan prepared =
                new PermissionGrantPlanDomainService.PreparedGrantPlan(
                    TENANT, ROLE, List.of(), List.of(), List.of(99L), java.util.Set.of(), List.of(), java.util.Set.of());
            when(rolePermissionMapper.softDeleteBatch(eq(TENANT), eq(List.of(99L)), any()))
                .thenReturn(0);

            BizException exception = assertThrows(BizException.class, () -> service.apply(prepared));

            assertEquals(20036, exception.getErrorCode());
        }

        @Test
        void shouldRejectPlanWhenOperatorCannotDelegate() {
            stubCreateBase();
            DomainConfig subPerm = new DomainConfig();
            subPerm.setBizDomainId(7L);
            subPerm.setConfigType("SUB_PERM");
            subPerm.setExtra("*");
            when(domainClassifyService.findDomainIdsByTypeCodes(TENANT, java.util.Set.of("DATA")))
                .thenReturn(Map.of("DATA", 7L));
            when(domainConfigMapper.selectByTenantId(TENANT)).thenReturn(List.of(subPerm));
            when(permissionGrantDomainService.checkCanGrant(eq(TENANT), eq(SUBJECT), any(), eq(null)))
                .thenAnswer(invocation -> {
                    java.util.Set<PermissionGrantDomainService.GrantCheckKey> keys = invocation.getArgument(2);
                    return keys.stream().collect(java.util.stream.Collectors.toMap(
                        java.util.function.Function.identity(),
                        key -> new PermissionGrantDomainService.GrantCheckResult(false, "NO_DELEGABLE_PERMISSION")));
                });

            BizException exception = assertThrows(BizException.class, () ->
                service.prevalidate(TENANT, SUBJECT, ROLE, null, nestedCreatePlan()));

            assertEquals(20040, exception.getErrorCode());
        }

        @Test
        void shouldLoadOperationsOnceAndDelegateOncePerPlan() {
            // 固定批次数断言：整计划一次操作定义按类型加载 + 一次委托批量校验（与类型数无关）
            stubCreateBase();
            stubDelegationAllowed();
            stubSubPermConfig("*", 7L);

            service.prevalidate(TENANT, SUBJECT, ROLE, null, nestedCreatePlan());

            verify(operationPermissionMapper, times(1)).selectByTenantAndResourceTypes(TENANT, java.util.Set.of(4));
            verify(permissionGrantDomainService, times(1)).checkCanGrant(eq(TENANT), eq(SUBJECT), any(), eq(null));
        }
    }

    // ========== SUB_PERM 四格（INSTANCE/ALL × 具体域/全局域） ==========

    @Nested
    class SubPermFourGrid {

        @Test
        void shouldAllowChildCreateForAllScopeChildInSpecificDomain() {
            stubCreateBase();
            stubDelegationAllowed();
            stubSubPermConfig("*", 7L);

            PermissionGrantPlanDomainService.PreparedGrantPlan prepared = service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(new ApplyGrantPlanReq.CreateItem(
                    key("report:sales", ScopeMode.INSTANCE, null, false), null,
                    List.of(key(null, ScopeMode.ALL, null, false)))),
                    List.of(), List.of()));

            assertEquals(1, prepared.creates().get(0).children().size());
            assertEquals(ScopeMode.ALL, prepared.auditKeys().get(1).scopeMode());
        }

        @Test
        void shouldAllowChildCreateForInstanceChildInGlobalDomain() {
            stubCreateBase();
            stubDelegationAllowed();
            // 全局域：父类型未被具体域认领 -> 域分类回退全局域（findDomainIds 语义）
            stubSubPermConfig("*", 99L);

            PermissionGrantPlanDomainService.PreparedGrantPlan prepared = service.prevalidate(
                TENANT, SUBJECT, ROLE, null, nestedCreatePlan());

            assertEquals(1, prepared.creates().get(0).children().size());
        }

        @Test
        void shouldFailClosedWhenSubPermConfigIsMissing() {
            stubCreateBase();
            when(domainClassifyService.findDomainIdsByTypeCodes(TENANT, java.util.Set.of("DATA")))
                .thenReturn(Map.of("DATA", 7L));
            when(domainConfigMapper.selectByTenantId(TENANT)).thenReturn(List.of());

            BizException exception = assertThrows(BizException.class, () ->
                service.prevalidate(TENANT, SUBJECT, ROLE, null, nestedCreatePlan()));

            assertEquals(20011, exception.getErrorCode());
        }
    }

    // ========== SubPermissionPolicy 判定优先级（契约 §11.5 读写同源） ==========

    @Nested
    class SubPermissionPolicyResolution {

        private PermissionGrantPlanDomainService.SubPermissionPolicy resolve(DomainConfig config) {
            return service.parseSubPermissionPolicy(config, "MENU");
        }

        @Test
        void shouldReturnConfigMissingWhenConfigAbsent() {
            var policy = resolve(null);
            assertEquals(PermissionGrantPlanDomainService.SubPermissionPolicy.Mode.ALLOW_NONE, policy.mode());
            assertEquals("CONFIG_MISSING", policy.reason());
            assertFalse(policy.allows("BUTTON"));
        }

        @Test
        void shouldReturnConfigEmptyWhenExtraBlank() {
            DomainConfig config = new DomainConfig();
            config.setExtra("   ");
            var policy = resolve(config);
            assertEquals("CONFIG_EMPTY", policy.reason());
        }

        @Test
        void shouldReturnAllowAllForTopLevelWildcard() {
            DomainConfig config = new DomainConfig();
            config.setExtra(" * ");
            var policy = resolve(config);
            assertEquals(PermissionGrantPlanDomainService.SubPermissionPolicy.Mode.ALLOW_ALL, policy.mode());
            assertTrue(policy.allows("ANY_TYPE"));
        }

        @Test
        void shouldReturnConfigInvalidForNonStringParentTypeScalar() {
            DomainConfig config = new DomainConfig();
            config.setExtra("{\"allowed\":[{\"parent_type\":5,\"child_types\":[\"BUTTON\"]}]}");
            // 数字标量经 asText 会收编为 "5"——契约要求非字符串结构非法，落 CONFIG_INVALID
            assertEquals("CONFIG_INVALID", resolve(config).reason());
        }

        @Test
        void shouldReturnConfigInvalidForNonStringChildTypeScalar() {
            DomainConfig config = new DomainConfig();
            config.setExtra("{\"allowed\":[{\"parent_type\":\"MENU\",\"child_types\":[5]}]}");
            assertEquals("CONFIG_INVALID", resolve(config).reason());
        }

        @Test
        void shouldReturnConfigInvalidForBrokenJson() {
            DomainConfig config = new DomainConfig();
            config.setExtra("{not-json");
            assertEquals("CONFIG_INVALID", resolve(config).reason());
        }

        @Test
        void shouldReturnConfigInvalidForMalformedItemEvenIfUnmatched() {
            DomainConfig config = new DomainConfig();
            config.setExtra("{\"allowed\":[{\"parent_type\":\"API\",\"child_types\":[\"X\"]},{\"child_types\":[]}]}");
            // 非匹配项结构非法同样 CONFIG_INVALID（无法证明属于其他父类型，全局结构错误）
            assertEquals("CONFIG_INVALID", resolve(config).reason());
        }

        @Test
        void shouldReturnParentNotConfiguredWhenNoMatch() {
            DomainConfig config = new DomainConfig();
            config.setExtra("{\"allowed\":[{\"parent_type\":\"API\",\"child_types\":[\"X\"]}]}");
            assertEquals("PARENT_NOT_CONFIGURED", resolve(config).reason());
        }

        @Test
        void shouldReturnAllowAllForNestedWildcard() {
            DomainConfig config = new DomainConfig();
            config.setExtra("{\"allowed\":[{\"parent_type\":\"MENU\",\"child_types\":[\"*\"]}]}");
            var policy = resolve(config);
            assertEquals(PermissionGrantPlanDomainService.SubPermissionPolicy.Mode.ALLOW_ALL, policy.mode());
        }

        @Test
        void shouldReturnUnionDedupedList() {
            DomainConfig config = new DomainConfig();
            config.setExtra("{\"allowed\":[{\"parent_type\":\"MENU\",\"child_types\":[\"BUTTON\"]},"
                + "{\"parent_type\":\"menu\",\"child_types\":[\"DATA\",\"button\"]},{\"parent_type\":\"MENU\",\"child_types\":[]}]}");
            var policy = resolve(config);
            assertEquals(PermissionGrantPlanDomainService.SubPermissionPolicy.Mode.ALLOW_LIST, policy.mode());
            assertEquals(List.of("BUTTON", "DATA"), policy.allowedTypeCodes());
            assertTrue(policy.allows("button"));
            assertFalse(policy.allows("API"));
        }

        @Test
        void shouldReturnChildTypesEmptyWhenAllMatchesEmpty() {
            DomainConfig config = new DomainConfig();
            config.setExtra("{\"allowed\":[{\"parent_type\":\"MENU\",\"child_types\":[]}]}");
            assertEquals("CHILD_TYPES_EMPTY", resolve(config).reason());
        }

        @Test
        void shouldThrow20007ForUnknownParentType() {
            when(typeResolutionService.resolveTypeValue(TENANT, "resource_type", "MENU"))
                .thenReturn(null);

            BizException exception = assertThrows(BizException.class,
                () -> service.resolveSubPermissionPolicy(TENANT, "MENU"));

            assertEquals(20007, exception.getErrorCode());
        }

        @Test
        void shouldResolvePolicyThroughPublicEntryPoint() {
            when(typeResolutionService.resolveTypeValue(TENANT, "resource_type", "MENU"))
                .thenReturn(4);
            DomainConfig config = new DomainConfig();
            config.setBizDomainId(7L);
            config.setConfigType("SUB_PERM");
            config.setExtra("{\"allowed\":[{\"parent_type\":\"MENU\",\"child_types\":[\"BUTTON\"]}]}");
            when(domainClassifyService.findDomainIdsByTypeCodes(TENANT, java.util.Set.of("MENU")))
                .thenReturn(Map.of("MENU", 7L));
            when(domainConfigMapper.selectByTenantId(TENANT)).thenReturn(List.of(config));

            var policy = service.resolveSubPermissionPolicy(TENANT, "MENU");

            assertEquals(PermissionGrantPlanDomainService.SubPermissionPolicy.Mode.ALLOW_LIST, policy.mode());
            assertEquals(List.of("BUTTON"), policy.allowedTypeCodes());
        }
    }

    /** T-PERM-048 内联轨回归锁（定案①：apply-grant-plan 同事务创建/编辑/回收，1:1 不可共享） */
    @Nested
    class TPerm048InlineTrack {

        private static final ApplyGrantPlanReq.InlineConditionDef DEF =
            new ApplyGrantPlanReq.InlineConditionDef("内联条件", "{}", null);

        private PermissionCondition inlineCondition(long id, String code) {
            PermissionCondition condition = new PermissionCondition();
            condition.setId(id);
            condition.setTenantId(TENANT);
            condition.setCode(code);
            condition.setName("内联条件");
            condition.setConditionRules("{}");
            condition.setEnabled(true);
            condition.setSource(cn.ac.fage.accessmesh.access.rule.enums.ConditionSource.INLINE.getValue());
            return condition;
        }

        private PermissionCondition managedCondition(long id, String code) {
            PermissionCondition condition = inlineCondition(id, code);
            condition.setSource(cn.ac.fage.accessmesh.access.rule.enums.ConditionSource.MANAGED.getValue());
            return condition;
        }

        @Test
        void shouldCreateInlineConditionAndBindOnCreateKey() {
            // 创建轨：key.inlineCondition 落库（同事务）并绑定为该行条件（旧实现无内联形态）
            stubCreateBase();
            stubDelegationAllowed();
            PermissionCondition created = inlineCondition(99L, "inline-abc");
            when(conditionDomainService.createInlineCondition(eq(TENANT), eq(SUBJECT), any()))
                .thenReturn(created);

            var prepared = service.prevalidate(TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(new ApplyGrantPlanReq.CreateItem(
                    new ApplyGrantPlanReq.GrantRecordKey("DATA", "report:sales", "default",
                        "VIEW", ScopeMode.INSTANCE, null, DEF, null), null, List.of())),
                    List.of(), List.of()));

            assertEquals(99L, prepared.creates().get(0).permission().getConditionId());
            verify(conditionDomainService).createInlineCondition(eq(TENANT), eq(SUBJECT), eq(DEF));
        }

        @Test
        void shouldRejectWhenConditionCodeAndInlineTogether() {
            // 二选一互斥：conditionCode（引用轨）与 inlineCondition（内联轨）同现拒绝（validateKeyShapes 期，早于类型解析）
            assertThrows(BizException.class, () -> service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(new ApplyGrantPlanReq.CreateItem(
                    new ApplyGrantPlanReq.GrantRecordKey("DATA", "report:sales", "default",
                        "VIEW", ScopeMode.INSTANCE, "work-time", DEF, null), null, List.of())),
                    List.of(), List.of())));
            verify(conditionDomainService, never()).createInlineCondition(any(), any(), any());
        }

        @Test
        void shouldRejectUpdateWhenConditionCodeAndInlineTogether() {
            // update 轨同款互斥（双轨评审 P1 补拒）：conditionCode 非空 + inlineCondition 同传拒绝
            // ——旧实现静默落内联丢弃引用（20006 存在性预检仍跑，本用例用已知条件短路无关面）
            stubUpdateRemoveBase(existing(5L, null, "MANUAL"));
            when(conditionDomainService.selectValidConditionsByCodes(eq(TENANT), anySet()))
                .thenReturn(List.of(managedCondition(31L, "work-time")));

            assertThrows(BizException.class, () -> service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(),
                    List.of(new ApplyGrantPlanReq.UpdateItem(5L, null, "work-time", DEF)), List.of())));
            verify(conditionDomainService, never()).createInlineCondition(any(), any(), any());
        }

        @Test
        void shouldRejectChildKeyWithInlineCondition() {
            // 20043 同口径覆盖内联：子权限不承载任何形态的条件绑定（create 循环期拒绝，早于类型解析）
            RoleResourcePermission parent = existing(5L, null, "MANUAL");
            when(rolePermissionMapper.selectValidByRoleId(TENANT, ROLE)).thenReturn(List.of(parent));

            BizException exception = assertThrows(BizException.class, () -> service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(new ApplyGrantPlanReq.CreateItem(
                    new ApplyGrantPlanReq.GrantRecordKey("DATA", "report:sales", "default",
                        "VIEW", ScopeMode.INSTANCE, null, DEF, null), 5L, List.of())),
                    List.of(), List.of())));

            assertEquals(20043, exception.getErrorCode());
        }

        @Test
        void shouldReject20060WhenConditionCodeReferencesInline() {
            // 1:1 的 API 焊点：conditionCode 引用轨值域=MANAGED（旧实现可引用任意条件）
            stubCreateBase();
            PermissionCondition inline = inlineCondition(99L, "inline-abc");
            when(conditionDomainService.selectValidConditionsByCodes(eq(TENANT), anySet()))
                .thenReturn(List.of(inline));

            BizException exception = assertThrows(BizException.class, () -> service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(new ApplyGrantPlanReq.CreateItem(
                    new ApplyGrantPlanReq.GrantRecordKey("DATA", "report:sales", "default",
                        "VIEW", ScopeMode.INSTANCE, "inline-abc", null, null), null, List.of())),
                    List.of(), List.of())));

            assertEquals(20060, exception.getErrorCode());
        }

        @Test
        void shouldEditExistingInlineOnUpdateKeepingBinding() {
            // 就地编辑：现绑定为 INLINE → editInlineCondition 同 id 保持（不新建、不回收）
            RoleResourcePermission row = existing(5L, null, "MANUAL");
            row.setConditionId(99L);
            stubUpdateRemoveBase(row);
            PermissionCondition current = inlineCondition(99L, "inline-abc");
            when(conditionDomainService.selectValidConditionsByIds(eq(TENANT), anySet()))
                .thenReturn(List.of(current));

            stubDelegationAllowed();
            var prepared = service.prevalidate(TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(),
                    List.of(new ApplyGrantPlanReq.UpdateItem(5L, null, null,
                        new ApplyGrantPlanReq.InlineConditionDef("改名", RULES_JSON, null))),
                    List.of()));

            RoleResourcePermission updated = prepared.updates().get(0);
            assertEquals(99L, updated.getConditionId());
            verify(conditionDomainService).editInlineCondition(eq(TENANT), eq(SUBJECT), eq(current), any());
            verify(conditionDomainService, never()).createInlineCondition(any(), any(), any());
            assertTrue(prepared.inlineRecycleCandidates().isEmpty());
        }

        @Test
        void shouldRebindToNewInlineWhenCurrentIsNullOrManaged() {
            // 换绑：inlineCondition 非空 = 最终条件为内联（现绑定 null/MANAGED → 新建内联行）
            stubUpdateRemoveBase(existing(5L, null, "MANUAL"));
            when(conditionDomainService.createInlineCondition(eq(TENANT), eq(SUBJECT), any()))
                .thenReturn(inlineCondition(100L, "inline-new"));
            stubDelegationAllowed();

            var prepared = service.prevalidate(TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(),
                    List.of(new ApplyGrantPlanReq.UpdateItem(5L, null, null, DEF)), List.of()));

            assertEquals(100L, prepared.updates().get(0).getConditionId());
            verify(conditionDomainService).createInlineCondition(eq(TENANT), eq(SUBJECT), eq(DEF));
            assertTrue(prepared.inlineRecycleCandidates().isEmpty());
        }

        @Test
        void shouldCollectRecycleCandidateWhenClearingInlineBinding() {
            // 回收候选：清除内联绑定（conditionCode=""）→ 原 id 进候选（apply 段归零回收）
            RoleResourcePermission row = existing(5L, null, "MANUAL");
            row.setConditionId(99L);
            stubUpdateRemoveBase(row);
            when(conditionDomainService.selectValidConditionsByIds(eq(TENANT), anySet()))
                .thenReturn(List.of(inlineCondition(99L, "inline-abc")));
            stubDelegationAllowed();

            var prepared = service.prevalidate(TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(),
                    List.of(new ApplyGrantPlanReq.UpdateItem(5L, null, "", null)), List.of()));

            assertNull(prepared.updates().get(0).getConditionId());
            assertTrue(prepared.inlineRecycleCandidates().contains(99L));
        }

        @Test
        void shouldRecycleOrphanInlineConditionsOnApply() {
            // apply 末段：removes/updates 落库后判定引用归零回收（旧实现无回收面=孤儿累积）
            var prepared = new PermissionGrantPlanDomainService.PreparedGrantPlan(
                TENANT, ROLE, List.of(), List.of(), List.of(5L), java.util.Set.of(), List.of(),
                java.util.Set.of(99L));
            when(rolePermissionMapper.softDeleteBatch(eq(TENANT), eq(List.of(5L)), any()))
                .thenReturn(1);

            service.apply(prepared);

            verify(conditionDomainService).recycleOrphanInlineConditions(TENANT, java.util.Set.of(99L));
        }

        @Test
        void shouldNotRecycleManagedConditionCandidates() {
            // 回收候选含 MANAGED 来源 id：prevalidate 收集不做来源过滤，过滤在回收侧
            //（PermissionConditionDomainServiceImplTest.recycleShouldFilterManaged 补锁；此处锁候选透传语义）
            RoleResourcePermission row = existing(5L, null, "MANUAL");
            row.setConditionId(31L);
            stubUpdateRemoveBase(row);
            when(conditionDomainService.selectValidConditionsByIds(eq(TENANT), anySet()))
                .thenReturn(List.of(managedCondition(31L, "work-time")));
            when(conditionDomainService.createInlineCondition(eq(TENANT), eq(SUBJECT), any()))
                .thenReturn(inlineCondition(100L, "inline-new"));
            stubDelegationAllowed();

            var prepared = service.prevalidate(TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(),
                    List.of(new ApplyGrantPlanReq.UpdateItem(5L, null, "", DEF)), List.of()));

            assertTrue(prepared.inlineRecycleCandidates().contains(31L));
        }

        private static final String RULES_JSON =
            "{\"logic\":\"AND\",\"items\":[]}";
    }
}
