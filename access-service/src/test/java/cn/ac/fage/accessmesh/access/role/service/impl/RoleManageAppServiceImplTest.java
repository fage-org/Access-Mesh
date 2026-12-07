package cn.ac.fage.accessmesh.access.role.service.impl;

import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport;
import cn.ac.fage.accessmesh.access.engine.constant.OperationCode;
import cn.ac.fage.accessmesh.perm.common.dto.req.RoleCreateReq;
import cn.ac.fage.accessmesh.access.role.entity.AbstractRole;
import cn.ac.fage.accessmesh.access.domain.enums.DomainQueryMode;
import cn.ac.fage.accessmesh.access.type.enums.ResourceTypeCode;
import cn.ac.fage.accessmesh.access.role.mapper.AbstractRoleMapper;
import cn.ac.fage.accessmesh.access.projection.LocalProjectionDomainService;
import cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService;
import cn.ac.fage.accessmesh.access.domain.service.domain.DomainClassifyService;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.access.engine.query.QueryGate;
import cn.ac.fage.accessmesh.access.infrastructure.util.OperatorContext;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RoleManageAppServiceImplTest {

    @Mock private AbstractRoleMapper abstractRoleMapper;
    @Mock private SubjectDomainService subjectDomainService;
    @Mock private TypeResolutionService typeResolutionService;
    @Mock private DomainClassifyService domainClassifyService;
    @Mock private LocalProjectionDomainService localProjectionDomainService;
    @Mock private QueryGate engine;
    @Mock private TreeWriteLockSupport treeWriteLockSupport;
    @Mock private cn.ac.fage.accessmesh.access.projection.ProjectionCleanupDomainService projectionCleanupDomainService;
    @Mock private cn.ac.fage.accessmesh.access.grant.service.domain.GrantOriginDomainService grantOriginDomainService;

    private RoleManageAppServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new RoleManageAppServiceImpl(
            abstractRoleMapper,
            subjectDomainService,
            typeResolutionService,
            domainClassifyService,
            new cn.ac.fage.accessmesh.access.sync.guard.LocalProjectionGuard(),
            localProjectionDomainService,
            projectionCleanupDomainService,
            grantOriginDomainService,
            engine,
            treeWriteLockSupport
        , org.mockito.Mockito.mock(cn.ac.fage.accessmesh.access.user.service.domain.TenantAdminContinuityDomainService.class));
    }

    @Test
    @DisplayName("树写锁无条件先于业务校验：updateRole/moveRole 异常路径同样验证入口已接锁")
    void treeWriteLockTakenBeforeRoleWriteValidation() {
        when(subjectDomainService.selectValidRoleById(1L, 99L)).thenReturn(null);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.updateRole(1L, 99L, "n", null, null, null, null, 9L))
            .isInstanceOf(cn.ac.fage.accessmesh.common.exception.BizException.class);
        org.mockito.Mockito.verify(treeWriteLockSupport).lockTreeWrites(1L,
            cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport.TreeLockTarget.ABSTRACT_ROLE);

        org.mockito.Mockito.clearInvocations(treeWriteLockSupport);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.moveRole(1L, 99L, null, 9L))
            .isInstanceOf(cn.ac.fage.accessmesh.common.exception.BizException.class);
        org.mockito.Mockito.verify(treeWriteLockSupport).lockTreeWrites(1L,
            cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport.TreeLockTarget.ABSTRACT_ROLE);
    }

    @Test
    void shouldShortCircuitRoleTreeWhenDomainDoesNotCoverRoleType() {
        // T-PERM-055：批量上下文改走预载覆盖集（空集=ROLE 不被域覆盖，短路同语义）
        when(domainClassifyService.preloadCoveredTypeCodes(1L, DomainQueryMode.GLOBAL_PLUS, "OPS"))
            .thenReturn(java.util.Set.of());

        try (MockedStatic<OperatorContext> operatorContext = mockStatic(OperatorContext.class)) {
            operatorContext.when(OperatorContext::getOperatorId).thenReturn(100L);
            when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.ROLE),
                isNull(), eq(OperationCode.VIEW))).thenReturn(true);

            assertEquals(List.of(), service.getRoleTree(1L, "OPS", false));
        }
        verifyNoInteractions(abstractRoleMapper);
    }

    /** T-PERM-042 门禁 + T-ACCESS-052 实例准入：类型级拒且租户零可见角色 仍 403（fail-closed）。 */
    @Test
    void shouldRejectRoleTreeWithoutRoleViewPermission() {
        when(abstractRoleMapper.selectValidRoleIds(1L)).thenReturn(List.of());
        try (MockedStatic<OperatorContext> operatorContext = mockStatic(OperatorContext.class)) {
            operatorContext.when(OperatorContext::getOperatorId).thenReturn(100L);
            when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.ROLE),
                isNull(), eq(OperationCode.VIEW))).thenReturn(false);

            assertThrows(SecurityException.class, () -> service.getRoleTree(1L, null, false));
        }
        // 403 早于域过滤（域裁剪只对已准入者生效）
        verifyNoInteractions(domainClassifyService);
    }

    /** T-PERM-022：树返回全部有效角色（含禁用）——status 为展示字段，禁用角色可见可再启用。 */
    @Test
    void shouldLoadTreeWithDisabledRoles() {
        AbstractRole disabled = new AbstractRole();
        disabled.setId(103L);
        disabled.setTenantId(1L);
        disabled.setRoleType(6);
        disabled.setName("访客");
        disabled.setStatus(0);
        when(abstractRoleMapper.selectValidRoleTree(1L, false)).thenReturn(List.of(disabled));
        when(typeResolutionService.resolveTypeCode(1L, "role_type", 6)).thenReturn("BASIC_ROLE");

        try (MockedStatic<OperatorContext> operatorContext = mockStatic(OperatorContext.class)) {
            operatorContext.when(OperatorContext::getOperatorId).thenReturn(100L);
            when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.ROLE),
                isNull(), eq(OperationCode.VIEW))).thenReturn(true);

            List<cn.ac.fage.accessmesh.access.role.dto.resp.RoleTreeResp> tree = service.getRoleTree(1L, null, false);
            assertEquals(1, tree.size());
            assertEquals(0, tree.get(0).root().status());
        }
        verify(abstractRoleMapper).selectValidRoleTree(1L, false);
    }

    /** T-PERM-022：enabledOnly=true 透传 SQL 过滤（授权页主体树，前端入参后端过滤）。 */
    @Test
    void shouldPassThroughEnabledOnlyToTreeQuery() {
        when(abstractRoleMapper.selectValidRoleTree(1L, true)).thenReturn(List.of());

        try (MockedStatic<OperatorContext> operatorContext = mockStatic(OperatorContext.class)) {
            operatorContext.when(OperatorContext::getOperatorId).thenReturn(100L);
            when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.ROLE),
                isNull(), eq(OperationCode.VIEW))).thenReturn(true);

            assertEquals(List.of(), service.getRoleTree(1L, null, true));
        }
        verify(abstractRoleMapper).selectValidRoleTree(1L, true);
    }

    @Test
    void filteredParentDoesNotHideEnabledChild() {
        AbstractRole child = new AbstractRole();
        child.setId(104L);
        child.setParentId(103L);
        child.setTenantId(1L);
        child.setRoleType(6);
        child.setName("启用子角色");
        child.setStatus(1);
        when(abstractRoleMapper.selectValidRoleTree(1L, true)).thenReturn(List.of(child));
        when(typeResolutionService.resolveTypeCode(1L, "role_type", 6)).thenReturn("BASIC_ROLE");
        try (MockedStatic<OperatorContext> context = mockStatic(OperatorContext.class)) {
            context.when(OperatorContext::getOperatorId).thenReturn(100L);
            when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.ROLE),
                isNull(), eq(OperationCode.VIEW))).thenReturn(true);
            var tree = service.getRoleTree(1L, null, true);
            assertEquals(1, tree.size());
            assertEquals(104L, tree.get(0).root().id());
            assertEquals(103L, tree.get(0).root().parentId());
        }
    }

    /** T-PERM-022：detail 用业务键二元组定位，禁用角色可查（再启用流程依赖）。 */
    @Test
    void shouldResolveDetailByBusinessKey() {
        when(typeResolutionService.resolveTypeValue(1L, "role_type", "BASIC_ROLE")).thenReturn(6);
        AbstractRole role = new AbstractRole();
        role.setId(123L);
        role.setTenantId(1L);
        role.setRoleType(6);
        role.setName("运维角色");
        role.setStatus(0);
        role.setExternalId("ext-1");
        when(abstractRoleMapper.selectByTypeAndExternalId(1L, 6, "ext-1")).thenReturn(role);
        when(typeResolutionService.resolveTypeCode(1L, "role_type", 6)).thenReturn("BASIC_ROLE");

        try (MockedStatic<OperatorContext> operatorContext = mockStatic(OperatorContext.class)) {
            operatorContext.when(OperatorContext::getOperatorId).thenReturn(100L);
            // T-ACCESS-052：detail 门禁改实例级（ROLE 业务码=roleId；类型级 scopeAll 覆盖实例判定）
            when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.ROLE),
                eq("123"), eq(OperationCode.VIEW))).thenReturn(true);

            cn.ac.fage.accessmesh.access.role.dto.resp.RoleResp resp = service.getRole(1L, "BASIC_ROLE", "ext-1");
            assertNotNull(resp);
            assertEquals(123L, resp.id());
            assertEquals("ext-1", resp.externalId());
            assertEquals(0, resp.status());
        }
    }

    /** T-PERM-022：未知 roleTypeCode 与 list 空分页同口径——不抛错返回 null，不触库。 */
    @Test
    void shouldReturnNullDetailForUnknownRoleType() {
        when(typeResolutionService.resolveTypeValue(1L, "role_type", "GHOST")).thenReturn(null);

        // T-ACCESS-052 后 detail 门禁在角色解析之后：未知类型早退不触引擎与 mapper
        assertNull(service.getRole(1L, "GHOST", "ext-1"));
        verifyNoInteractions(abstractRoleMapper);
    }

    /** T-PERM-022 门禁 + T-ACCESS-052 语义：list/count 类型级拒且零可见角色 403；
     * detail 无权与不存在同返回 null（查询语义防探测，实例级判定）。 */
    @Test
    void shouldRejectDetailAndListWithoutRoleViewPermission() {
        when(typeResolutionService.resolveTypeValue(1L, "role_type", "BASIC_ROLE")).thenReturn(6);
        AbstractRole role = new AbstractRole();
        role.setId(123L);
        role.setTenantId(1L);
        role.setRoleType(6);
        role.setStatus(1);
        when(abstractRoleMapper.selectByTypeAndExternalId(1L, 6, "ext-1")).thenReturn(role);
        when(abstractRoleMapper.selectValidRoleIds(1L)).thenReturn(List.of());
        try (MockedStatic<OperatorContext> operatorContext = mockStatic(OperatorContext.class)) {
            operatorContext.when(OperatorContext::getOperatorId).thenReturn(100L);
            when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.ROLE),
                isNull(), eq(OperationCode.VIEW))).thenReturn(false);
            when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.ROLE),
                eq("123"), eq(OperationCode.VIEW))).thenReturn(false);

            assertNull(service.getRole(1L, "BASIC_ROLE", "ext-1"));
            assertThrows(SecurityException.class, () -> service.listRoles(1L, null, null, null, null, 0, 10));
            assertThrows(SecurityException.class, () -> service.countRoles(1L, null, null, null, null));
        }
    }

    /** T-ACCESS-052 角色目录实例准入：类型级拒但持实例授权 可见子集下推分页/计数。 */
    @Test
    void shouldPushVisibleRoleIdsWhenTypeLevelDenied() {
        when(abstractRoleMapper.selectValidRoleIds(1L)).thenReturn(List.of(1L, 2L));
        when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.ROLE),
            isNull(), eq(OperationCode.VIEW))).thenReturn(false);
        // 引擎批量判定：角色 2 被拒（仅持角色 1 实例 VIEW）
        when(engine.getDeniedResourceCodes(eq(1L), eq(100L), eq(ResourceTypeCode.ROLE),
            any(), eq(OperationCode.VIEW))).thenReturn(java.util.Set.of("2"));

        try (MockedStatic<OperatorContext> operatorContext = mockStatic(OperatorContext.class)) {
            operatorContext.when(OperatorContext::getOperatorId).thenReturn(100L);

            service.listRoles(1L, null, null, null, null, 0, 10);
            service.countRoles(1L, null, null, null, null);
        }
        org.mockito.ArgumentCaptor<java.util.Set<Long>> captor =
            org.mockito.ArgumentCaptor.forClass(java.util.Set.class);
        verify(abstractRoleMapper).selectRoleListPaged(eq(1L), isNull(), isNull(), eq(false),
            captor.capture(), eq(0), eq(10));
        assertEquals(java.util.Set.of(1L), captor.getValue());
        verify(abstractRoleMapper).selectRoleListCount(eq(1L), isNull(), isNull(), eq(false),
            eq(java.util.Set.of(1L)));
    }

    /** T-ACCESS-052 pageRoles 组合形态：可见集合单次解析（count 与分页共用，claude 外评 P3-1）。 */
    @Test
    void shouldResolveVisibleRolesOnceInPageRoles() {
        when(abstractRoleMapper.selectValidRoleIds(1L)).thenReturn(List.of(1L, 2L));
        when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.ROLE),
            isNull(), eq(OperationCode.VIEW))).thenReturn(false);
        when(engine.getDeniedResourceCodes(eq(1L), eq(100L), eq(ResourceTypeCode.ROLE),
            any(), eq(OperationCode.VIEW))).thenReturn(java.util.Set.of("2"));
        when(abstractRoleMapper.selectRoleListCount(eq(1L), isNull(), isNull(), eq(false),
            eq(java.util.Set.of(1L)))).thenReturn(1L);

        try (MockedStatic<OperatorContext> operatorContext = mockStatic(OperatorContext.class)) {
            operatorContext.when(OperatorContext::getOperatorId).thenReturn(100L);

            var page = service.pageRoles(1L, null, null, null, null, 1, 10);
            assertEquals(1L, page.total());
        }
        org.mockito.Mockito.verify(abstractRoleMapper, org.mockito.Mockito.times(1)).selectValidRoleIds(1L);
        org.mockito.Mockito.verify(abstractRoleMapper, org.mockito.Mockito.times(1))
            .selectRoleListCount(eq(1L), isNull(), isNull(), eq(false), eq(java.util.Set.of(1L)));
    }

    /** T-ACCESS-052 类型级拒且全部角色被拒（零可见实例）403（fail-closed，目录=职责范围）。 */
    @Test
    void shouldRejectListWhenNoVisibleRoleInstance() {
        when(abstractRoleMapper.selectValidRoleIds(1L)).thenReturn(List.of(1L, 2L));
        when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.ROLE),
            isNull(), eq(OperationCode.VIEW))).thenReturn(false);
        when(engine.getDeniedResourceCodes(eq(1L), eq(100L), eq(ResourceTypeCode.ROLE),
            any(), eq(OperationCode.VIEW))).thenReturn(java.util.Set.of("1", "2"));

        try (MockedStatic<OperatorContext> operatorContext = mockStatic(OperatorContext.class)) {
            operatorContext.when(OperatorContext::getOperatorId).thenReturn(100L);

            assertThrows(SecurityException.class, () -> service.listRoles(1L, null, null, null, null, 0, 10));
        }
        verify(abstractRoleMapper, org.mockito.Mockito.never())
            .selectRoleListPaged(anyLong(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean(),
                any(), org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyInt());
    }

    /** T-PERM-022 评审收口：删除有 BASIC 子级的 BASIC 角色级联软删子孙（悬挂子树防护）。
     * 级联根为 ORG 容器与 BASIC_ROLE，本用例为回归锁。 */
    @Test
    void shouldCascadeBasicDescendantsOnDelete() {
        AbstractRole root = new AbstractRole();
        root.setId(123L);
        root.setTenantId(1L);
        root.setRoleType(cn.ac.fage.accessmesh.access.type.enums.RoleType.BASIC_ROLE.getValue());
        root.setName("父角色");
        root.setStatus(1);
        root.setExternalId("root");
        when(subjectDomainService.selectValidRolesByIds(1L, java.util.Set.of(123L))).thenReturn(List.of(root));
        when(engine.getDeniedResourceCodes(eq(1L), eq(100L), eq(ResourceTypeCode.ROLE),
            eq(java.util.Set.of("123")), eq(OperationCode.MANAGE))).thenReturn(java.util.Set.of());
        when(subjectDomainService.resolveDescendantRoleIdsBatch(1L, java.util.Set.of(123L)))
            .thenReturn(List.of(456L));

        try (MockedStatic<OperatorContext> operatorContext = mockStatic(OperatorContext.class)) {
            operatorContext.when(OperatorContext::getOperatorId).thenReturn(100L);

            service.deleteRoles(1L, List.of(123L), 100L);
        }

        verify(subjectDomainService).softDeleteRoleBatch(1L, java.util.Set.of(123L, 456L));
        verify(projectionCleanupDomainService).cleanupRoleProjections(1L, java.util.Set.of(123L, 456L));
        // 项目规则「父有权子有权」（设计定案）：仅根做一次 MANAGE 检查，子孙不做独立权限过滤
        // （旧实现对子孙集合二次检查，本断言为回归锁）
        verify(engine, org.mockito.Mockito.times(1)).getDeniedResourceCodes(
            eq(1L), eq(100L), eq(ResourceTypeCode.ROLE), any(), eq(OperationCode.MANAGE));
    }

    /** T-ACCESS-019：createRole 同事务维护 resource_entity(ROLE) 投影（code=roleId）。 */
    @Test
    void shouldProjectRoleResourceOnCreate() {
        RoleCreateReq req = new RoleCreateReq(null, "BASIC_ROLE", "ext-1", "运维角色", null, null);
        when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.ROLE),
            isNull(), eq(OperationCode.CREATE))).thenReturn(true);
        when(typeResolutionService.resolveTypeValue(1L, "role_type", "BASIC_ROLE")).thenReturn(6);
        when(subjectDomainService.createRole(eq(1L), isNull(), eq(6), eq("ext-1"), eq("运维角色"), isNull(), isNull()))
            .thenReturn(123L);
        AbstractRole created = new AbstractRole();
        created.setId(123L);
        created.setTenantId(1L);
        created.setRoleType(6);
        created.setName("运维角色");
        created.setStatus(1);
        when(abstractRoleMapper.selectOneById(123L)).thenReturn(created);
        when(typeResolutionService.resolveTypeCode(1L, "role_type", 6)).thenReturn("BASIC_ROLE");

        try (MockedStatic<OperatorContext> operatorContext = mockStatic(OperatorContext.class)) {
            operatorContext.when(OperatorContext::getOperatorId).thenReturn(100L);

            service.createRole(1L, req, 100L);
        }

        verify(localProjectionDomainService).upsertRoleResource(1L, 123L, "运维角色", 1, null);
    }

    /** T-ACCESS-170：createRole 拒绝 PERSONAL 手工创建（ROLE_TYPE_MISMATCH 20022），
     * 字符串层判定先于类型解析 fail-fast，不触类型解析、角色写入与投影。旧实现（PERSONAL 走通用创建路径）
     * 下类型解析被触达且错误码不同，本用例必红。 */
    @Test
    void shouldRejectCreatePersonalRoleBeforeTypeResolution() {
        RoleCreateReq req = new RoleCreateReq(null, "PERSONAL", "personal-1", "个人角色", null, null);
        when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.ROLE),
            isNull(), eq(OperationCode.CREATE))).thenReturn(true);

        try (MockedStatic<OperatorContext> operatorContext = mockStatic(OperatorContext.class)) {
            operatorContext.when(OperatorContext::getOperatorId).thenReturn(100L);

            org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.createRole(1L, req, 100L))
                .isInstanceOf(cn.ac.fage.accessmesh.common.exception.BizException.class)
                .extracting(ex -> ((cn.ac.fage.accessmesh.common.exception.BizException) ex).getErrorCode())
                .isEqualTo(cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode.ROLE_TYPE_MISMATCH.getCode());
        }
        verifyNoInteractions(typeResolutionService);
        verifyNoInteractions(subjectDomainService);
        verifyNoInteractions(localProjectionDomainService);
    }

    /** T-ACCESS-170：按值双保险——自定义别名 type_code 解析到 role_type=3（PERSONAL）同样拒绝 20022，
     * 不落角色行与投影。现实被 uk_type_definition_value 封死，此处锁防御纵深。 */
    @Test
    void shouldRejectCreatePersonalRoleAliasByTypeValue() {
        RoleCreateReq req = new RoleCreateReq(null, "PERSONAL_ALIAS", "personal-alias", "个人角色别名", null, null);
        when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.ROLE),
            isNull(), eq(OperationCode.CREATE))).thenReturn(true);
        when(typeResolutionService.resolveTypeValue(1L, "role_type", "PERSONAL_ALIAS"))
            .thenReturn(cn.ac.fage.accessmesh.access.type.enums.RoleType.PERSONAL.getValue());

        try (MockedStatic<OperatorContext> operatorContext = mockStatic(OperatorContext.class)) {
            operatorContext.when(OperatorContext::getOperatorId).thenReturn(100L);

            org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.createRole(1L, req, 100L))
                .isInstanceOf(cn.ac.fage.accessmesh.common.exception.BizException.class)
                .extracting(ex -> ((cn.ac.fage.accessmesh.common.exception.BizException) ex).getErrorCode())
                .isEqualTo(cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode.ROLE_TYPE_MISMATCH.getCode());
        }
        verifyNoInteractions(subjectDomainService);
        verifyNoInteractions(localProjectionDomainService);
    }

    /** T-FE-016：extraClear=true 强制清空 extra——update(entity) 默认忽略 null 列，须 UpdateEntity 显式写。 */
    @Test
    void shouldClearExtraWhenExtraClearTrue() {
        AbstractRole role = new AbstractRole();
        role.setId(123L);
        role.setTenantId(1L);
        role.setRoleType(6);
        role.setName("旧名");
        role.setStatus(1);
        role.setExtra("{\"k\":1}");
        when(subjectDomainService.selectValidRoleById(1L, 123L)).thenReturn(role);
        when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.ROLE),
            eq("123"), eq(OperationCode.MANAGE))).thenReturn(true);
        when(typeResolutionService.resolveTypeCode(1L, "role_type", 6)).thenReturn("BASIC_ROLE");

        try (MockedStatic<OperatorContext> operatorContext = mockStatic(OperatorContext.class)) {
            operatorContext.when(OperatorContext::getOperatorId).thenReturn(100L);

            service.updateRole(1L, 123L, null, null, null, null, true, 100L);
        }

        // 强制写列：落库实体 extra 必须为 null（旧实现无该参数/普通 update(entity) 下 null 列被忽略）
        verify(abstractRoleMapper).update(argThat(e -> e.getId().equals(123L) && e.getExtra() == null));
    }

    /** T-FE-016：extraClear 缺省（null）且 extra 未传——extra 保留原值，不得误清。 */
    @Test
    void shouldKeepExtraWhenExtraClearAbsent() {
        AbstractRole role = new AbstractRole();
        role.setId(123L);
        role.setTenantId(1L);
        role.setRoleType(6);
        role.setName("旧名");
        role.setStatus(1);
        role.setExtra("{\"k\":1}");
        when(subjectDomainService.selectValidRoleById(1L, 123L)).thenReturn(role);
        when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.ROLE),
            eq("123"), eq(OperationCode.MANAGE))).thenReturn(true);
        when(typeResolutionService.resolveTypeCode(1L, "role_type", 6)).thenReturn("BASIC_ROLE");

        try (MockedStatic<OperatorContext> operatorContext = mockStatic(OperatorContext.class)) {
            operatorContext.when(OperatorContext::getOperatorId).thenReturn(100L);

            service.updateRole(1L, 123L, null, null, null, null, null, 100L);
        }

        verify(abstractRoleMapper).update(argThat(e -> e.getId().equals(123L) && "{\"k\":1}".equals(e.getExtra())));
    }

    /** T-ACCESS-019：updateRole 同事务镜像 name/status 到 ROLE 投影。 */
    @Test
    void shouldProjectRoleResourceOnUpdate() {
        AbstractRole role = new AbstractRole();
        role.setId(123L);
        role.setTenantId(1L);
        role.setRoleType(6);
        role.setName("旧名");
        role.setStatus(1);
        when(subjectDomainService.selectValidRoleById(1L, 123L)).thenReturn(role);
        when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.ROLE),
            eq("123"), eq(OperationCode.MANAGE))).thenReturn(true);
        when(typeResolutionService.resolveTypeCode(1L, "role_type", 6)).thenReturn("BASIC_ROLE");

        try (MockedStatic<OperatorContext> operatorContext = mockStatic(OperatorContext.class)) {
            operatorContext.when(OperatorContext::getOperatorId).thenReturn(100L);

            service.updateRole(1L, 123L, "新名", 0, null, null, null, 100L);
        }

        verify(localProjectionDomainService).upsertRoleResource(1L, 123L, "新名", 0, null);
    }

    /** T-PERM-099（2026-10-03 拍板：硬守卫整批拒绝）：删除集命中类型所有者引用 → 20073 整批回滚，零软删零投影删。 */
    @Test
    void shouldRejectDeleteOfGrantOriginOwnerRole() {
        AbstractRole owner = new AbstractRole();
        owner.setId(123L);
        owner.setTenantId(1L);
        owner.setRoleType(6);
        owner.setName("类型所有者");
        owner.setStatus(1);
        owner.setExternalId("custom-owner");
        AbstractRole normal = new AbstractRole();
        normal.setId(456L);
        normal.setTenantId(1L);
        normal.setRoleType(6);
        normal.setName("普通角色");
        normal.setStatus(1);
        normal.setExternalId("normal-role");
        // 装载与守卫两段同参调用（级联展开为空，最终删除集=请求集）
        when(subjectDomainService.selectValidRolesByIds(1L, java.util.Set.of(123L, 456L)))
            .thenReturn(List.of(owner, normal));
        when(engine.getDeniedResourceCodes(eq(1L), eq(100L), eq(ResourceTypeCode.ROLE),
            eq(java.util.Set.of("123", "456")), eq(OperationCode.MANAGE))).thenReturn(java.util.Set.of());
        when(grantOriginDomainService.resolveGrantOriginReferenceDetail(eq(1L), any()))
            .thenReturn("BASIC_ROLE/custom-owner <- [PROJECT]");

        try (MockedStatic<OperatorContext> operatorContext = mockStatic(OperatorContext.class)) {
            operatorContext.when(OperatorContext::getOperatorId).thenReturn(100L);

            org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.deleteRoles(1L, List.of(123L, 456L), 100L))
                .isInstanceOf(cn.ac.fage.accessmesh.common.exception.BizException.class)
                .extracting(ex -> ((cn.ac.fage.accessmesh.common.exception.BizException) ex).getErrorCode())
                .isEqualTo(cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode.ROLE_GRANT_ORIGIN_CONFLICT.getCode());
        }
        // 整批拒绝：同批普通角色也未被软删（对齐 20056/20051 引用面守卫先例）
        org.mockito.Mockito.verify(subjectDomainService, org.mockito.Mockito.never())
            .softDeleteRoleBatch(anyLong(), any());
        org.mockito.Mockito.verify(projectionCleanupDomainService, org.mockito.Mockito.never())
            .cleanupRoleProjections(anyLong(), any());
    }

    /** T-PERM-099：判定集=含级联子孙的最终删除集——直接目标无引用但级联子孙是所有者时同样整批拒绝。 */
    @Test
    void shouldRejectDeleteWhenCascadedDescendantIsGrantOriginOwner() {
        AbstractRole parent = new AbstractRole();
        parent.setId(123L);
        parent.setTenantId(1L);
        parent.setRoleType(cn.ac.fage.accessmesh.access.type.enums.RoleType.BASIC_ROLE.getValue());
        parent.setName("父角色");
        parent.setStatus(1);
        parent.setExternalId("root");
        when(subjectDomainService.selectValidRolesByIds(1L, java.util.Set.of(123L))).thenReturn(List.of(parent));
        when(engine.getDeniedResourceCodes(eq(1L), eq(100L), eq(ResourceTypeCode.ROLE),
            eq(java.util.Set.of("123")), eq(OperationCode.MANAGE))).thenReturn(java.util.Set.of());
        when(subjectDomainService.resolveDescendantRoleIdsBatch(1L, java.util.Set.of(123L)))
            .thenReturn(List.of(456L));
        // 守卫对最终删除集 {123,456} 判定（编排下沉 GrantOriginDomainService，mock 直供命中明细）
        when(grantOriginDomainService.resolveGrantOriginReferenceDetail(eq(1L), any()))
            .thenReturn("BASIC_ROLE/custom-owner <- [PROJECT]");

        try (MockedStatic<OperatorContext> operatorContext = mockStatic(OperatorContext.class)) {
            operatorContext.when(OperatorContext::getOperatorId).thenReturn(100L);

            org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.deleteRoles(1L, List.of(123L), 100L))
                .isInstanceOf(cn.ac.fage.accessmesh.common.exception.BizException.class)
                .extracting(ex -> ((cn.ac.fage.accessmesh.common.exception.BizException) ex).getErrorCode())
                .isEqualTo(cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode.ROLE_GRANT_ORIGIN_CONFLICT.getCode());
        }
        org.mockito.Mockito.verify(subjectDomainService, org.mockito.Mockito.never())
            .softDeleteRoleBatch(anyLong(), any());
    }

    /** T-ACCESS-019/T-ACCESS-170：deleteRoles 同事务把投影与授权级联清理交给统一清理服务（含级联子孙角色）。 */
    @Test
    void shouldCleanupRoleProjectionsOnRemove() {
        AbstractRole role = new AbstractRole();
        role.setId(123L);
        role.setTenantId(1L);
        role.setRoleType(6);
        role.setName("运维角色");
        when(subjectDomainService.selectValidRolesByIds(eq(1L), eq(java.util.Set.of(123L)))).thenReturn(List.of(role));
        when(engine.getDeniedResourceCodes(eq(1L), eq(100L), eq(ResourceTypeCode.ROLE),
            eq(java.util.Set.of("123")), eq(OperationCode.MANAGE))).thenReturn(java.util.Set.of());

        try (MockedStatic<OperatorContext> operatorContext = mockStatic(OperatorContext.class)) {
            operatorContext.when(OperatorContext::getOperatorId).thenReturn(100L);

            service.deleteRoles(1L, List.of(123L), 100L);
        }

        verify(projectionCleanupDomainService).cleanupRoleProjections(1L, java.util.Set.of(123L));
    }

    /**
     * T-ACCESS-170 锁序修正（重构方案 §4.3）：RESOURCE_ENTITY 锁先于一切 resource_entity 写与
     * 授权引用读取——即先于投影与授权的统一级联清理。旧实现先软删投影再取锁，写落在锁外，
     * 与按全序「先取 RESOURCE_ENTITY 再读写 resource_entity」的入口互斥失效；本断言为回归锁。
     */
    @Test
    void shouldAcquireResourceEntityLockBeforeProjectionAndGrantCleanupOnDelete() {
        AbstractRole role = new AbstractRole();
        role.setId(123L);
        role.setTenantId(1L);
        role.setRoleType(6);
        role.setName("运维角色");
        when(subjectDomainService.selectValidRolesByIds(eq(1L), eq(java.util.Set.of(123L)))).thenReturn(List.of(role));
        when(engine.getDeniedResourceCodes(eq(1L), eq(100L), eq(ResourceTypeCode.ROLE),
            eq(java.util.Set.of("123")), eq(OperationCode.MANAGE))).thenReturn(java.util.Set.of());

        try (MockedStatic<OperatorContext> operatorContext = mockStatic(OperatorContext.class)) {
            operatorContext.when(OperatorContext::getOperatorId).thenReturn(100L);

            service.deleteRoles(1L, List.of(123L), 100L);
        }

        org.mockito.InOrder inOrder = org.mockito.Mockito.inOrder(
            treeWriteLockSupport, projectionCleanupDomainService);
        inOrder.verify(treeWriteLockSupport).lockTreeWrites(1L,
            TreeWriteLockSupport.TreeLockTarget.ABSTRACT_ROLE);
        inOrder.verify(treeWriteLockSupport).lockTreeWrites(1L,
            TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        inOrder.verify(projectionCleanupDomainService).cleanupRoleProjections(1L, java.util.Set.of(123L));
    }

    /** 门禁全拒的请求不持有 RESOURCE_ENTITY 锁：取锁位置在门禁之后（T-PERM-072 既有口径）。 */
    @Test
    void shouldNotAcquireResourceEntityLockWhenAllExistingRolesDenied() {
        AbstractRole role = new AbstractRole();
        role.setId(123L);
        role.setTenantId(1L);
        role.setRoleType(6);
        when(subjectDomainService.selectValidRolesByIds(1L, java.util.Set.of(123L))).thenReturn(List.of(role));
        when(engine.getDeniedResourceCodes(eq(1L), eq(100L), eq(ResourceTypeCode.ROLE), any(), eq(OperationCode.MANAGE)))
            .thenReturn(java.util.Set.of("123"));

        assertThrows(SecurityException.class, () -> service.deleteRoles(1L, List.of(123L), 100L));

        verify(treeWriteLockSupport, org.mockito.Mockito.never()).lockTreeWrites(
            any(), eq(TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY));
    }

    @Test
    void shouldRejectDeleteWhenAllExistingRolesDenied() {
        AbstractRole role = new AbstractRole();
        role.setId(123L); role.setTenantId(1L); role.setRoleType(6);
        when(subjectDomainService.selectValidRolesByIds(1L, java.util.Set.of(123L))).thenReturn(List.of(role));
        when(engine.getDeniedResourceCodes(eq(1L), eq(100L), eq(ResourceTypeCode.ROLE), any(), eq(OperationCode.MANAGE)))
            .thenReturn(java.util.Set.of("123"));
        assertThrows(SecurityException.class, () -> service.deleteRoles(1L, List.of(123L), 100L));
        verify(subjectDomainService, org.mockito.Mockito.never()).softDeleteRoleBatch(any(), any());
    }

    @Test
    void shouldReportMissingRoleTargetsWithoutDeleting() {
        var result = service.deleteRoles(1L, List.of(123L, 123L), 100L);
        assertEquals(List.of(123L), result.notFound());
        assertEquals(List.of(), result.deleted());
        assertEquals(List.of(), result.denied());
        verify(subjectDomainService, org.mockito.Mockito.never()).softDeleteRoleBatch(any(), any());
    }

    @Test
    void shouldReportMixedRoleDeletionByRequestedTarget() {
        AbstractRole allowed = new AbstractRole();
        allowed.setId(123L); allowed.setTenantId(1L); allowed.setRoleType(6);
        AbstractRole denied = new AbstractRole();
        denied.setId(456L); denied.setTenantId(1L); denied.setRoleType(6);
        when(subjectDomainService.selectValidRolesByIds(1L, java.util.Set.of(123L, 456L, 789L)))
            .thenReturn(List.of(allowed, denied));
        when(engine.getDeniedResourceCodes(eq(1L), eq(100L), eq(ResourceTypeCode.ROLE), any(), eq(OperationCode.MANAGE)))
            .thenReturn(java.util.Set.of("456"));
        var result = service.deleteRoles(1L, List.of(123L, 456L, 789L), 100L);
        assertEquals(List.of(123L), result.deleted());
        assertEquals(List.of(456L), result.denied());
        assertEquals(List.of(789L), result.notFound());
        verify(subjectDomainService).softDeleteRoleBatch(1L, java.util.Set.of(123L));
    }

    /** codex 复评 P1：moveRole 移到根（parentId=null）须显式清 parent 列，事实侧与投影侧同时清父。 */
    @Test
    void shouldClearParentColumnWhenMoveRoleToRoot() {
        AbstractRole role = new AbstractRole();
        role.setId(123L);
        role.setTenantId(1L);
        role.setRoleType(6);
        role.setParentId(200L);
        role.setName("运维角色");
        role.setStatus(1);
        when(subjectDomainService.selectValidRoleById(1L, 123L)).thenReturn(role);
        when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.ROLE),
            eq("123"), eq(OperationCode.MANAGE))).thenReturn(true);

        try (MockedStatic<OperatorContext> operatorContext = mockStatic(OperatorContext.class)) {
            operatorContext.when(OperatorContext::getOperatorId).thenReturn(100L);

            service.moveRole(1L, 123L, null, 100L);
        }

        // 事实侧：UpdateEntity 强制写列（旧实现普通 update 忽略 null，parent 残留 200）——
        // getUpdates 断言在旧实现下必败（Dependency 先例）
        org.mockito.ArgumentCaptor<AbstractRole> captor = org.mockito.ArgumentCaptor.forClass(AbstractRole.class);
        verify(abstractRoleMapper).update(captor.capture());
        @SuppressWarnings("unchecked")
        java.util.Map<String, Object> updates =
            ((com.mybatisflex.core.update.UpdateWrapper<AbstractRole>) captor.getValue()).getUpdates();
        org.assertj.core.api.Assertions.assertThat(updates).containsKey("parentId");
        org.assertj.core.api.Assertions.assertThat(updates.get("parentId")).isNull();
        // 投影侧同步清父（事实/投影不分叉）
        verify(localProjectionDomainService).upsertRoleResource(1L, 123L, "运维角色", 1, null);
    }

    /** T-ACCESS-019：moveRole 投影镜像新父节点；受影响用户由移动后的按角色登记覆盖，不预查旧树成员。 */
    @Test
    void shouldProjectRoleResourceOnMove() {
        AbstractRole role = new AbstractRole();
        role.setId(123L);
        role.setTenantId(1L);
        role.setRoleType(6);
        role.setName("运维角色");
        role.setStatus(1);
        AbstractRole newParent = new AbstractRole();
        newParent.setId(200L);
        newParent.setTenantId(1L);
        newParent.setRoleType(6);
        when(subjectDomainService.selectValidRoleById(1L, 123L)).thenReturn(role);
        when(subjectDomainService.selectValidRoleById(1L, 200L)).thenReturn(newParent);
        when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.ROLE),
            eq("123"), eq(OperationCode.MANAGE))).thenReturn(true);

        try (MockedStatic<OperatorContext> operatorContext = mockStatic(OperatorContext.class)) {
            operatorContext.when(OperatorContext::getOperatorId).thenReturn(100L);

            service.moveRole(1L, 123L, 200L, 100L);
        }

        verify(localProjectionDomainService).upsertRoleResource(1L, 123L, "运维角色", 1, 200L);
    }

    /** T-PERM-022：move 父子类型一致校验——跨类型嵌套拒绝 20022（旧实现无此校验，本用例为回归锁）。 */
    @Test
    void shouldRejectMoveAcrossRoleTypes() {
        AbstractRole role = new AbstractRole();
        role.setId(123L);
        role.setTenantId(1L);
        role.setRoleType(cn.ac.fage.accessmesh.access.type.enums.RoleType.BASIC_ROLE.getValue());
        AbstractRole parent = new AbstractRole();
        parent.setId(200L);
        parent.setTenantId(1L);
        parent.setRoleType(cn.ac.fage.accessmesh.access.type.enums.RoleType.ORG.getValue());
        when(subjectDomainService.selectValidRoleById(1L, 123L)).thenReturn(role);
        when(subjectDomainService.selectValidRoleById(1L, 200L)).thenReturn(parent);
        when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.ROLE),
            eq("123"), eq(OperationCode.MANAGE))).thenReturn(true);

        BizException ex = assertThrows(BizException.class, () -> service.moveRole(1L, 123L, 200L, 100L));
        assertEquals(20022, ex.getErrorCode());
        verify(abstractRoleMapper, org.mockito.Mockito.never()).update(any());
    }

    /** T-PERM-022：move 环路防护——移动到自身拒绝 20050。 */
    @Test
    void shouldRejectMoveToSelf() {
        AbstractRole role = new AbstractRole();
        role.setId(123L);
        role.setTenantId(1L);
        role.setRoleType(cn.ac.fage.accessmesh.access.type.enums.RoleType.BASIC_ROLE.getValue());
        when(subjectDomainService.selectValidRoleById(1L, 123L)).thenReturn(role);
        when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.ROLE),
            eq("123"), eq(OperationCode.MANAGE))).thenReturn(true);

        BizException ex = assertThrows(BizException.class, () -> service.moveRole(1L, 123L, 123L, 100L));
        assertEquals(20050, ex.getErrorCode());
        verify(abstractRoleMapper, org.mockito.Mockito.never()).update(any());
    }

    /** T-PERM-022：move 环路防护——目标父为子孙节点拒绝 20050（parent 链成环后递归 CTE 不收敛）。 */
    @Test
    void shouldRejectMoveToDescendant() {
        AbstractRole role = new AbstractRole();
        role.setId(123L);
        role.setTenantId(1L);
        role.setRoleType(cn.ac.fage.accessmesh.access.type.enums.RoleType.BASIC_ROLE.getValue());
        AbstractRole parent = new AbstractRole();
        parent.setId(300L);
        parent.setTenantId(1L);
        parent.setRoleType(cn.ac.fage.accessmesh.access.type.enums.RoleType.BASIC_ROLE.getValue());
        when(subjectDomainService.selectValidRoleById(1L, 123L)).thenReturn(role);
        when(subjectDomainService.selectValidRoleById(1L, 300L)).thenReturn(parent);
        when(engine.hasPermissionByCode(eq(1L), eq(100L), eq(ResourceTypeCode.ROLE),
            eq("123"), eq(OperationCode.MANAGE))).thenReturn(true);
        when(subjectDomainService.resolveDescendantRoleIdsBatch(1L, java.util.Set.of(123L)))
            .thenReturn(List.of(300L));

        BizException ex = assertThrows(BizException.class, () -> service.moveRole(1L, 123L, 300L, 100L));
        assertEquals(20050, ex.getErrorCode());
        verify(abstractRoleMapper, org.mockito.Mockito.never()).update(any());
    }
}
