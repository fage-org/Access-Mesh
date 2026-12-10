package cn.ac.fage.accessmesh.access.grant.service.domain.impl;

import tools.jackson.databind.json.JsonMapper;

import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.ac.fage.accessmesh.access.grant.dto.req.ApplyGrantPlanReq;
import cn.ac.fage.accessmesh.access.resource.dto.req.ResourceResolveKey;
import cn.ac.fage.accessmesh.access.type.entity.OperationPermission;
import cn.ac.fage.accessmesh.access.type.entity.TypeDefinition;
import cn.ac.fage.accessmesh.access.rule.entity.PermissionCondition;
import cn.ac.fage.accessmesh.access.resource.entity.ResourceEntity;
import cn.ac.fage.accessmesh.access.grant.entity.RoleResourcePermission;
import cn.ac.fage.accessmesh.access.type.service.domain.OperationPermissionDomainService;
import cn.ac.fage.accessmesh.access.type.service.domain.ResourceTypeRelationDomainService;
import cn.ac.fage.accessmesh.access.type.service.domain.TypeDefinitionDomainService;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceEntityDomainService;
import cn.ac.fage.accessmesh.access.grant.mapper.RoleResourcePermissionMapper;
import cn.ac.fage.accessmesh.access.grant.service.domain.PermissionGrantDomainService;
import cn.ac.fage.accessmesh.access.grant.service.domain.PermissionGrantPlanDomainService;
import cn.ac.fage.accessmesh.access.grant.service.domain.RoleGrantVersionDomainService;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.perm.common.cel.CompiledCelCondition;
import cn.ac.fage.accessmesh.perm.common.enums.ScopeMode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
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
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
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
    // 具体实现类 mock：主权限条件不变量用例经 doCallRealMethod 执行真实 20041 校验
    // （validateGrantAttributes 不触达实例字段，安全）；其余方法保持默认 no-op stub
    @Mock private PermissionGrantDomainServiceImpl permissionGrantDomainService;
    // T-PERM-048 内联轨：接口 mock（默认 no-op——既有用例不触内联；内联专项用例单独装配）
    @Mock private cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConditionDomainService conditionDomainService;
    @Mock private RoleResourcePermissionMapper rolePermissionMapper;
    @Mock private ResourceEntityDomainService resourceEntityDomainService;
    @Mock private OperationPermissionDomainService operationPermissionMapper;
    @Mock private TypeDefinitionDomainService typeDefinitionDomainService;
    @Mock private ResourceTypeRelationDomainService resourceTypeRelationDomainService;
    @Mock private cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService subjectDomainService;
    @Mock private RoleGrantVersionDomainService roleGrantVersionDomainService;

    private PermissionGrantPlanDomainServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new PermissionGrantPlanDomainServiceImpl(
            typeResolutionService, permissionGrantDomainService,
            conditionDomainService, rolePermissionMapper, resourceEntityDomainService, operationPermissionMapper,
            typeDefinitionDomainService, resourceTypeRelationDomainService, subjectDomainService,
            org.mockito.Mockito.mock(cn.ac.fage.accessmesh.access.resource.service.domain.ResourceAssociationDomainService.class),
            roleGrantVersionDomainService);
    }

    // ---- 2026-10-06 bootstrap 校验方案 A（用户拍板）：固定图墓碑身份写守卫 ----

    @Test
    @DisplayName("墓碑孪生行写守卫：管理角色上墓碑身份的 MANUAL 行不可撤/改（20075，旧实现无守卫必红）")
    void tombstonedSeedIdentityTwinRowRejectedOnAdminRole() {
        var twin = new RoleResourcePermission();
        twin.setId(9001L);
        twin.setResourceType(30);
        twin.setScopeAll(true);
        twin.setOperationPermissionId(2L);
        twin.setGrantSource("MANUAL");
        when(rolePermissionMapper.selectValidByRoleId(TENANT, ROLE)).thenReturn(List.of(twin));

        var tombstone = new RoleResourcePermission();
        tombstone.setId(9000L);
        tombstone.setResourceType(30);
        tombstone.setScopeAll(true);
        tombstone.setOperationPermissionId(2L);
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
        twin.setOperationPermissionId(2L);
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

    @Test
    @DisplayName("守卫按操作维度判定：墓碑操作之外的同身份 MANUAL 行可撤（旧实现按身份整行锁定必红）")
    void tombstoneGuardMatchesByOperationSoOtherOperationsStayEditable() {
        var other = new RoleResourcePermission();
        other.setId(9002L);
        other.setResourceType(30);
        other.setScopeAll(true);
        other.setOperationPermissionId(4L);
        other.setGrantSource("MANUAL");
        when(rolePermissionMapper.selectValidByRoleId(TENANT, ROLE)).thenReturn(List.of(other));

        var tombstone = new RoleResourcePermission();
        tombstone.setId(9000L);
        tombstone.setResourceType(30);
        tombstone.setScopeAll(true);
        tombstone.setOperationPermissionId(2L);
        tombstone.setGrantSource("BOOTSTRAP_SEED");
        when(rolePermissionMapper.selectSoftDeletedByRoleIds(eq(TENANT), anySet()))
            .thenReturn(List.of(tombstone));

        var role = new cn.ac.fage.accessmesh.access.role.entity.AbstractRole();
        role.setId(ROLE);
        role.setExternalId(cn.ac.fage.accessmesh.access.bootstrap.BootstrapGraphDefinition.ADMIN_ROLE_EXTERNAL_ID);
        when(subjectDomainService.selectValidRoleById(TENANT, ROLE)).thenReturn(role);

        var plan = new ApplyGrantPlanReq.GrantPlan(List.of(), List.of(), List.of(9002L));

        service.prevalidate(TENANT, SUBJECT, ROLE, null, plan);

        // 守卫确实执行（查过墓碑），同身份上其他操作的行没有被判成孪生行
        verify(rolePermissionMapper).selectSoftDeletedByRoleIds(eq(TENANT), anySet());
    }

    @Test
    @DisplayName("同身份多枚墓碑按操作合并：行命中其中任一墓碑操作即只读")
    void tombstonesOnTheSameIdentityMergeByOperation() {
        var twin = new RoleResourcePermission();
        twin.setId(9003L);
        twin.setResourceType(30);
        twin.setScopeAll(true);
        twin.setOperationPermissionId(8L);
        twin.setGrantSource("MANUAL");
        when(rolePermissionMapper.selectValidByRoleId(TENANT, ROLE)).thenReturn(List.of(twin));

        var revokedView = tombstone(9010L, 2L);
        var revokedDelete = tombstone(9011L, 8L);
        when(rolePermissionMapper.selectSoftDeletedByRoleIds(eq(TENANT), anySet()))
            .thenReturn(List.of(revokedView, revokedDelete));

        var role = new cn.ac.fage.accessmesh.access.role.entity.AbstractRole();
        role.setId(ROLE);
        role.setExternalId(cn.ac.fage.accessmesh.access.bootstrap.BootstrapGraphDefinition.ADMIN_ROLE_EXTERNAL_ID);
        when(subjectDomainService.selectValidRoleById(TENANT, ROLE)).thenReturn(role);

        var plan = new ApplyGrantPlanReq.GrantPlan(List.of(), List.of(), List.of(9003L));
        BizException error = assertThrows(BizException.class,
            () -> service.prevalidate(TENANT, SUBJECT, ROLE, null, plan));
        assertEquals(cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode
                .BOOTSTRAP_TOMBSTONE_TWIN_READONLY.getCode(), error.getErrorCode());
        org.mockito.Mockito.verifyNoInteractions(permissionGrantDomainService);
    }

    private static RoleResourcePermission tombstone(long id, long operationId) {
        var tombstone = new RoleResourcePermission();
        tombstone.setId(id);
        tombstone.setResourceType(30);
        tombstone.setScopeAll(true);
        tombstone.setOperationPermissionId(operationId);
        tombstone.setGrantSource("BOOTSTRAP_SEED");
        return tombstone;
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
    @DisplayName("种子行落库同事务递增角色授权版本；全部种子已存在的幂等重放零写入零递增")
    void seedGrantsBumpsGrantVersionOnlyWhenRowsAreInserted() {
        when(typeResolutionService.resolveTypeValue(TENANT, "resource_type", "API")).thenReturn(null);
        var seed = existing(901L, null, "AUTHORITY_ROOT");
        when(rolePermissionMapper.selectValidByRoleIds(TENANT, java.util.Set.of(ROLE))).thenReturn(List.of());
        when(rolePermissionMapper.insert(seed)).thenReturn(1);

        service.seedGrants(TENANT, ROLE, List.of(seed));

        InOrder order = inOrder(rolePermissionMapper, roleGrantVersionDomainService);
        order.verify(rolePermissionMapper).insert(seed);
        order.verify(roleGrantVersionDomainService).incrementAll(TENANT, java.util.Set.of(ROLE));

        // 幂等重放：同身份键种子已在 → 不写行、不动版本
        when(rolePermissionMapper.selectValidByRoleIds(TENANT, java.util.Set.of(ROLE))).thenReturn(List.of(seed));
        service.seedGrants(TENANT, ROLE, List.of(seed));

        verify(rolePermissionMapper, times(1)).insert(any());
        verify(rolePermissionMapper, never()).insertBatch(org.mockito.ArgumentMatchers.anyList());
        verify(roleGrantVersionDomainService, times(1)).incrementAll(any(), any());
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
        // 授权行按操作 ID 引用定义：与 stubUpdateRemoveBase 装载的 DATA(4) VIEW 定义（dataView，id 9）一致
        permission.setOperationPermissionId(9L);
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
        return view;
    }

    /** 指定类型+码的操作定义（主键 90，构造缺码或多类型场景用） */
    private static OperationPermission typedOp(Integer resourceType, String code) {
        OperationPermission op = new OperationPermission();
        op.setId(90L);
        op.setResourceType(resourceType);
        op.setCode(code);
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
     *  操作定义读取的类型集合只能来自被更新行（删除项自 T-ACCESS-164 起不参与读取，见
     *  OperationDefinitionReadScope），宽泛的 anySet 桩会让「只读新建项类型」的错误实现漏检 */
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

    private TypeDefinition resourceType(Long id, String code) {
        TypeDefinition td = new TypeDefinition();
        td.setId(id);
        td.setTenantId(TENANT);
        td.setTypeKey("resource_type");
        td.setTypeCode(code);
        return td;
    }

    private void stubSubPermAllowed(String parentTypeCode, List<String> allowedChildren) {
        TypeDefinition parent = resourceType(400L, parentTypeCode);
        when(typeDefinitionDomainService.selectResourceTypesByCodes(TENANT, java.util.Set.of(parentTypeCode)))
            .thenReturn(List.of(parent));
        when(resourceTypeRelationDomainService.findChildTypeCodesByParentTypeIds(TENANT, java.util.Set.of(400L), null))
            .thenReturn(allowedChildren.isEmpty() ? Map.of() : Map.of(400L, allowedChildren));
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
        }

        @Test
        void shouldPrepareNestedChildWithExplicitSubPermWhitelist() {
            stubCreateBase();
            stubDelegationAllowed();
            stubSubPermAllowed("DATA", List.of("DATA"));

            PermissionGrantPlanDomainService.PreparedGrantPlan prepared = service.prevalidate(
                TENANT, SUBJECT, ROLE, null, nestedCreatePlan());

            assertEquals(1, prepared.creates().size());
            assertEquals(1, prepared.creates().get(0).children().size());
            assertEquals(2, prepared.delegationKeys().size());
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
            stubSubPermAllowed("DATA", List.of("DATA"));

            PermissionGrantPlanDomainService.PreparedGrantPlan prepared = service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(new ApplyGrantPlanReq.CreateItem(
                    key("city:shanghai", ScopeMode.INSTANCE, null, false), 5L, List.of())),
                    List.of(), List.of()));

            assertEquals(5L, prepared.creates().get(0).permission().getDependOn());
        }

        @Test
        void shouldPrepareMainPermissionUpdateWithCanGrantChange() {
            // 只含更新的计划：被更新行的类型必须在操作定义读取入参内，否则操作定义反查不到、被 20036 误拒
            //（T-PERM-125 按类型读取的回归锁——桩的入参集合精确匹配 DATA(4)）
            stubUpdateRemoveBase(existing(5L, null, "MANUAL"));
            stubDelegationAllowed();

            PermissionGrantPlanDomainService.PreparedGrantPlan prepared = service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(),
                    List.of(new ApplyGrantPlanReq.UpdateItem(5L, Boolean.TRUE, null, null)), List.of()));

            assertEquals(1, prepared.updates().size());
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
            current.setEnabled(true);
            PermissionCondition changed = new PermissionCondition();
            changed.setId(88L);
            changed.setCode("cond-next");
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
        void shouldPrepareChildRemove() {
            // 只删不改不建：删除项不参与操作定义/类型码/资源读取（T-ACCESS-164），基线桩不适用
            when(rolePermissionMapper.selectValidByRoleId(TENANT, ROLE))
                .thenReturn(List.of(existing(6L, 5L, "MANUAL")));
            when(typeResolutionService.batchResolveTypeValues(TENANT, "resource_type", java.util.Set.of()))
                .thenReturn(Map.of());

            PermissionGrantPlanDomainService.PreparedGrantPlan prepared = service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(), List.of(), List.of(6L)));

            assertEquals(List.of(6L), prepared.removes());
        }

        @Test
        void shouldCascadeSoftDeleteChildrenOnMainPermissionRemove() {
            PermissionGrantPlanDomainService.PreparedGrantPlan prepared =
                new PermissionGrantPlanDomainService.PreparedGrantPlan(TENANT, ROLE, List.of(), List.of(), List.of(5L), java.util.Set.of());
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
            stubApplicabilityBase(List.of(typedOp(4, "EXPORT")));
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
            stubApplicabilityBase(List.of(typedOp(4, "VIEW")));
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
            stubApplicabilityBase(List.of(typedOp(4, "VIEW")));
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
        void shouldReadOperationsOfCreateAndUpdateTypes() {
            // 读取入参 = 新建项的类型 DATA(4) + 被更新行 USER(7)。
            // 只读新建项的类型时，被更新行按操作定义反查不到、被 20036 误拒（T-PERM-125）
            when(rolePermissionMapper.selectValidByRoleId(TENANT, ROLE))
                .thenReturn(List.of(scopeAllRow(5L, 7), scopeAllRow(6L, 5)));
            when(typeResolutionService.batchResolveTypeValues(TENANT, "resource_type", java.util.Set.of("DATA")))
                .thenReturn(Map.of("DATA", 4));
            when(typeResolutionService.batchResolveResourceIds(eq(TENANT), any()))
                .thenReturn(Map.of(new ResourceResolveKey("DATA", "report:sales", "default", null), 101L));
            when(operationPermissionMapper.selectByTenantAndResourceTypes(TENANT, java.util.Set.of(4, 7)))
                .thenReturn(List.of(dataView(), typedOp(7, "VIEW")));
            when(typeResolutionService.batchResolveTypeCodes(TENANT, "resource_type", java.util.Set.of(7)))
                .thenReturn(Map.of(7, "USER"));
            stubDelegationAllowed();

            PermissionGrantPlanDomainService.PreparedGrantPlan prepared = service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(
                    List.of(new ApplyGrantPlanReq.CreateItem(
                        key("report:sales", ScopeMode.INSTANCE, null, false), null, List.of())),
                    List.of(new ApplyGrantPlanReq.UpdateItem(5L, Boolean.TRUE, null, null)), List.of(6L)));

            assertEquals(1, prepared.updates().size());
            verify(operationPermissionMapper).selectByTenantAndResourceTypes(TENANT, java.util.Set.of(4, 7));
        }

        @Test
        void shouldNotReadDefinitionsForRemovedRows() {
            // 只删一行（DATA(4)）：删除项不参与操作定义/类型码/资源读取（T-ACCESS-164 起不再为删除项
            // 装配业务键）——操作定义读取以空集合调用（领域服务对空集合短路、不产生 SQL），资源读取
            // 不被调用；删除不被阻塞
            when(rolePermissionMapper.selectValidByRoleId(TENANT, ROLE))
                .thenReturn(List.of(existing(6L, null, "MANUAL")));

            PermissionGrantPlanDomainService.PreparedGrantPlan prepared = service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(), List.of(), List.of(6L)));

            assertEquals(List.of(6L), prepared.removes());
            verify(operationPermissionMapper).selectByTenantAndResourceTypes(TENANT, java.util.Set.of());
            verify(resourceEntityDomainService, never()).selectValidByIds(any(), anySet());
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
                new PermissionGrantPlanDomainService.PreparedGrantPlan(TENANT, ROLE, List.of(), List.of(), List.of(99L), java.util.Set.of());
            when(rolePermissionMapper.softDeleteBatch(eq(TENANT), eq(List.of(99L)), any()))
                .thenReturn(0);

            BizException exception = assertThrows(BizException.class, () -> service.apply(prepared));

            assertEquals(20036, exception.getErrorCode());
        }

        @Test
        void shouldRejectPlanWhenOperatorCannotDelegate() {
            stubCreateBase();
            stubSubPermAllowed("DATA", List.of("DATA"));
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
            stubSubPermAllowed("DATA", List.of("DATA"));

            service.prevalidate(TENANT, SUBJECT, ROLE, null, nestedCreatePlan());

            verify(operationPermissionMapper, times(1)).selectByTenantAndResourceTypes(TENANT, java.util.Set.of(4));
            verify(permissionGrantDomainService, times(1)).checkCanGrant(eq(TENANT), eq(SUBJECT), any(), eq(null));
        }
    }

    // ========== SUB_PERM 关系表白名单（不按业务域分叉、无通配 *） ==========

    @Nested
    class SubPermWhitelistGrid {

        @Test
        void shouldAllowChildCreateForAllScopeChildWhenWhitelisted() {
            stubCreateBase();
            stubDelegationAllowed();
            stubSubPermAllowed("DATA", List.of("DATA"));

            PermissionGrantPlanDomainService.PreparedGrantPlan prepared = service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(new ApplyGrantPlanReq.CreateItem(
                    key("report:sales", ScopeMode.INSTANCE, null, false), null,
                    List.of(key(null, ScopeMode.ALL, null, false)))),
                    List.of(), List.of()));

            assertEquals(1, prepared.creates().get(0).children().size());
        }

        @Test
        void shouldAllowChildCreateForInstanceChildWhenWhitelisted() {
            stubCreateBase();
            stubDelegationAllowed();
            stubSubPermAllowed("DATA", List.of("DATA"));

            PermissionGrantPlanDomainService.PreparedGrantPlan prepared = service.prevalidate(
                TENANT, SUBJECT, ROLE, null, nestedCreatePlan());

            assertEquals(1, prepared.creates().get(0).children().size());
        }

        @Test
        void shouldFailClosedWhenSubPermRelationsAreMissing() {
            stubCreateBase();
            stubSubPermAllowed("DATA", List.of());

            BizException exception = assertThrows(BizException.class, () ->
                service.prevalidate(TENANT, SUBJECT, ROLE, null, nestedCreatePlan()));

            assertEquals(20011, exception.getErrorCode());
        }
    }

    // ========== SubPermissionPolicy 判定（T-ACCESS-169：resource_type_relation 读写同源，取消通配 *） ==========

    @Nested
    class SubPermissionPolicyResolution {

        @Test
        void shouldReturnParentNotConfiguredWhenNoRelationsExist() {
            when(typeDefinitionDomainService.selectResourceTypesByCodes(TENANT, java.util.Set.of("MENU")))
                .thenReturn(List.of(resourceType(10L, "MENU")));
            when(resourceTypeRelationDomainService.findChildTypeCodesByParentTypeIds(TENANT, java.util.Set.of(10L), null))
                .thenReturn(Map.of());

            var policy = service.resolveSubPermissionPolicy(TENANT, "MENU");
            assertEquals(PermissionGrantPlanDomainService.SubPermissionPolicy.Mode.ALLOW_NONE, policy.mode());
            assertEquals("PARENT_NOT_CONFIGURED", policy.reason());
            assertFalse(policy.allows("BUTTON"));
        }

        @Test
        void shouldReturnAllowListMergedFromRelationsAndMatchCaseInsensitively() {
            when(typeDefinitionDomainService.selectResourceTypesByCodes(TENANT, java.util.Set.of("MENU")))
                .thenReturn(List.of(resourceType(10L, "MENU")));
            when(resourceTypeRelationDomainService.findChildTypeCodesByParentTypeIds(TENANT, java.util.Set.of(10L), null))
                .thenReturn(Map.of(10L, List.of("BUTTON", "DATA")));

            var policy = service.resolveSubPermissionPolicy(TENANT, "menu");
            assertEquals(PermissionGrantPlanDomainService.SubPermissionPolicy.Mode.ALLOW_LIST, policy.mode());
            assertNull(policy.reason());
            assertEquals(List.of("BUTTON", "DATA"), policy.allowedTypeCodes());
            assertTrue(policy.allows("button"));
            assertFalse(policy.allows("API"));
        }

        @Test
        void shouldThrow20007ForUnknownParentType() {
            when(typeDefinitionDomainService.selectResourceTypesByCodes(TENANT, java.util.Set.of("MENU")))
                .thenReturn(List.of());

            BizException exception = assertThrows(BizException.class,
                () -> service.resolveSubPermissionPolicy(TENANT, "MENU"));

            assertEquals(20007, exception.getErrorCode());
        }
    }

    /** T-ACCESS-175 内联条件随授权行存储：表达式在预检期编译/规范化/哈希后写进行，预览与保存同源。 */
    @Nested
    class InlineConditionOnGrantRow {

        private static final ApplyGrantPlanReq.InlineConditionDef DEF =
            new ApplyGrantPlanReq.InlineConditionDef("request.hour >= 9 && request.hour <= 18");

        /** 编译桩：原文 → 规范化文本 + 其 SHA-256 + 可下发位（共享运行时自身由 perm-common 单测锁定）。 */
        private void stubCompile(String raw, String normalized, boolean gatewayEvaluable) {
            when(conditionDomainService.compileExpression(raw)).thenReturn(new CompiledCelCondition(
                normalized, sha256(normalized), gatewayEvaluable, java.util.Set.of("request.hour")));
        }

        private static String sha256(String text) {
            try {
                return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            } catch (java.security.NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }

        private static RoleResourcePermission inlineRow() {
            RoleResourcePermission row = existing(5L, null, "MANUAL");
            row.setInlineCondition("request.hour >= 9 && request.hour <= 18");
            row.setInlineConditionHash("a".repeat(64));
            row.setInlineGatewayEvaluable(true);
            return row;
        }

        private static PermissionCondition publicCondition(String code, long id) {
            PermissionCondition condition = new PermissionCondition();
            condition.setId(id);
            condition.setTenantId(TENANT);
            condition.setCode(code);
            condition.setEnabled(true);
            return condition;
        }

        @Test
        void shouldBindCompiledInlineExpressionOnCreatedRow() {
            // 内联表达式不是条件行：授权行自己携带规范化表达式 + 哈希 + 可下发位，不引用 condition_id
            stubCreateBase();
            stubDelegationAllowed();
            stubCompile(DEF.expression(), DEF.expression(), true);

            var prepared = service.prevalidate(TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(new ApplyGrantPlanReq.CreateItem(
                    new ApplyGrantPlanReq.GrantRecordKey("DATA", "report:sales", "default",
                        "VIEW", ScopeMode.INSTANCE, null, DEF, null), null, List.of())),
                    List.of(), List.of()));

            RoleResourcePermission created = prepared.creates().get(0).permission();
            assertNull(created.getConditionId());
            assertEquals(DEF.expression(), created.getInlineCondition());
            assertEquals(sha256(DEF.expression()), created.getInlineConditionHash());
            assertTrue(created.getInlineGatewayEvaluable());
            verify(conditionDomainService).compileExpression(DEF.expression());
        }

        @Test
        void shouldPersistNormalizedExpressionInsteadOfRawText() {
            // 落库/参与哈希的是规范化文本（去多余空白、统一字面量形态），不是请求原文
            stubCreateBase();
            stubDelegationAllowed();
            String raw = "cidrMatch( request.ip , ['10.0.0.0/8'] )";
            String normalized = "cidrMatch(request.ip, [\"10.0.0.0/8\"])";
            stubCompile(raw, normalized, true);

            var prepared = service.prevalidate(TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(new ApplyGrantPlanReq.CreateItem(
                    new ApplyGrantPlanReq.GrantRecordKey("DATA", "report:sales", "default",
                        "VIEW", ScopeMode.INSTANCE, null, new ApplyGrantPlanReq.InlineConditionDef(raw), null),
                    null, List.of())),
                    List.of(), List.of()));

            RoleResourcePermission created = prepared.creates().get(0).permission();
            assertEquals(normalized, created.getInlineCondition());
            assertEquals(sha256(normalized), created.getInlineConditionHash());
        }

        @Test
        void shouldRejectInvalidInlineExpressionOnCreate() {
            // 无效表达式在校验前移阶段拒绝（20031），不写任何授权行
            stubCreateBase();
            when(conditionDomainService.compileExpression("request.hour =="))
                .thenThrow(new BizException(20031, "条件表达式无效"));

            BizException exception = assertThrows(BizException.class, () -> service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(new ApplyGrantPlanReq.CreateItem(
                    new ApplyGrantPlanReq.GrantRecordKey("DATA", "report:sales", "default",
                        "VIEW", ScopeMode.INSTANCE, null,
                        new ApplyGrantPlanReq.InlineConditionDef("request.hour =="), null), null, List.of())),
                    List.of(), List.of())));

            assertEquals(20031, exception.getErrorCode());
            verify(rolePermissionMapper, never()).insert(any());
        }

        @Test
        void shouldRejectInvalidInlineExpressionOnUpdate() {
            stubUpdateRemoveBase(inlineRow());
            when(conditionDomainService.compileExpression("subject.nope == 1"))
                .thenThrow(new BizException(20031, "条件表达式无效"));

            BizException exception = assertThrows(BizException.class, () -> service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(),
                    List.of(new ApplyGrantPlanReq.UpdateItem(5L, null, null,
                        new ApplyGrantPlanReq.InlineConditionDef("subject.nope == 1"))), List.of())));

            assertEquals(20031, exception.getErrorCode());
        }

        @Test
        void shouldRejectWhenConditionCodeAndInlineTogether() {
            // 二选一互斥：conditionCode（引用轨）与 inlineCondition（内联轨）同现拒绝（早于类型解析与编译）
            assertThrows(BizException.class, () -> service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(new ApplyGrantPlanReq.CreateItem(
                    new ApplyGrantPlanReq.GrantRecordKey("DATA", "report:sales", "default",
                        "VIEW", ScopeMode.INSTANCE, "work-time", DEF, null), null, List.of())),
                    List.of(), List.of())));
            verify(conditionDomainService, never()).compileExpression(any());
        }

        @Test
        void shouldRejectUpdateWhenConditionCodeAndInlineTogether() {
            // update 轨同款互斥：conditionCode 非空 + inlineCondition 同传拒绝（旧实现静默落内联丢弃引用）
            stubUpdateRemoveBase(existing(5L, null, "MANUAL"));
            when(conditionDomainService.selectValidConditionsByCodes(eq(TENANT), anySet()))
                .thenReturn(List.of(publicCondition("work-time", 31L)));

            assertThrows(BizException.class, () -> service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(),
                    List.of(new ApplyGrantPlanReq.UpdateItem(5L, null, "work-time", DEF)), List.of())));
            verify(conditionDomainService, never()).compileExpression(any());
        }

        @Test
        void shouldRejectChildKeyWithInlineCondition() {
            // 20043 同口径覆盖内联：子权限不承载任何形态的条件绑定（早于类型解析）
            when(rolePermissionMapper.selectValidByRoleId(TENANT, ROLE))
                .thenReturn(List.of(existing(5L, null, "MANUAL")));

            BizException exception = assertThrows(BizException.class, () -> service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(new ApplyGrantPlanReq.CreateItem(
                    new ApplyGrantPlanReq.GrantRecordKey("DATA", "report:sales", "default",
                        "VIEW", ScopeMode.INSTANCE, null, DEF, null), 5L, List.of())),
                    List.of(), List.of())));

            assertEquals(20043, exception.getErrorCode());
        }

        @Test
        void shouldEditInlineExpressionOnTheSameRow() {
            // 就地改表达式：行上规范化文本/哈希/可下发位整体替换，没有条件行的新建或回收
            stubUpdateRemoveBase(inlineRow());
            stubDelegationAllowed();
            String next = "subject.typeCode == 'VIP'";
            stubCompile(next, next, false);

            var prepared = service.prevalidate(TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(),
                    List.of(new ApplyGrantPlanReq.UpdateItem(5L, null, null,
                        new ApplyGrantPlanReq.InlineConditionDef(next))), List.of()));

            RoleResourcePermission updated = prepared.updates().get(0);
            assertNull(updated.getConditionId());
            assertEquals(next, updated.getInlineCondition());
            assertEquals(sha256(next), updated.getInlineConditionHash());
            assertFalse(updated.getInlineGatewayEvaluable());
        }

        @Test
        void shouldReleasePublicBindingWhenReboundToInline() {
            // 公共条件 → 内联：condition_id 置空，内联三列写入（二选一互斥由服务端保证，不依赖客户端）
            RoleResourcePermission row = existing(5L, null, "MANUAL");
            row.setConditionId(77L);
            stubUpdateRemoveBase(row);
            stubDelegationAllowed();
            stubCompile(DEF.expression(), DEF.expression(), true);

            var prepared = service.prevalidate(TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(),
                    List.of(new ApplyGrantPlanReq.UpdateItem(5L, null, "", DEF)), List.of()));

            RoleResourcePermission updated = prepared.updates().get(0);
            assertNull(updated.getConditionId());
            assertEquals(DEF.expression(), updated.getInlineCondition());
            // 装载行保持改前快照（预览的 before 视图不被计划构建污染）
            assertEquals(77L, row.getConditionId());
            assertNull(row.getInlineCondition());
        }

        @Test
        void shouldReleaseInlineColumnsWhenReboundToPublicCondition() {
            // 内联 → 公共条件：内联三列同步置空（三列同步 CHECK），只留 condition_id
            stubUpdateRemoveBase(inlineRow());
            stubDelegationAllowed();
            when(conditionDomainService.selectValidConditionsByCodes(eq(TENANT), anySet()))
                .thenReturn(List.of(publicCondition("work-time", 31L)));

            var prepared = service.prevalidate(TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(),
                    List.of(new ApplyGrantPlanReq.UpdateItem(5L, null, "work-time", null)), List.of()));

            RoleResourcePermission updated = prepared.updates().get(0);
            assertEquals(31L, updated.getConditionId());
            assertNull(updated.getInlineCondition());
            assertNull(updated.getInlineConditionHash());
            assertNull(updated.getInlineGatewayEvaluable());
        }

        @Test
        void shouldClearInlineColumnsWhenConditionCodeIsExplicitEmpty() {
            // 精确空串 = 清除条件：内联三列一起清，不残留哈希或可下发位
            stubUpdateRemoveBase(inlineRow());
            stubDelegationAllowed();

            var prepared = service.prevalidate(TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(),
                    List.of(new ApplyGrantPlanReq.UpdateItem(5L, null, "", null)), List.of()));

            RoleResourcePermission updated = prepared.updates().get(0);
            assertNull(updated.getConditionId());
            assertNull(updated.getInlineCondition());
            assertNull(updated.getInlineConditionHash());
            assertNull(updated.getInlineGatewayEvaluable());
        }

        @Test
        void shouldKeepInlineColumnsWhenOnlyCanGrantChanges() {
            // 只改 canGrant：条件绑定（含内联三列）原样保留
            stubUpdateRemoveBase(inlineRow());
            stubDelegationAllowed();

            var prepared = service.prevalidate(TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(),
                    List.of(new ApplyGrantPlanReq.UpdateItem(5L, Boolean.TRUE, null, null)), List.of()));

            RoleResourcePermission updated = prepared.updates().get(0);
            assertEquals(Boolean.TRUE, updated.getCanGrant());
            assertEquals("request.hour >= 9 && request.hour <= 18", updated.getInlineCondition());
            assertEquals("a".repeat(64), updated.getInlineConditionHash());
            assertEquals(Boolean.TRUE, updated.getInlineGatewayEvaluable());
        }

        @Test
        void shouldRejectInlineConditionWithCanGrantTrue() {
            // 20041 最终态口径覆盖内联：带内联条件的主权限不可转授（create 与 update 同拒）；
            // 属性校验先于委托校验，不读转授判定
            doCallRealMethod().when(permissionGrantDomainService).validateGrantAttributes(any());
            stubCreateBase();
            stubCompile(DEF.expression(), DEF.expression(), true);

            BizException createError = assertThrows(BizException.class, () -> service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(new ApplyGrantPlanReq.CreateItem(
                    new ApplyGrantPlanReq.GrantRecordKey("DATA", "report:sales", "default",
                        "VIEW", ScopeMode.INSTANCE, null, DEF, true), null, List.of())),
                    List.of(), List.of())));
            assertEquals(20041, createError.getErrorCode());

            RoleResourcePermission row = inlineRow();
            when(rolePermissionMapper.selectValidByRoleId(TENANT, ROLE)).thenReturn(List.of(row));
            BizException updateError = assertThrows(BizException.class, () -> service.prevalidate(
                TENANT, SUBJECT, ROLE, null,
                new ApplyGrantPlanReq.GrantPlan(List.of(),
                    List.of(new ApplyGrantPlanReq.UpdateItem(5L, Boolean.TRUE, null, DEF)), List.of())));
            assertEquals(20041, updateError.getErrorCode());
        }

        @Test
        void applyMustWriteInlineColumnsOfUpdatedRow() {
            // 保存：内联三列随 update 的可变属性一起落库（只写 condition_id 会让内联条件在保存后丢失）
            RoleResourcePermission updated = inlineRow();
            var prepared = new PermissionGrantPlanDomainService.PreparedGrantPlan(
                TENANT, ROLE, List.of(), List.of(updated), List.of(), java.util.Set.of());
            when(rolePermissionMapper.updateGrantAttributes(TENANT, ROLE, 5L, false, null,
                "request.hour >= 9 && request.hour <= 18", "a".repeat(64), true, updated.getUpdatedAt()))
                .thenReturn(1);

            service.apply(prepared);

            verify(rolePermissionMapper).updateGrantAttributes(TENANT, ROLE, 5L, false, null,
                "request.hour >= 9 && request.hour <= 18", "a".repeat(64), true, updated.getUpdatedAt());
            verifyNoInteractions(conditionDomainService);
        }
    }
}
