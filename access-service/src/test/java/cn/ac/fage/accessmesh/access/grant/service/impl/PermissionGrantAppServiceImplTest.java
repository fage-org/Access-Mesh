package cn.ac.fage.accessmesh.access.grant.service.impl;

import cn.ac.fage.accessmesh.access.engine.constant.OperationCode;
import cn.ac.fage.accessmesh.access.grant.dto.req.ApplyGrantPlanReq;
import cn.ac.fage.accessmesh.access.grant.dto.req.RolePermissionListReq;
import cn.ac.fage.accessmesh.access.grant.dto.req.SubPermAllowedTypesReq;
import cn.ac.fage.accessmesh.perm.common.dto.resp.RolePermissionItemsResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.RolePermissionItemResp;
import cn.ac.fage.accessmesh.access.grant.dto.resp.SubPermAllowedTypesResp;
import cn.ac.fage.accessmesh.access.type.entity.OperationPermission;
import cn.ac.fage.accessmesh.access.grant.entity.RoleResourcePermission;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.type.enums.ResourceTypeCode;
import cn.ac.fage.accessmesh.access.type.service.domain.OperationPermissionDomainService;
import cn.ac.fage.accessmesh.access.grant.mapper.RoleResourcePermissionMapper;
import cn.ac.fage.accessmesh.access.grant.service.PermissionGrantAppService;
import cn.ac.fage.accessmesh.access.grant.service.domain.PermissionGrantDomainService;
import cn.ac.fage.accessmesh.access.grant.service.domain.PermissionGrantPlanDomainService;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService;
import cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConditionDomainService;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceEntityDomainService;
import cn.ac.fage.accessmesh.access.engine.query.QueryGate;
import cn.ac.fage.accessmesh.access.infrastructure.util.OperatorContext;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * T-PERM-034 AppService 层收口用例：sub-perm-allowed-types 门禁与策略映射（契约 §11.5——
 * 角色定位失败 20001、无 ROLE:VIEW 抛 SecurityException、策略结果直接序列化）。
 */
@ExtendWith(MockitoExtension.class)
class PermissionGrantAppServiceImplTest {

    private static final Long TENANT = 1L;
    private static final Long OPERATOR = 10L;
    private static final Long ROLE_ID = 20L;

    @Mock private OperationPermissionDomainService operationPermissionMapper;
    @Mock private RoleResourcePermissionMapper rolePermMapper;
    @Mock private PermissionGrantPlanDomainService permissionGrantPlanDomainService;
    @Mock private TypeResolutionService typeResolutionService;
    @Mock private QueryGate engine;
    @Mock private SubjectDomainService subjectDomainService;
    @Mock private ResourceEntityDomainService resourceEntityDomainService;
    @Mock private PermissionConditionDomainService conditionDomainService;
    @Mock private cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport treeWriteLockSupport;
    @Mock private cn.ac.fage.accessmesh.access.grant.service.domain.AutoGrantMaterializationDomainService autoGrantMaterializationDomainService;
    @Mock private cn.ac.fage.accessmesh.access.grant.service.domain.AutoGrantInsightDomainService autoGrantInsightDomainService;
    @Mock private cn.ac.fage.accessmesh.access.resource.service.domain.ResourceAssociationDomainService associations;
    @Mock private cn.ac.fage.accessmesh.access.grant.service.domain.RoleGrantVersionDomainService roleGrantVersionDomainService;

    private PermissionGrantAppService service;

    @BeforeEach
    void setUp() {
        service = new PermissionGrantAppServiceImpl(
            operationPermissionMapper,
            rolePermMapper, conditionDomainService, permissionGrantPlanDomainService,
            typeResolutionService, engine,
            subjectDomainService, resourceEntityDomainService,
            treeWriteLockSupport, autoGrantMaterializationDomainService, autoGrantInsightDomainService,
            associations, roleGrantVersionDomainService);
    }

    private SubPermAllowedTypesReq subPermReq() {
        return new SubPermAllowedTypesReq(null, "BASIC_ROLE", "role_report_editor", "MENU");
    }

    // ========== sub-perm-allowed-types（契约 §11.5） ==========

    @Test
    void shouldRejectSubPermQueryWhenRoleMissing() {
        when(typeResolutionService.resolveRoleId(TENANT, "BASIC_ROLE", "role_report_editor", null))
            .thenReturn(null);

        cn.ac.fage.accessmesh.common.exception.BizException exception = assertThrows(
            cn.ac.fage.accessmesh.common.exception.BizException.class,
            () -> service.subPermAllowedTypes(TENANT, subPermReq()));

        assertEquals(AccessErrorCode.ROLE_NOT_FOUND.getCode(), exception.getErrorCode());
    }

    @Test
    void shouldRejectSubPermQueryWithoutRoleView() {
        when(typeResolutionService.resolveRoleId(TENANT, "BASIC_ROLE", "role_report_editor", null))
            .thenReturn(ROLE_ID);

        try (MockedStatic<OperatorContext> opCtx = mockStatic(OperatorContext.class)) {
            opCtx.when(OperatorContext::getOperatorId).thenReturn(OPERATOR);
            when(engine.hasPermissionByCode(TENANT, OPERATOR, ResourceTypeCode.ROLE,
                String.valueOf(ROLE_ID), OperationCode.VIEW)).thenReturn(false);

            // 无 VIEW 抛 SecurityException（不采用空结果掩盖鉴权失败，区别于 list）
            assertThrows(SecurityException.class, () -> service.subPermAllowedTypes(TENANT, subPermReq()));
        }
    }

    @Test
    void shouldSerializePolicyResultDirectly() {
        when(associations.candidateTypes(TENANT, "MENU", null)).thenReturn(
            new cn.ac.fage.accessmesh.access.resource.service.domain.ResourceAssociationDomainService.TypeCandidates(Set.of("BUTTON", "DATA"), Set.of()));
        when(typeResolutionService.resolveRoleId(TENANT, "BASIC_ROLE", "role_report_editor", null))
            .thenReturn(ROLE_ID);
        when(permissionGrantPlanDomainService.resolveSubPermissionPolicy(TENANT, "MENU"))
            .thenReturn(new PermissionGrantPlanDomainService.SubPermissionPolicy(
                PermissionGrantPlanDomainService.SubPermissionPolicy.Mode.ALLOW_LIST,
                null, List.of("BUTTON", "DATA")));

        try (MockedStatic<OperatorContext> opCtx = mockStatic(OperatorContext.class)) {
            opCtx.when(OperatorContext::getOperatorId).thenReturn(OPERATOR);
            when(engine.hasPermissionByCode(TENANT, OPERATOR, ResourceTypeCode.ROLE,
                String.valueOf(ROLE_ID), OperationCode.VIEW)).thenReturn(true);

            SubPermAllowedTypesResp resp = service.subPermAllowedTypes(TENANT, subPermReq());

            assertEquals("MENU", resp.parentResourceTypeCode());
            assertEquals("ALLOW_LIST", resp.mode());
            assertEquals(List.of("BUTTON", "DATA"), resp.allowedChildResourceTypeCodes());
        }
    }

    @Test
    void shouldExposeReasonForAllowNone() {
        when(typeResolutionService.resolveRoleId(TENANT, "BASIC_ROLE", "role_report_editor", null))
            .thenReturn(ROLE_ID);
        when(permissionGrantPlanDomainService.resolveSubPermissionPolicy(TENANT, "MENU"))
            .thenReturn(new PermissionGrantPlanDomainService.SubPermissionPolicy(
                PermissionGrantPlanDomainService.SubPermissionPolicy.Mode.ALLOW_NONE,
                "PARENT_NOT_CONFIGURED", List.of()));

        try (MockedStatic<OperatorContext> opCtx = mockStatic(OperatorContext.class)) {
            opCtx.when(OperatorContext::getOperatorId).thenReturn(OPERATOR);
            when(engine.hasPermissionByCode(TENANT, OPERATOR, ResourceTypeCode.ROLE,
                String.valueOf(ROLE_ID), OperationCode.VIEW)).thenReturn(true);

            SubPermAllowedTypesResp resp = service.subPermAllowedTypes(TENANT, subPermReq());

            assertEquals("ALLOW_NONE", resp.mode());
            assertEquals("PARENT_NOT_CONFIGURED", resp.reason());
            assertEquals(List.of(), resp.allowedChildResourceTypeCodes());
        }
    }

    @Test
    void shouldRevalidateRoleInsideTreeLockBeforeWriting() {
        // 并发 deleteRoles 已在 RESOURCE_ENTITY 锁内回收全部授权并提交——锁内新鲜读取返回 null
        when(typeResolutionService.resolveRoleId(TENANT, "BASIC_ROLE", "role_editor", "example"))
            .thenReturn(ROLE_ID);
        when(subjectDomainService.selectValidRoleById(TENANT, ROLE_ID)).thenReturn(null);

        ApplyGrantPlanReq req = new ApplyGrantPlanReq("example", "BASIC_ROLE", "role_editor", 0L,
            new ApplyGrantPlanReq.GrantPlan(List.of(), List.of(), List.of(5L)));

        try (MockedStatic<OperatorContext> opCtx = mockStatic(OperatorContext.class)) {
            opCtx.when(OperatorContext::getOperatorId).thenReturn(OPERATOR);
            when(engine.hasPermissionByCode(TENANT, OPERATOR, ResourceTypeCode.ROLE,
                String.valueOf(ROLE_ID), OperationCode.MANAGE)).thenReturn(true);

            assertThatThrownBy(() -> service.applyGrantPlan(TENANT, req))
                .isInstanceOf(cn.ac.fage.accessmesh.common.exception.BizException.class)
                .extracting("errorCode").isEqualTo(AccessErrorCode.ROLE_NOT_FOUND.getCode());
        }

        // 写入守卫读取必须在 RESOURCE_ENTITY 锁内：锁外旧读会让「校验通过→角色删除提交→
        // 继续写入」交错留下指向已删角色的有效 MANUAL 行（守卫查询与写同锁）
        InOrder order = inOrder(treeWriteLockSupport, subjectDomainService);
        order.verify(treeWriteLockSupport).lockTreeWrites(TENANT,
            cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        order.verify(subjectDomainService).selectValidRoleById(TENANT, ROLE_ID);
        verify(permissionGrantPlanDomainService, never())
            .prevalidate(any(), any(), any(), any(), any());
    }

    // ========== 授权版本乐观并发控制（T-ACCESS-171，契约 §11.4） ==========

    private static ApplyGrantPlanReq grantPlanReq(long expectedGrantVersion) {
        return new ApplyGrantPlanReq(null, "BASIC_ROLE", "role_editor", expectedGrantVersion,
            new ApplyGrantPlanReq.GrantPlan(List.of(), List.of(), List.of(5L)));
    }

    private static cn.ac.fage.accessmesh.access.role.entity.AbstractRole enabledRole() {
        cn.ac.fage.accessmesh.access.role.entity.AbstractRole role = new cn.ac.fage.accessmesh.access.role.entity.AbstractRole();
        role.setId(ROLE_ID);
        role.setStatus(1);
        return role;
    }

    @Test
    void shouldRejectStaleGrantVersionBeforeTouchingAnyGrant() {
        when(typeResolutionService.resolveRoleId(TENANT, "BASIC_ROLE", "role_editor", null)).thenReturn(ROLE_ID);
        when(subjectDomainService.selectValidRoleById(TENANT, ROLE_ID)).thenReturn(enabledRole());
        org.mockito.Mockito.doThrow(
                new cn.ac.fage.accessmesh.common.exception.BizException(
                    AccessErrorCode.GRANT_VERSION_CONFLICT.getCode(), "stale"))
            .when(roleGrantVersionDomainService).incrementIfCurrent(TENANT, ROLE_ID, 4L);

        try (MockedStatic<OperatorContext> opCtx = mockStatic(OperatorContext.class)) {
            opCtx.when(OperatorContext::getOperatorId).thenReturn(OPERATOR);
            when(engine.hasPermissionByCode(TENANT, OPERATOR, ResourceTypeCode.ROLE,
                String.valueOf(ROLE_ID), OperationCode.MANAGE)).thenReturn(true);

            cn.ac.fage.accessmesh.common.exception.BizException exception = assertThrows(
                cn.ac.fage.accessmesh.common.exception.BizException.class,
                () -> service.applyGrantPlan(TENANT, grantPlanReq(4L)));

            assertEquals(AccessErrorCode.GRANT_VERSION_CONFLICT.getCode(), exception.getErrorCode());
        }

        // 版本冲突先于一切校验与写入：陈旧授权页不得落任何授权行，也不触发自动授权重算
        verify(permissionGrantPlanDomainService, never()).prevalidate(any(), any(), any(), any(), any());
        verify(permissionGrantPlanDomainService, never()).apply(any());
        verifyNoInteractions(autoGrantMaterializationDomainService, rolePermMapper);
    }

    @Test
    void shouldConditionallyIncrementVersionInsideLockAfterRoleRecheck() {
        ApplyGrantPlanReq.GrantPlan plan = grantPlanReq(2L).plan();
        when(typeResolutionService.resolveRoleId(TENANT, "BASIC_ROLE", "role_editor", null)).thenReturn(ROLE_ID);
        when(subjectDomainService.selectValidRoleById(TENANT, ROLE_ID)).thenReturn(enabledRole());
        when(permissionGrantPlanDomainService.prevalidate(TENANT, OPERATOR, ROLE_ID, null, plan))
            .thenReturn(new PermissionGrantPlanDomainService.PreparedGrantPlan(
                TENANT, ROLE_ID, List.of(), List.of(), List.of(), Set.of(), Set.of()));
        when(roleGrantVersionDomainService.currentVersion(TENANT, ROLE_ID)).thenReturn(3L);

        try (MockedStatic<OperatorContext> opCtx = mockStatic(OperatorContext.class)) {
            opCtx.when(OperatorContext::getOperatorId).thenReturn(OPERATOR);
            when(engine.hasPermissionByCode(TENANT, OPERATOR, ResourceTypeCode.ROLE,
                String.valueOf(ROLE_ID), OperationCode.MANAGE)).thenReturn(true);

            RolePermissionItemsResp resp = service.applyGrantPlan(TENANT, grantPlanReq(2L));

            // 响应版本 = 写入后的当前版本，授权页以它作为下一次提交的期望版本
            assertEquals(List.of(), resp.items());
            assertEquals(3L, resp.grantVersion());
        }

        // 条件递增必须在 RESOURCE_ENTITY 锁内、角色有效性复核之后：锁外递增与并发保存交错时
        // 两个请求可同时通过版本比对（旧实现无版本校验，并发提交静默覆写）
        InOrder order = inOrder(treeWriteLockSupport, subjectDomainService, roleGrantVersionDomainService,
            permissionGrantPlanDomainService);
        order.verify(treeWriteLockSupport).lockTreeWrites(TENANT,
            cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        order.verify(subjectDomainService).selectValidRoleById(TENANT, ROLE_ID);
        order.verify(roleGrantVersionDomainService).incrementIfCurrent(TENANT, ROLE_ID, 2L);
        order.verify(permissionGrantPlanDomainService).prevalidate(TENANT, OPERATOR, ROLE_ID, null, plan);
        order.verify(roleGrantVersionDomainService).currentVersion(TENANT, ROLE_ID);
    }

    // ========== role-resource-permission/list 类型过滤（T-PERM-040，SQL 层下沉） ==========

    private static RoleResourcePermission perm(long id, Integer resourceType, Long dependOn, long operationId) {
        RoleResourcePermission p = new RoleResourcePermission();
        p.setId(id);
        p.setTenantId(TENANT);
        p.setAbstractRoleId(ROLE_ID);
        p.setResourceType(resourceType);
        p.setOperationPermissionId(operationId);
        p.setScopeAll(true);
        p.setDependOn(dependOn);
        p.setGrantSource("MANUAL");
        p.setCanGrant(false);
        p.setDeleteFlag(0L);
        return p;
    }

    /** 操作定义以主键为身份：id 即授权行 operation_permission_id 引用的值。 */
    private static OperationPermission op(long id, Integer resourceType, String code) {
        OperationPermission op = new OperationPermission();
        op.setId(id);
        op.setTenantId(TENANT);
        op.setResourceType(resourceType);
        op.setCode(code);
        return op;
    }

    private void stubListViewGranted() {
        when(typeResolutionService.resolveRoleId(TENANT, "BASIC_ROLE", "role_editor", null))
            .thenReturn(ROLE_ID);
    }

    @Test
    void shouldFilterMainsByTypeWithCrossTypeChildrenHangingUnderParents() {
        // ORG(7) 主权限 + 跨类型 BUTTON(9) 子权限按 depend_on 挂父返回（不按子记录自身类型过滤）
        stubListViewGranted();
        when(typeResolutionService.resolveTypeValue(TENANT, "resource_type", "ORG")).thenReturn(7);
        when(rolePermMapper.selectValidMainByRoleIdAndResourceType(TENANT, ROLE_ID, 7))
            .thenReturn(List.of(perm(1L, 7, null, 2L)));
        when(rolePermMapper.selectValidByRoleIdAndDependIds(eq(TENANT), eq(ROLE_ID), eq(java.util.Set.of(1L))))
            .thenReturn(List.of(perm(2L, 9, 1L, 4L)));
        when(typeResolutionService.batchResolveTypeCodes(eq(TENANT), eq("resource_type"), anySet()))
            .thenReturn(java.util.Map.of(7, "ORG", 9, "BUTTON"));
        // 操作定义按授权行引用的操作 ID 读取（主权限 ORG(7):VIEW=2 + 跨类型子权限 BUTTON(9):EDIT=4）
        when(operationPermissionMapper.selectValidByIds(TENANT, Set.of(2L, 4L)))
            .thenReturn(List.of(op(2L, 7, "VIEW"), op(4L, 9, "EDIT")));

        try (MockedStatic<OperatorContext> opCtx = mockStatic(OperatorContext.class)) {
            opCtx.when(OperatorContext::getOperatorId).thenReturn(OPERATOR);
            when(engine.hasPermissionByCode(TENANT, OPERATOR, ResourceTypeCode.ROLE,
                String.valueOf(ROLE_ID), OperationCode.VIEW)).thenReturn(true);

            RolePermissionItemsResp resp = service.listPermissions(TENANT,
                new RolePermissionListReq(null, "BASIC_ROLE", "role_editor", "ORG", null));
            List<RolePermissionItemResp> items = resp.items();

            assertEquals(2, items.size());
            assertEquals("ORG", items.get(0).resourceTypeCode());
            assertNull(items.get(0).dependOn());
            assertEquals(1L, items.get(0).childCount());
            assertEquals("BUTTON", items.get(1).resourceTypeCode());
            assertEquals(Long.valueOf(1L), items.get(1).dependOn());
            // 子权限行 childCount 恒 0（父必须顶层，无孙代）
            assertEquals(0L, items.get(1).childCount());
            verify(rolePermMapper).selectValidMainByRoleIdAndResourceType(TENANT, ROLE_ID, 7);
            verify(rolePermMapper, never()).selectValidByRoleId(TENANT, ROLE_ID);
        }
    }

    @Test
    void shouldReturnEmptyForUnknownResourceTypeWithoutQueryingPermissions() {
        stubListViewGranted();
        when(typeResolutionService.resolveTypeValue(TENANT, "resource_type", "TYPO")).thenReturn(null);

        try (MockedStatic<OperatorContext> opCtx = mockStatic(OperatorContext.class)) {
            opCtx.when(OperatorContext::getOperatorId).thenReturn(OPERATOR);
            when(engine.hasPermissionByCode(TENANT, OPERATOR, ResourceTypeCode.ROLE,
                String.valueOf(ROLE_ID), OperationCode.VIEW)).thenReturn(true);

            RolePermissionItemsResp resp = service.listPermissions(TENANT,
                new RolePermissionListReq(null, "BASIC_ROLE", "role_editor", "TYPO", null));
            List<RolePermissionItemResp> items = resp.items();

            assertEquals(List.of(), items);
            verifyNoInteractions(rolePermMapper);
        }
    }

    @Test
    void shouldReturnOnlyMainsWhenIncludeChildrenFalseButStillCountChildren() {
        // includeChildren=false：子权限不进列表，childCount 仍为真实直接子数（计数源含子权限）
        stubListViewGranted();
        when(typeResolutionService.resolveTypeValue(TENANT, "resource_type", "ORG")).thenReturn(7);
        when(rolePermMapper.selectValidMainByRoleIdAndResourceType(TENANT, ROLE_ID, 7))
            .thenReturn(List.of(perm(1L, 7, null, 2L)));
        when(rolePermMapper.selectValidByRoleIdAndDependIds(eq(TENANT), eq(ROLE_ID), eq(java.util.Set.of(1L))))
            .thenReturn(List.of(perm(2L, 9, 1L, 4L), perm(3L, 9, 1L, 8L)));
        when(typeResolutionService.batchResolveTypeCodes(eq(TENANT), eq("resource_type"), anySet()))
            .thenReturn(java.util.Map.of(7, "ORG"));
        // includeChildren=false：响应只含主权限，操作定义只读主权限引用的操作 ID（子权限的操作不装载）
        when(operationPermissionMapper.selectValidByIds(TENANT, Set.of(2L)))
            .thenReturn(List.of(op(2L, 7, "VIEW")));

        try (MockedStatic<OperatorContext> opCtx = mockStatic(OperatorContext.class)) {
            opCtx.when(OperatorContext::getOperatorId).thenReturn(OPERATOR);
            when(engine.hasPermissionByCode(TENANT, OPERATOR, ResourceTypeCode.ROLE,
                String.valueOf(ROLE_ID), OperationCode.VIEW)).thenReturn(true);

            RolePermissionItemsResp resp = service.listPermissions(TENANT,
                new RolePermissionListReq(null, "BASIC_ROLE", "role_editor", "ORG", false));
            List<RolePermissionItemResp> items = resp.items();

            assertEquals(1, items.size());
            assertEquals(2L, items.get(0).childCount());
        }
    }

    @Test
    void shouldReturnEmptyWhenNoMainMatchesTypeWithoutChildrenQuery() {
        stubListViewGranted();
        when(typeResolutionService.resolveTypeValue(TENANT, "resource_type", "ORG")).thenReturn(7);
        when(rolePermMapper.selectValidMainByRoleIdAndResourceType(TENANT, ROLE_ID, 7))
            .thenReturn(List.of());

        try (MockedStatic<OperatorContext> opCtx = mockStatic(OperatorContext.class)) {
            opCtx.when(OperatorContext::getOperatorId).thenReturn(OPERATOR);
            when(engine.hasPermissionByCode(TENANT, OPERATOR, ResourceTypeCode.ROLE,
                String.valueOf(ROLE_ID), OperationCode.VIEW)).thenReturn(true);

            RolePermissionItemsResp resp = service.listPermissions(TENANT,
                new RolePermissionListReq(null, "BASIC_ROLE", "role_editor", "ORG", null));
            List<RolePermissionItemResp> items = resp.items();

            assertEquals(List.of(), items);
            verify(rolePermMapper, never()).selectValidByRoleIdAndDependIds(any(), any(), any());
        }
    }

    @Test
    void shouldLoadFullRoleSetWhenResourceTypeCodeNull() {
        // null/缺省 = 不过滤（兼容既有调用方）：走全量查询，不触发类型专用 SQL
        stubListViewGranted();
        when(rolePermMapper.selectValidByRoleId(TENANT, ROLE_ID)).thenReturn(java.util.List.of(
            perm(1L, 7, null, 2L),
            perm(4L, 9, null, 8L),
            perm(2L, 9, 1L, 4L)));
        when(typeResolutionService.batchResolveTypeCodes(eq(TENANT), eq("resource_type"), anySet()))
            .thenReturn(java.util.Map.of(7, "ORG", 9, "BUTTON"));
        // 操作 ID 全局唯一：ORG:VIEW=2、BUTTON:VIEW=8、BUTTON:EDIT=4
        when(operationPermissionMapper.selectValidByIds(TENANT, Set.of(2L, 4L, 8L)))
            .thenReturn(List.of(op(2L, 7, "VIEW"), op(8L, 9, "VIEW"), op(4L, 9, "EDIT")));

        try (MockedStatic<OperatorContext> opCtx = mockStatic(OperatorContext.class)) {
            opCtx.when(OperatorContext::getOperatorId).thenReturn(OPERATOR);
            when(engine.hasPermissionByCode(TENANT, OPERATOR, ResourceTypeCode.ROLE,
                String.valueOf(ROLE_ID), OperationCode.VIEW)).thenReturn(true);

            RolePermissionItemsResp resp = service.listPermissions(TENANT,
                new RolePermissionListReq(null, "BASIC_ROLE", "role_editor", null, null));
            List<RolePermissionItemResp> items = resp.items();

            assertEquals(3, items.size());
            verify(rolePermMapper, never()).selectValidMainByRoleIdAndResourceType(any(), any(), any());
        }
    }

    @Test
    void shouldReturnGrantVersionAlongsidePermissionItems() {
        stubListViewGranted();
        when(typeResolutionService.resolveTypeValue(TENANT, "resource_type", "TYPO")).thenReturn(null);
        when(roleGrantVersionDomainService.currentVersion(TENANT, ROLE_ID)).thenReturn(7L);

        try (MockedStatic<OperatorContext> opCtx = mockStatic(OperatorContext.class)) {
            opCtx.when(OperatorContext::getOperatorId).thenReturn(OPERATOR);
            when(engine.hasPermissionByCode(TENANT, OPERATOR, ResourceTypeCode.ROLE,
                String.valueOf(ROLE_ID), OperationCode.VIEW)).thenReturn(true);

            RolePermissionItemsResp resp = service.listPermissions(TENANT,
                new RolePermissionListReq(null, "BASIC_ROLE", "role_editor", "TYPO", null));

            assertEquals(List.of(), resp.items());
            assertEquals(7L, resp.grantVersion());
        }
    }

    @Test
    void shouldNotExposeGrantVersionWithoutRoleView() {
        // 版本与条目同受 ROLE:VIEW 门禁：无权限时不得回显角色授权的变更活动
        stubListViewGranted();

        try (MockedStatic<OperatorContext> opCtx = mockStatic(OperatorContext.class)) {
            opCtx.when(OperatorContext::getOperatorId).thenReturn(OPERATOR);
            when(engine.hasPermissionByCode(TENANT, OPERATOR, ResourceTypeCode.ROLE,
                String.valueOf(ROLE_ID), OperationCode.VIEW)).thenReturn(false);

            RolePermissionItemsResp resp = service.listPermissions(TENANT,
                new RolePermissionListReq(null, "BASIC_ROLE", "role_editor", "ORG", null));

            assertEquals(List.of(), resp.items());
            assertEquals(0L, resp.grantVersion());
            verifyNoInteractions(roleGrantVersionDomainService);
        }
    }

    @Test
    void shouldNotReadGrantVersionWhenRoleUnresolved() {
        when(typeResolutionService.resolveRoleId(TENANT, "BASIC_ROLE", "role_editor", null)).thenReturn(null);

        RolePermissionItemsResp resp = service.listPermissions(TENANT,
            new RolePermissionListReq(null, "BASIC_ROLE", "role_editor", "ORG", null));

        assertEquals(List.of(), resp.items());
        assertEquals(0L, resp.grantVersion());
        verifyNoInteractions(roleGrantVersionDomainService);
    }
}
