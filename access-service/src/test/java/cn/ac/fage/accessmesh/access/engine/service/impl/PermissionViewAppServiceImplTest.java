package cn.ac.fage.accessmesh.access.engine.service.impl;

import cn.ac.fage.accessmesh.perm.common.dto.req.UserEffectivePermissionCodesReq;
import cn.ac.fage.accessmesh.perm.common.dto.resp.UserEffectivePermissionCodesResp;
import cn.ac.fage.accessmesh.access.engine.constant.OperationCode;
import cn.ac.fage.accessmesh.access.engine.dto.PermViewFilter;
import cn.ac.fage.accessmesh.access.engine.dto.PermViewResult;
import cn.ac.fage.accessmesh.access.engine.executor.ResourceListRequest;
import cn.ac.fage.accessmesh.access.engine.executor.ResourceListResult;
import cn.ac.fage.accessmesh.access.engine.executor.ScopeAndResourceExecutor;
import cn.ac.fage.accessmesh.access.engine.kernel.CollectionStatus;
import cn.ac.fage.accessmesh.access.engine.kernel.Descriptions;
import cn.ac.fage.accessmesh.access.engine.kernel.EffectiveOperationEntry;
import cn.ac.fage.accessmesh.access.engine.kernel.GrantFact;
import cn.ac.fage.accessmesh.access.engine.kernel.PresentationEntry;
import cn.ac.fage.accessmesh.access.engine.kernel.PresentationEntry.Derivation;
import cn.ac.fage.accessmesh.access.engine.kernel.PresentationExpansion;
import cn.ac.fage.accessmesh.access.engine.kernel.User;
import cn.ac.fage.accessmesh.access.type.enums.ResourceTypeCode;
import cn.ac.fage.accessmesh.access.engine.service.PermissionViewAppService;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.access.engine.query.QueryGate;
import cn.ac.fage.accessmesh.access.infrastructure.util.OperatorContext;
import cn.ac.fage.accessmesh.access.engine.util.PermViewAssembler;
import cn.ac.fage.accessmesh.access.infrastructure.util.HttpRequestUtils;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 权限视图应用服务测试类
 * <p>
 * 原权限排查视图用例族（effective-permissions/role-permissions/explain/resource-tree）
 * 已随七端点删除（T-PERM-059，2026-09-10）；现仅覆盖登录权限串链路
 * （effective-permission-codes + 菜单派生资源访问事实），T-ACCESS-173 起走范围与资源执行器。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
class PermissionViewAppServiceImplTest {

    @Mock private TypeResolutionService typeResolutionService;
    @Mock private ScopeAndResourceExecutor scopes;
    @Mock private QueryGate queryGate;
    @Mock private PermViewAssembler permViewAssembler;

    private PermissionViewAppServiceImpl service;
    private MockedStatic<OperatorContext> operatorContextMock;

    @BeforeEach
    void setUp() {
        operatorContextMock = mockStatic(OperatorContext.class);
        operatorContextMock.when(OperatorContext::getOperatorId).thenReturn(1L);

        service = new PermissionViewAppServiceImpl(typeResolutionService, scopes, queryGate, permViewAssembler);
    }

    @AfterEach
    void tearDown() {
        operatorContextMock.close();
    }

    @Test
    void getEffectivePermissionCodesShouldReturnInheritedEffectiveOperationCodes() {
        // 自查场景：operator 投影主体=1001，subject "1" 投影=1001；buildEffectiveView 无 USER:VIEW 门禁
        when(typeResolutionService.resolveUserId(1L, "LOCAL_USER", "1")).thenReturn(1L);

        GrantFact entry = new GrantFact(501L, 20L, 1, 200L, 4L, false, false, null, false, null, "DIRECT");
        // 有效操作投影（方向优先口径，设计 §6.4）：源行授予 UPDATE（derivation=ORIGINAL），
        // 经蕴含边覆盖 VIEW 的投影行 derivation=OPERATION_COVERAGE——消费不按
        // derivation 筛选，覆盖操作与原授操作都进权限码（T-PERM-091 验收第 3 条回归锁）
        List<EffectiveOperationEntry> effectiveEntries = List.of(
            new EffectiveOperationEntry(501L, 20L, 200L, Derivation.ORIGINAL, 1, 4L, "UPDATE", "UPDATE", 4L),
            new EffectiveOperationEntry(501L, 20L, 200L, Derivation.OPERATION_COVERAGE, 1, 4L, "UPDATE", "VIEW", 2L));
        ResourceListResult result = present(List.of(entry), List.of(), effectiveEntries, Map.of(1, "USER"));
        when(scopes.listAccessibleResources(any(ResourceListRequest.class))).thenReturn(result);
        when(permViewAssembler.assemble(eq(1L), eq(result), any(PermViewFilter.class)))
            .thenReturn(PermViewResult.builder()
                .entries(List.of(entry))
                .effectiveOperationEntries(effectiveEntries)
                .resourceTypeCodes(Map.of(1, "USER"))
                .build());

        UserEffectivePermissionCodesResp resp = service.getEffectivePermissionCodes(
            1L,
            new UserEffectivePermissionCodesReq("LOCAL_USER", "1", List.of("USER"))
        );

        assertTrue(resp.permissions().contains("USER:UPDATE"));
        assertTrue(resp.permissions().contains("USER:VIEW"));
        // 适配层请求形状锁：User 主体（有效角色解析与互斥双删由执行器完成）、权限码聚合不做展示展开
        ResourceListRequest request = capturedListRequest();
        assertEquals(1L, request.tenantId());
        assertEquals(new User(1L), request.subject());
        assertEquals(PresentationExpansion.NONE, request.expansion());
        // 装配器过滤条件：请求的类型白名单原样下传、排除 API、包含全范围权限、不分页不截断
        PermViewFilter filter = capturedFilter();
        assertEquals(Set.of("USER"), filter.getResourceTypes());
        assertTrue(filter.isExcludeApiResources());
        assertTrue(filter.isIncludeScopePermissions());
        assertEquals(Integer.MAX_VALUE, filter.getPageSize());
    }

    @Test
    void getEffectiveResourceAccessShouldCollectScopeAllTypesInstancesAndChildExpansion() {
        // 自查：operator 投影主体=1001，subject "1" 投影=1001；buildEffectiveView 无 USER:VIEW 门禁
        when(typeResolutionService.resolveUserId(1L, "LOCAL_USER", "1")).thenReturn(1L);

        GrantFact scopeAllFact = new GrantFact(501L, 20L, 2, null, 4L, true, false, null, false, null, "DIRECT");
        GrantFact instanceFact = new GrantFact(502L, 20L, 1, 200L, 2L, false, false, null, false, null, "DIRECT");
        List<EffectiveOperationEntry> effectiveEntries = List.of(
            new EffectiveOperationEntry(501L, 20L, null, Derivation.ORIGINAL, 2, 4L, "VIEW", "VIEW", 2L),
            new EffectiveOperationEntry(502L, 20L, 200L, Derivation.ORIGINAL, 1, 2L, "VIEW", "VIEW", 1L));
        // 授父分组 VIEW 的子孙扩展：执行器一次合批展开出的 CHILD 展示行
        List<PresentationEntry> presentation = List.of(
            new PresentationEntry(502L, 20L, 200L, Derivation.ORIGINAL),
            new PresentationEntry(502L, 20L, 201L, Derivation.CHILD),
            new PresentationEntry(502L, 20L, 202L, Derivation.CHILD));
        ResourceListResult result = present(List.of(scopeAllFact, instanceFact), presentation, effectiveEntries,
            Map.of(1, "REPORT", 2, "MENU"));
        when(scopes.listAccessibleResources(any(ResourceListRequest.class))).thenReturn(result);
        when(permViewAssembler.assemble(eq(1L), eq(result), any(PermViewFilter.class)))
            .thenReturn(PermViewResult.builder()
                .entries(List.of(scopeAllFact, instanceFact))
                .presentation(presentation)
                .effectiveOperationEntries(effectiveEntries)
                .build());

        PermissionViewAppService.EffectiveResourceAccess access = service.getEffectiveResourceAccess(
            1L, new UserEffectivePermissionCodesReq("LOCAL_USER", "1", List.of("USER", "ORG")));

        // scopeAll 行 → allScopeTypes=2（resourceEntityId 为 null 不进实例集）；
        // 实例行 → resourceEntityIds 含 200 与子孙扩展 201/202；
        // instanceIdsByType 不含子孙扩展（验收第 2 条）
        assertEquals(Set.of(2), access.allScopeTypes());
        assertEquals(Set.of(200L, 201L, 202L), access.resourceEntityIds());
        assertEquals(Map.of(1, Set.of(200L)), access.instanceIdsByType());
        // 判定面继承（读过滤面）锁：子孙扩展取执行器展示投影的 CHILD 展开行——mock 默认空清单
        // 会让无 verify 的实现恒绿（grok 外评指出），钉住请求经被测路径要求 CHILDREN 展开
        assertEquals(PresentationExpansion.CHILDREN, capturedListRequest().expansion());
    }

    @Test
    void getEffectiveResourceAccessShouldReturnEmptyAccessWhenSubjectHasNoRole() {
        when(typeResolutionService.resolveUserId(1L, "LOCAL_USER", "1")).thenReturn(1L);
        when(scopes.listAccessibleResources(any(ResourceListRequest.class))).thenReturn(noRole());

        PermissionViewAppService.EffectiveResourceAccess access = service.getEffectiveResourceAccess(
            1L, new UserEffectivePermissionCodesReq("LOCAL_USER", "1", List.of("USER")));

        assertEquals(PermissionViewAppService.EffectiveResourceAccess.empty(), access);
        verifyNoInteractions(permViewAssembler);
    }

    @Test
    void getEffectivePermissionCodesForManageShouldAllowSelfWithoutUserView() {
        // 自查：operator 投影主体=1001（sys=1 转换），subject "1" 投影=1001 → 豁免 USER:VIEW，不调用 queryGate
        when(typeResolutionService.resolveUserId(1L, "LOCAL_USER", "1")).thenReturn(1L);
        // 无有效角色：执行器 NO_ROLE → 视图 null → 空权限串
        when(scopes.listAccessibleResources(any(ResourceListRequest.class))).thenReturn(noRole());

        UserEffectivePermissionCodesResp resp = service.getEffectivePermissionCodesForManage(
            1L, new UserEffectivePermissionCodesReq("LOCAL_USER", "1", List.of("USER")));

        assertNotNull(resp);
        assertTrue(resp.permissions().isEmpty());
        verify(queryGate, never()).hasPermissionByCode(anyLong(), anyLong(), any(), any(), any());
    }

    @Test
    void getEffectivePermissionCodesForManageShouldDenyOthersWithoutUserView() {
        // 查他人：operator 投影主体=1001，subject "2" 投影=1002，无 USER:VIEW → SecurityException（门禁用 abstract 主体，非 sys id）
        when(typeResolutionService.resolveUserId(1L, "LOCAL_USER", "2")).thenReturn(1002L);
        when(queryGate.hasPermissionByCode(1L, 1L, ResourceTypeCode.USER, "1002", OperationCode.VIEW))
            .thenReturn(false);

        assertThrows(SecurityException.class, () ->
            service.getEffectivePermissionCodesForManage(
                1L, new UserEffectivePermissionCodesReq("LOCAL_USER", "2", List.of("USER"))));
        // 门禁未过不得读取被查用户的授权清单
        verifyNoInteractions(scopes);
    }

    @Test
    void getEffectivePermissionCodesForManageShouldAllowOthersWithUserView() {
        // 查他人：operator 投影主体=1001，subject "2" 投影=1002，有 USER:VIEW → 正常下发
        when(typeResolutionService.resolveUserId(1L, "LOCAL_USER", "2")).thenReturn(1002L);
        when(queryGate.hasPermissionByCode(1L, 1L, ResourceTypeCode.USER, "1002", OperationCode.VIEW))
            .thenReturn(true);
        when(scopes.listAccessibleResources(any(ResourceListRequest.class))).thenReturn(noRole());

        UserEffectivePermissionCodesResp resp = service.getEffectivePermissionCodesForManage(
            1L, new UserEffectivePermissionCodesReq("LOCAL_USER", "2", List.of("USER")));

        assertNotNull(resp);
        assertTrue(resp.permissions().isEmpty());
        assertEquals(new User(1002L), capturedListRequest().subject());
    }

    @Test
    void buildEffectiveViewShouldAssembleCurrentRequestClientIpIntoEngineContext() {
        // T-PERM-091 外评 P1 回归锁（claude+grok 双通道同根因）：视图面 EVALUATE 条件评估必须带
        // 当前请求 clientIp（旧引擎入口对无上下文查询自动装配的等价物）——IP 白/黑名单条件按
        // 真实请求 IP 评估，不得因空上下文被 fail-closed 摘除（否则权限码/菜单静默丢授权）
        when(typeResolutionService.resolveUserId(1L, "LOCAL_USER", "1")).thenReturn(1L);
        GrantFact entry = new GrantFact(501L, 20L, 1, 200L, 4L, false, false, null, false, null, "DIRECT");
        ResourceListResult result = present(List.of(entry), List.of(), List.of(), Map.of());
        when(scopes.listAccessibleResources(any(ResourceListRequest.class))).thenReturn(result);
        when(permViewAssembler.assemble(eq(1L), eq(result), any(PermViewFilter.class)))
            .thenReturn(PermViewResult.builder().entries(List.of(entry)).build());

        try (MockedStatic<HttpRequestUtils> http = mockStatic(HttpRequestUtils.class)) {
            HttpServletRequest request = mock(HttpServletRequest.class);
            http.when(HttpRequestUtils::currentRequest).thenReturn(request);
            http.when(() -> HttpRequestUtils.getClientIp(request)).thenReturn("203.0.113.7");

            assertNotNull(service.getEffectivePermissionCodes(
                1L, new UserEffectivePermissionCodesReq("LOCAL_USER", "1", List.of("USER"))));

            ResourceListRequest captured = capturedListRequest();
            assertEquals("203.0.113.7", captured.callerContext().clientIp(),
                "视图面引擎请求必须装配当前请求 clientIp（IP 条件评估依据）");
            assertEquals(Map.of(), captured.callerContext().attributes());
        }
    }

    // ========== 夹具（可访问资源清单结果构造） ==========

    private static ResourceListResult present(List<GrantFact> retained, List<PresentationEntry> presentation,
                                              List<EffectiveOperationEntry> effective, Map<Integer, String> typeCodes) {
        return new ResourceListResult("list-exec", LocalDateTime.now(), CollectionStatus.PRESENT, retained,
            presentation, effective, Descriptions.empty(), typeCodes);
    }

    private static ResourceListResult noRole() {
        return new ResourceListResult("list-exec", LocalDateTime.now(), CollectionStatus.NO_ROLE, List.of(),
            List.of(), List.of(), Descriptions.empty(), Map.of());
    }

    private ResourceListRequest capturedListRequest() {
        ArgumentCaptor<ResourceListRequest> captor = ArgumentCaptor.forClass(ResourceListRequest.class);
        verify(scopes).listAccessibleResources(captor.capture());
        return captor.getValue();
    }

    private PermViewFilter capturedFilter() {
        ArgumentCaptor<PermViewFilter> captor = ArgumentCaptor.forClass(PermViewFilter.class);
        verify(permViewAssembler).assemble(eq(1L), any(ResourceListResult.class), captor.capture());
        return captor.getValue();
    }
}
