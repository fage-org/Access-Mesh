package cn.ac.fage.accessmesh.access.engine.service.impl;

import cn.ac.fage.accessmesh.perm.common.dto.req.QueryResourcesReq;
import cn.ac.fage.accessmesh.perm.common.dto.req.QueryScopesReq;
import cn.ac.fage.accessmesh.perm.common.enums.ScopeMode;
import cn.ac.fage.accessmesh.perm.common.dto.resp.QueryResourcesResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.QueryScopesResp;
import cn.ac.fage.accessmesh.access.domain.service.domain.DomainClassifyService;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.access.engine.executor.ResourceListRequest;
import cn.ac.fage.accessmesh.access.engine.executor.ResourceListResult;
import cn.ac.fage.accessmesh.access.engine.executor.ScopeAndResourceExecutor;
import cn.ac.fage.accessmesh.access.engine.executor.ScopeGroup;
import cn.ac.fage.accessmesh.access.engine.executor.ScopeRequest;
import cn.ac.fage.accessmesh.access.engine.executor.ScopeResult;
import cn.ac.fage.accessmesh.access.engine.kernel.ByCode;
import cn.ac.fage.accessmesh.access.engine.kernel.CollectionStatus;
import cn.ac.fage.accessmesh.access.engine.kernel.Descriptions;
import cn.ac.fage.accessmesh.access.engine.kernel.GrantFact;
import cn.ac.fage.accessmesh.access.engine.kernel.OperationDefinition;
import cn.ac.fage.accessmesh.access.engine.kernel.ParentRequirement;
import cn.ac.fage.accessmesh.access.engine.kernel.PresentationExpansion;
import cn.ac.fage.accessmesh.access.engine.kernel.ReadMode;
import cn.ac.fage.accessmesh.access.engine.kernel.ResourceDescription;
import cn.ac.fage.accessmesh.access.engine.kernel.TypeOperation;
import cn.ac.fage.accessmesh.access.engine.kernel.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 权限查询应用服务测试类
 * <p>
 * T-PERM-090 / T-ACCESS-173：queryResources/queryScopes 全部交给范围与资源执行器。
 * 外部响应断言保留作回归锁，另锁适配层请求形状（主资源上下文、范围要求的退化组合归一、
 * 读取来源、展示展开方向映射）。四态投影与评估语义在执行器单测锁钉，本类 stub 执行器不作等价证据。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
class PermissionQueryAppServiceImplTest {

    private static final TypeOperation DEPT_VIEW = new TypeOperation("DEPT", "VIEW");
    private static final TypeOperation DEPT_UPDATE = new TypeOperation("DEPT", "UPDATE");

    @Mock private TypeResolutionService typeResolutionService;
    @Mock private DomainClassifyService domainClassifyService;
    @Mock private ScopeAndResourceExecutor scopes;

    private PermissionQueryAppServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new PermissionQueryAppServiceImpl(typeResolutionService, domainClassifyService, scopes);
    }

    // ===== queryScopes =====

    private static QueryScopesReq scopesRequest(List<String> types, List<String> operations) {
        return new QueryScopesReq("USER", "u-1", "MENU", "sys:user", "default",
            List.of("VIEW"), types, operations, "default", null, Map.of());
    }

    private void resolveUserAndParent() {
        when(typeResolutionService.resolveUserId(1L, "USER", "u-1")).thenReturn(10L);
        when(typeResolutionService.resolveResourceId(1L, "MENU", "sys:user", "default", null)).thenReturn(100L);
    }

    private static ScopeResult granted(List<String> matchedParentOperations, ScopeGroup... groups) {
        return new ScopeResult("scopes", LocalDateTime.now(), ScopeResult.ScopeStatus.GRANTED,
            matchedParentOperations, List.of(), List.of(), Descriptions.empty(), List.of(groups));
    }

    @Test
    void shouldProjectExecutorGroupsAndParentOperations_whenScopeQueryGranted() {
        resolveUserAndParent();
        when(scopes.queryScopes(any(ScopeRequest.class))).thenReturn(granted(List.of("VIEW"),
            new ScopeGroup(DEPT_VIEW, ScopeMode.INSTANCE,
                List.of(new ScopeGroup.ScopeItem("dept-a", "default", "部门A"))),
            new ScopeGroup(DEPT_UPDATE, ScopeMode.EMPTY, List.of())));

        QueryScopesResp resp = service.queryScopes(1L, scopesRequest(List.of("DEPT"), List.of("VIEW", "UPDATE")));

        assertNull(resp.reason());
        assertEquals(List.of("VIEW"), resp.matchedParentOperations());
        assertEquals(2, resp.scopeGroups().size());
        QueryScopesResp.ScopeGroup group = resp.scopeGroups().get(0);
        assertEquals("DEPT", group.resourceTypeCode());
        assertEquals("VIEW", group.operationCode());
        assertEquals(ScopeMode.INSTANCE, group.scopeMode());
        assertEquals(1, group.items().size());
        assertEquals("dept-a", group.items().get(0).resourceCode());
        assertEquals("部门A", group.items().get(0).resourceName());
        // 有覆盖但无可操作对象＝EMPTY（T-PERM-009 四态），不压成 DENIED
        assertEquals(ScopeMode.EMPTY, resp.scopeGroups().get(1).scopeMode());
        assertTrue(resp.scopeGroups().get(1).items().isEmpty());

        // 适配层请求形状锁：主资源上下文（编码轨）＋范围要求全组合＋两步同读快照（2026-12-09 拍板）
        ScopeRequest request = capturedScopeRequest();
        assertEquals(1L, request.tenantId());
        assertEquals(new User(10L), request.subject());
        assertEquals(new ParentRequirement("MENU", new ByCode("sys:user", "default", null), Set.of("VIEW")), request.parent());
        assertEquals(List.of(DEPT_VIEW, DEPT_UPDATE), request.requirements());
        assertEquals(ReadMode.CACHED_SNAPSHOT, request.readMode());
    }

    /** grok 外评 P1 修复锁的适配面：评估清空（raw 有行、retained 空）由执行器给 EMPTY，适配层照常透传父操作命中。 */
    @Test
    void shouldClassifyEmptyNotDeniedWhenEvaluationClearsScopeEntries() {
        resolveUserAndParent();
        GrantFact dataEntry = new GrantFact(501L, 200L, 2, 300L, 601L, false, null, 301L, true, null, "MANUAL");
        when(scopes.queryScopes(any(ScopeRequest.class))).thenReturn(new ScopeResult("scopes", LocalDateTime.now(),
            ScopeResult.ScopeStatus.GRANTED, List.of("VIEW"), List.of(dataEntry), List.of(), Descriptions.empty(),
            List.of(new ScopeGroup(DEPT_VIEW, ScopeMode.EMPTY, List.of()))));

        QueryScopesResp resp = service.queryScopes(1L, scopesRequest(List.of("DEPT"), List.of("VIEW")));

        assertNull(resp.reason(), "评估清空不是整体拒绝");
        assertEquals(1, resp.matchedParentOperations().size(), "父操作命中照常回传");
        assertEquals(ScopeMode.EMPTY, resp.scopeGroups().get(0).scopeMode(), "有覆盖但评估清空 = EMPTY（勿压 DENIED）");
    }

    @Test
    void shouldDenyWholeScope_whenParentGateOrSubjectShortCircuits() {
        resolveUserAndParent();
        when(scopes.queryScopes(any(ScopeRequest.class))).thenReturn(new ScopeResult("scopes", LocalDateTime.now(),
            ScopeResult.ScopeStatus.NO_PERMISSION, List.of(), List.of(), List.of(), Descriptions.empty(),
            List.of(ScopeGroup.denied(DEPT_VIEW), ScopeGroup.denied(DEPT_UPDATE))));

        QueryScopesResp resp = service.queryScopes(1L, scopesRequest(List.of("DEPT"), List.of("VIEW", "UPDATE")));

        assertEquals("NO_PERMISSION", resp.reason());
        assertTrue(resp.matchedParentOperations().isEmpty());
        assertEquals(2, resp.scopeGroups().size());
        assertEquals(List.of(ScopeMode.DENIED, ScopeMode.DENIED),
            resp.scopeGroups().stream().map(QueryScopesResp.ScopeGroup::scopeMode).toList());
    }

    @Test
    void queryScopesMustKeepPrecheckOrderAndDegeneratePairsAsDenied() {
        // 外层预检查保持：主体未解析 → USER_NOT_FOUND；父对象不存在 → OBJECT_KEY_NOT_FOUND；都不进执行器
        when(typeResolutionService.resolveUserId(1L, "USER", "ghost")).thenReturn(null);
        assertEquals("USER_NOT_FOUND", service.queryScopes(1L, new QueryScopesReq("USER", "ghost", "MENU", "sys:user", "default",
            List.of("VIEW"), List.of("DEPT"), List.of("VIEW"), "default", null, Map.of())).reason());
        when(typeResolutionService.resolveUserId(1L, "USER", "u-1")).thenReturn(10L);
        when(typeResolutionService.resolveResourceId(1L, "MENU", "ghost", "default", null)).thenReturn(null);
        assertEquals("OBJECT_KEY_NOT_FOUND", service.queryScopes(1L, new QueryScopesReq("USER", "u-1", "MENU", "ghost", "default",
            List.of("VIEW"), List.of("DEPT"), List.of("VIEW"), "default", null, Map.of())).reason());
        // 父操作集过滤 null 元素后为空＝主资源权限判定必不通过：整表拒绝，不进执行器
        assertEquals("NO_PERMISSION", service.queryScopes(1L, new QueryScopesReq("USER", "u-1", "MENU", "sys:user", "default",
            null, List.of("DEPT"), List.of("VIEW"), "default", null, Map.of())).reason());
        verify(scopes, never()).queryScopes(any());

        // 退化元素（null 类型/操作）不得进执行器结构拒绝：直接 DENIED 分组，执行器只见合法配对
        when(typeResolutionService.resolveResourceId(1L, "MENU", "sys:user", "default", null)).thenReturn(100L);
        when(scopes.queryScopes(any(ScopeRequest.class))).thenReturn(granted(List.of("VIEW"),
            new ScopeGroup(DEPT_VIEW, ScopeMode.INSTANCE, List.of(new ScopeGroup.ScopeItem("dept-a", "default", "部门A")))));

        QueryScopesResp degenerate = service.queryScopes(1L, new QueryScopesReq("USER", "u-1", "MENU", "sys:user", "default",
            List.of("VIEW"), Arrays.asList("DEPT", null), Arrays.asList("VIEW", null), "default", null, Map.of()));

        assertNull(degenerate.reason());
        assertEquals(4, degenerate.scopeGroups().size());
        assertEquals(ScopeMode.INSTANCE, degenerate.scopeGroups().get(0).scopeMode());
        assertEquals(ScopeMode.DENIED, degenerate.scopeGroups().get(1).scopeMode());
        assertEquals(ScopeMode.DENIED, degenerate.scopeGroups().get(2).scopeMode());
        assertEquals(ScopeMode.DENIED, degenerate.scopeGroups().get(3).scopeMode());
        assertEquals(List.of(DEPT_VIEW), capturedScopeRequest().requirements());
    }

    /**
     * claude 外评 P2 修复锁的适配面：请求里的重复范围码沿旧实现照常返回——执行器只收去重后的范围要求
     * （执行器请求拒绝重复），线格式仍按请求的类型×操作全组合逐项给出（重复项给重复分组）。
     */
    @Test
    void shouldKeepRequestOrderGroupsAndDeduplicateRequirements_whenScopeCodesRepeat() {
        resolveUserAndParent();
        when(scopes.queryScopes(any(ScopeRequest.class))).thenReturn(granted(List.of("VIEW"),
            new ScopeGroup(DEPT_VIEW, ScopeMode.INSTANCE, List.of(new ScopeGroup.ScopeItem("dept-a", "default", "部门A")))));

        QueryScopesResp repeated = service.queryScopes(1L,
            scopesRequest(List.of("DEPT", "DEPT"), List.of("VIEW", "VIEW")));

        assertNull(repeated.reason());
        assertEquals(List.of(DEPT_VIEW), capturedScopeRequest().requirements(), "执行器按去重后的范围要求判定");
        assertEquals(List.of("DEPT:VIEW:INSTANCE", "DEPT:VIEW:INSTANCE", "DEPT:VIEW:INSTANCE", "DEPT:VIEW:INSTANCE"),
            groupKeys(repeated), "线格式按请求的类型×操作全组合逐项给出");

        // 重复码与退化元素并存：分组仍按请求的类型序（外层）× 操作序（内层）逐项对齐
        QueryScopesResp mixed = service.queryScopes(1L, new QueryScopesReq("USER", "u-1", "MENU", "sys:user", "default",
            List.of("VIEW"), Arrays.asList("DEPT", "DEPT", null), List.of("VIEW", "VIEW"), "default", null, Map.of()));

        assertNull(mixed.reason());
        assertEquals(List.of("DEPT:VIEW:INSTANCE", "DEPT:VIEW:INSTANCE", "DEPT:VIEW:INSTANCE", "DEPT:VIEW:INSTANCE",
            "null:VIEW:DENIED", "null:VIEW:DENIED"), groupKeys(mixed));
        verify(scopes, times(2)).queryScopes(any(ScopeRequest.class));
    }

    private static List<String> groupKeys(QueryScopesResp resp) {
        return resp.scopeGroups().stream()
            .map(group -> group.resourceTypeCode() + ":" + group.operationCode() + ":" + group.scopeMode()).toList();
    }

    // ===== queryResources =====

    @Nested
    @MockitoSettings(strictness = Strictness.LENIENT)
    class QueryResourcesTests {

        private static final OperationDefinition REPORT_VIEW = new OperationDefinition(101L, 1, "VIEW", null, 1L,
            null, null, null, null, null, null, 0L, Set.of());

        private ResourceListResult listResult(List<GrantFact> retained, Map<Long, ResourceDescription> resources) {
            return new ResourceListResult("resources", LocalDateTime.now(), CollectionStatus.PRESENT, retained,
                List.of(), List.of(), new Descriptions(resources, Map.of(), Map.of(101L, REPORT_VIEW), Map.of(), Map.of()),
                Map.of(1, "REPORT"));
        }

        @Test
        void shouldReturnScopeAllEntryWhenUserHasScopeAllPermission() {
            lenient().when(typeResolutionService.resolveUserId(1L, "USER", "u-1")).thenReturn(10L);
            GrantFact scopeAllEntry = new GrantFact(401L, 20L, 1, null, 101L, true, null, null, false, null, "MANUAL");
            when(scopes.listAccessibleResources(any(ResourceListRequest.class))).thenReturn(listResult(List.of(scopeAllEntry), Map.of()));

            var resp = service.queryResources(1L, new QueryResourcesReq(
                "USER", "u-1", List.of("REPORT"), List.of("VIEW"), null, null, null, null, null));

            assertEquals(1, resp.items().size());
            assertEquals(ScopeMode.ALL, resp.items().get(0).scopeMode());
            assertEquals("REPORT", resp.items().get(0).resourceTypeCode());
            // 适配层请求形状锁：无树扩展开关 → 展示展开 NONE（判定与展示分离）
            ResourceListRequest request = capturedListRequest();
            assertEquals(PresentationExpansion.NONE, request.expansion());
            assertEquals(new User(10L), request.subject());
        }

        @Test
        void shouldExcludeDependentEntriesFromQueryResourcesItems() {
            // T-PERM-058：子权限行不进清单面——独立 INSTANCE 条目呈现会误导调用方
            // （子行实例 ≠ 独立可访问，其授权只在 query-scopes 主资源上下文内生效）
            lenient().when(typeResolutionService.resolveUserId(1L, "USER", "u-1")).thenReturn(10L);

            // 主行实例 200（dependOn=null）+ 子行实例 300（dependOn=501）
            GrantFact mainEntry = new GrantFact(401L, 20L, 1, 200L, 101L, false, null, null, false, null, "MANUAL");
            GrantFact dependentEntry = new GrantFact(402L, 20L, 1, 300L, 101L, false, null, null, false, 501L, "MANUAL");
            when(scopes.listAccessibleResources(any(ResourceListRequest.class))).thenReturn(listResult(
                List.of(mainEntry, dependentEntry),
                new LinkedHashMap<>(Map.of(200L, resource(200L, 1, "report:1", "default", "报表1"),
                    300L, resource(300L, 1, "city:gd", "default", "城市广东")))));

            var resp = service.queryResources(1L, new QueryResourcesReq(
                "USER", "u-1", List.of("REPORT"), List.of("VIEW"), null, null, null, null, null));

            // 旧实现：两条 INSTANCE 条目（子行误报独立可访问）
            assertEquals(1, resp.items().size(), "子权限行不得进清单面（旧实现独立 INSTANCE 条目误报）");
            assertEquals("report:1", resp.items().get(0).resourceCode());
        }

        @Test
        void queryResourcesMustMapTreeSwitchesToPresentationExpansion() {
            // includeChildren/includeInherited → CHILDREN/PARENTS/BOTH（展示面展开，判定不受影响）
            lenient().when(typeResolutionService.resolveUserId(1L, "USER", "u-1")).thenReturn(10L);
            GrantFact fact = new GrantFact(401L, 20L, 1, 200L, 101L, false, null, null, false, null, "MANUAL");
            when(scopes.listAccessibleResources(any(ResourceListRequest.class)))
                .thenReturn(listResult(List.of(fact), Map.of(200L, resource(200L, 1, "report:1", "default", "报表1"))));

            service.queryResources(1L, new QueryResourcesReq(
                "USER", "u-1", List.of("REPORT"), List.of("VIEW"), null, null, null, true, null));
            assertEquals(PresentationExpansion.CHILDREN, capturedListRequest().expansion());

            service.queryResources(1L, new QueryResourcesReq(
                "USER", "u-1", List.of("REPORT"), List.of("VIEW"), null, null, true, null, null));
            assertEquals(PresentationExpansion.PARENTS, capturedListRequest().expansion());

            service.queryResources(1L, new QueryResourcesReq(
                "USER", "u-1", List.of("REPORT"), List.of("VIEW"), null, null, true, true, null));
            assertEquals(PresentationExpansion.BOTH, capturedListRequest().expansion());
        }
    }

    // ===== helpers =====

    private ScopeRequest capturedScopeRequest() {
        ArgumentCaptor<ScopeRequest> captor = ArgumentCaptor.forClass(ScopeRequest.class);
        verify(scopes, atLeastOnce()).queryScopes(captor.capture());
        return captor.getValue();
    }

    private ResourceListRequest capturedListRequest() {
        ArgumentCaptor<ResourceListRequest> captor = ArgumentCaptor.forClass(ResourceListRequest.class);
        verify(scopes, atLeastOnce()).listAccessibleResources(captor.capture());
        return captor.getValue();
    }

    private static ResourceDescription resource(Long id, Integer type, String code, String codeType, String name) {
        return new ResourceDescription(id, type, code, codeType, name, null, null, null, null, null, null);
    }
}
