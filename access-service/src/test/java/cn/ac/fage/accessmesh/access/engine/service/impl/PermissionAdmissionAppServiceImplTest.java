package cn.ac.fage.accessmesh.access.engine.service.impl;

import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.access.engine.executor.AdmissionCandidatesRequest;
import cn.ac.fage.accessmesh.access.engine.executor.AdmissionCheckRequest;
import cn.ac.fage.accessmesh.access.engine.executor.AdmissionCheckResult;
import cn.ac.fage.accessmesh.access.engine.executor.AdmissionExecutor;
import cn.ac.fage.accessmesh.access.engine.executor.AdmissionCandidatesResult;
import cn.ac.fage.accessmesh.access.engine.kernel.EngineLimits;
import cn.ac.fage.accessmesh.access.engine.kernel.TypeOperation;
import cn.ac.fage.accessmesh.access.engine.kernel.User;
import cn.ac.fage.accessmesh.access.engine.util.InterfaceAdmissionSnapshotAssembler;
import cn.ac.fage.accessmesh.access.engine.util.InterfaceAdmissionSnapshotAssembler.RouteRequirement;
import cn.ac.fage.accessmesh.access.resource.entity.ResourceApiMapping;
import cn.ac.fage.accessmesh.access.resource.entity.ServiceConfig;
import cn.ac.fage.accessmesh.access.resource.mapper.ResourceApiMappingMapper;
import cn.ac.fage.accessmesh.access.resource.mapper.ServiceConfigMapper;
import cn.ac.fage.accessmesh.access.type.entity.OperationPermission;
import cn.ac.fage.accessmesh.access.type.mapper.OperationPermissionMapper;
import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.ac.fage.accessmesh.common.exception.SystemException;
import cn.ac.fage.accessmesh.perm.common.dto.req.InterfaceAdmissionCandidatesReq;
import cn.ac.fage.accessmesh.perm.common.dto.req.InterfaceAdmissionReq;
import cn.ac.fage.accessmesh.perm.common.dto.req.InterfaceAdmissionRoutesReq;
import cn.ac.fage.accessmesh.perm.common.dto.resp.AdmissionRequirement;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp.OperationCandidateEntry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 两层快照构建与在线判定的回归锁（T-ACCESS-059 / T-ACCESS-181）。
 * <p>
 * 快照构建部分锁定终校验（构建期停用的代次保护完备面）：代次自一致比对只覆盖「首次代次读之后」的变更，
 * 入口校验与首次代次读之间停用会使代次前后一致、但服务已不适用——终校验（独立 selectAuthState
 * 强制落库复读）必须在返回前确认仍在启用。路由表与候选两层各自成锁。
 * </p>
 * <p>
 * 在线判定部分用真实装配器：路由选取按「方法＋规范化路径」经共享路由表完成，矩阵参数、尾斜杠与
 * 百分号转义的写法得到与规范写法相同的命中集合（不会绕开精确路由落到较弱的通配路由上）；
 * 目录检查限于当前命中的路由。
 * </p>
 */
class PermissionAdmissionAppServiceImplTest {

    private static final Long TENANT = 1L;
    private static final String SERVICE = "svc-a";
    private static final InterfaceAdmissionCandidatesReq CANDIDATES_REQ =
        new InterfaceAdmissionCandidatesReq("LOCAL_USER", "1", SERVICE);
    private static final InterfaceAdmissionRoutesReq ROUTES_REQ = new InterfaceAdmissionRoutesReq(SERVICE);

    private final AdmissionExecutor admissions = mock(AdmissionExecutor.class);
    private final TypeResolutionService typeResolutionService = mock(TypeResolutionService.class);
    private final ResourceApiMappingMapper apiMappingMapper = mock(ResourceApiMappingMapper.class);
    private final ServiceConfigMapper serviceConfigMapper = mock(ServiceConfigMapper.class);
    private final InterfaceAdmissionSnapshotAssembler snapshotAssembler = mock(InterfaceAdmissionSnapshotAssembler.class);
    private final OperationPermissionMapper operationPermissionMapper = mock(OperationPermissionMapper.class);
    private final PermissionAdmissionAppServiceImpl admission = new PermissionAdmissionAppServiceImpl(
        admissions, typeResolutionService, apiMappingMapper, serviceConfigMapper, snapshotAssembler);

    private static ServiceConfig enabledConfig() {
        ServiceConfig config = new ServiceConfig();
        config.setStatus(1);
        config.setConfigGeneration(5L);
        return config;
    }

    @Nested
    class RoutesSnapshotBuild {

        private final List<RouteRequirement> routes = List.of(new RouteRequirement("GET", "/api/a", null));

        @BeforeEach
        void setUp() {
            when(serviceConfigMapper.selectByTenantAndServiceCode(TENANT, SERVICE)).thenReturn(enabledConfig());
            when(apiMappingMapper.selectEnabledByServiceCode(TENANT, SERVICE)).thenReturn(List.of());
            when(snapshotAssembler.resolveRouteRequirements(anyLong(), anyList())).thenReturn(routes);
        }

        @Test
        @DisplayName("稳定且终校验通过 → 按当前代次组装路由表，构建必经路径模式校验")
        void stableAndAuthStateHolds_returnsRoutes() {
            when(serviceConfigMapper.selectConfigGeneration(TENANT, SERVICE)).thenReturn(5L);
            when(serviceConfigMapper.selectAuthState(TENANT, SERVICE)).thenReturn(enabledConfig());

            admission.interfaceAdmissionRoutes(TENANT, ROUTES_REQ);

            verify(snapshotAssembler).compileRouteTable(routes);
            verify(snapshotAssembler).assembleRoutes(eq(TENANT), eq(SERVICE), eq(5L), any(LocalDateTime.class),
                any(LocalDateTime.class), eq(routes));
        }

        @Test
        @DisplayName("构建后代次稳定但已停用 → 终校验按停用语义返回空路由表（与入口停用同口径）")
        void disabledBeforeGenerationRead_finalCheckReturnsEmptyRoutes() {
            when(serviceConfigMapper.selectConfigGeneration(TENANT, SERVICE)).thenReturn(5L);
            ServiceConfig disabled = enabledConfig();
            disabled.setStatus(0);
            when(serviceConfigMapper.selectAuthState(TENANT, SERVICE)).thenReturn(disabled);

            admission.interfaceAdmissionRoutes(TENANT, ROUTES_REQ);

            verify(snapshotAssembler).assembleRoutes(eq(TENANT), eq(SERVICE), eq(5L), any(), any(), eq(List.of()));
        }

        @Test
        @DisplayName("重试轮发现代次改变 → 重建；每轮都以终校验收口（重试不沿用入口旧状态）")
        void generationChangeTriggersRetry_thenFinalCheckGoverns() {
            when(serviceConfigMapper.selectConfigGeneration(TENANT, SERVICE)).thenReturn(5L, 6L, 6L, 6L);
            // 第一轮：代次 5→6 重建；第二轮：代次 6 稳定但已停用 → 空路由表
            ServiceConfig disabled = enabledConfig();
            disabled.setStatus(0);
            when(serviceConfigMapper.selectAuthState(TENANT, SERVICE)).thenReturn(disabled);

            admission.interfaceAdmissionRoutes(TENANT, ROUTES_REQ);

            // 两轮各读两次代次；第二轮终校验决定空路由表（不返回第一轮基于旧代次的结果）
            verify(serviceConfigMapper, times(4)).selectConfigGeneration(TENANT, SERVICE);
            verify(snapshotAssembler).assembleRoutes(eq(TENANT), eq(SERVICE), eq(6L), any(), any(), eq(List.of()));
        }

        @Test
        @DisplayName("代次持续变更达重试上限 → 技术故障失败关闭")
        void generationNeverStable_failsClosed() {
            when(serviceConfigMapper.selectConfigGeneration(TENANT, SERVICE)).thenReturn(1L, 2L, 3L, 4L, 5L, 6L, 7L);

            assertThatThrownBy(() -> admission.interfaceAdmissionRoutes(TENANT, ROUTES_REQ))
                .isInstanceOf(SystemException.class);
            verify(snapshotAssembler, never()).assembleRoutes(any(), any(), anyLong(), any(), any(), any());
        }

        @Test
        @DisplayName("构建期间服务登记被删除 → 重试后代次读不到，终校验按未登记语义返回空路由表（代次取 0，不是读不到时的 -1）")
        void serviceDeletedDuringBuild_finalCheckReturnsEmptyRoutesWithUnregisteredGeneration() {
            // 第一轮：首次代次读 5，登记随后被删除，复读读不到（按 -1 参与比较）→ 代次改变，重建
            // 第二轮：两次都读不到（-1 = -1），终校验确认登记已不存在
            when(serviceConfigMapper.selectConfigGeneration(TENANT, SERVICE)).thenReturn(5L, null, null, null);
            when(serviceConfigMapper.selectAuthState(TENANT, SERVICE)).thenReturn(null);

            admission.interfaceAdmissionRoutes(TENANT, ROUTES_REQ);

            verify(serviceConfigMapper, times(4)).selectConfigGeneration(TENANT, SERVICE);
            verify(snapshotAssembler).assembleRoutes(eq(TENANT), eq(SERVICE), eq(0L), any(), any(), eq(List.of()));
        }

        @Test
        @DisplayName("入口即未登记或停用 → 空路由表成功快照（未登记代次取 0），不进入构建")
        void unregisteredOrDisabledService_returnsEmptyRoutes() {
            when(serviceConfigMapper.selectByTenantAndServiceCode(TENANT, SERVICE)).thenReturn(null);
            admission.interfaceAdmissionRoutes(TENANT, ROUTES_REQ);
            verify(snapshotAssembler).assembleRoutes(eq(TENANT), eq(SERVICE), eq(0L), any(), any(), eq(List.of()));

            ServiceConfig disabled = enabledConfig();
            disabled.setStatus(0);
            when(serviceConfigMapper.selectByTenantAndServiceCode(TENANT, SERVICE)).thenReturn(disabled);
            admission.interfaceAdmissionRoutes(TENANT, ROUTES_REQ);
            verify(snapshotAssembler).assembleRoutes(eq(TENANT), eq(SERVICE), eq(5L), any(), any(), eq(List.of()));

            verify(apiMappingMapper, never()).selectEnabledByServiceCode(anyLong(), any());
        }
    }

    @Nested
    class CandidatesSnapshotBuild {

        private final TypeOperation view = new TypeOperation("REPORT", "VIEW");
        private final List<RouteRequirement> routes = List.of(
            new RouteRequirement("GET", "/api/a", new AdmissionRequirement("REPORT", "VIEW")));
        private final List<OperationCandidateEntry> candidates = List.of(
            new OperationCandidateEntry("REPORT", "VIEW", null, true, "ALL", "UNCONDITIONAL", null));

        @BeforeEach
        void setUp() {
            when(serviceConfigMapper.selectByTenantAndServiceCode(TENANT, SERVICE)).thenReturn(enabledConfig());
            when(typeResolutionService.resolveUserId(TENANT, CANDIDATES_REQ.subjectTypeCode(),
                CANDIDATES_REQ.subjectExternalId())).thenReturn(1L);
            when(apiMappingMapper.selectEnabledByServiceCode(TENANT, SERVICE)).thenReturn(List.of());
            when(snapshotAssembler.resolveRouteRequirements(anyLong(), anyList())).thenReturn(routes);
            when(snapshotAssembler.projectCandidates(any(), any())).thenReturn(candidates);
            when(admissions.collectCandidates(any())).thenReturn(
                new AdmissionCandidatesResult("exec", LocalDateTime.now(), Map.of(), Map.of()));
        }

        @Test
        @DisplayName("稳定且终校验通过 → 按当前主体与路由表全部去重要求收集候选，再组装候选快照")
        void stableAndAuthStateHolds_returnsCandidates() {
            when(serviceConfigMapper.selectConfigGeneration(TENANT, SERVICE)).thenReturn(5L);
            when(serviceConfigMapper.selectAuthState(TENANT, SERVICE)).thenReturn(enabledConfig());

            admission.interfaceAdmissionCandidates(TENANT, CANDIDATES_REQ);

            ArgumentCaptor<AdmissionCandidatesRequest> request = ArgumentCaptor.forClass(AdmissionCandidatesRequest.class);
            verify(admissions).collectCandidates(request.capture());
            assertThat(request.getValue().tenantId()).isEqualTo(1L);
            assertThat(request.getValue().subject()).isEqualTo(new User(1L));
            assertThat(request.getValue().requirements()).containsExactly(view);
            verify(snapshotAssembler).assembleCandidates(eq(TENANT), eq(CANDIDATES_REQ), any(LocalDateTime.class),
                any(LocalDateTime.class), eq(candidates));
        }

        @Test
        @DisplayName("入口即未登记或停用 → 空候选成功快照，不解析主体也不进入构建")
        void unregisteredOrDisabledService_returnsEmptyCandidates() {
            when(serviceConfigMapper.selectByTenantAndServiceCode(TENANT, SERVICE)).thenReturn(null);
            admission.interfaceAdmissionCandidates(TENANT, CANDIDATES_REQ);

            ServiceConfig disabled = enabledConfig();
            disabled.setStatus(0);
            when(serviceConfigMapper.selectByTenantAndServiceCode(TENANT, SERVICE)).thenReturn(disabled);
            admission.interfaceAdmissionCandidates(TENANT, CANDIDATES_REQ);

            verify(snapshotAssembler, times(2)).assembleCandidates(eq(TENANT), eq(CANDIDATES_REQ), any(), any(),
                eq(List.of()));
            verify(typeResolutionService, never()).resolveUserId(anyLong(), any(), any());
            verify(apiMappingMapper, never()).selectEnabledByServiceCode(anyLong(), any());
        }

        @Test
        @DisplayName("构建后代次稳定但已停用 → 终校验按停用语义返回空候选（与入口停用同口径）")
        void disabledBeforeGenerationRead_finalCheckReturnsEmptyCandidates() {
            when(serviceConfigMapper.selectConfigGeneration(TENANT, SERVICE)).thenReturn(5L);
            ServiceConfig disabled = enabledConfig();
            disabled.setStatus(0);
            when(serviceConfigMapper.selectAuthState(TENANT, SERVICE)).thenReturn(disabled);

            admission.interfaceAdmissionCandidates(TENANT, CANDIDATES_REQ);

            verify(snapshotAssembler).assembleCandidates(eq(TENANT), eq(CANDIDATES_REQ), any(), any(), eq(List.of()));
        }

        @Test
        @DisplayName("重试轮发现代次改变 → 重建；每轮都以终校验收口（候选随路由要求集合投影，路由变更同样作废）")
        void generationChangeTriggersRetry_thenFinalCheckGoverns() {
            when(serviceConfigMapper.selectConfigGeneration(TENANT, SERVICE)).thenReturn(5L, 6L, 6L, 6L);
            ServiceConfig disabled = enabledConfig();
            disabled.setStatus(0);
            when(serviceConfigMapper.selectAuthState(TENANT, SERVICE)).thenReturn(disabled);

            admission.interfaceAdmissionCandidates(TENANT, CANDIDATES_REQ);

            verify(serviceConfigMapper, times(4)).selectConfigGeneration(TENANT, SERVICE);
            verify(snapshotAssembler).assembleCandidates(eq(TENANT), eq(CANDIDATES_REQ), any(), any(), eq(List.of()));
        }

        @Test
        @DisplayName("代次持续变更达重试上限 → 技术故障失败关闭")
        void generationNeverStable_failsClosed() {
            when(serviceConfigMapper.selectConfigGeneration(TENANT, SERVICE)).thenReturn(1L, 2L, 3L, 4L, 5L, 6L, 7L);

            assertThatThrownBy(() -> admission.interfaceAdmissionCandidates(TENANT, CANDIDATES_REQ))
                .isInstanceOf(SystemException.class);
        }

        @Test
        @DisplayName("主体未知 → 空候选快照，不收集候选")
        void unknownSubject_returnsEmptyCandidates() {
            when(typeResolutionService.resolveUserId(TENANT, "LOCAL_USER", "1")).thenReturn(null);
            when(serviceConfigMapper.selectConfigGeneration(TENANT, SERVICE)).thenReturn(5L);
            when(serviceConfigMapper.selectAuthState(TENANT, SERVICE)).thenReturn(enabledConfig());

            admission.interfaceAdmissionCandidates(TENANT, CANDIDATES_REQ);

            verify(snapshotAssembler).assembleCandidates(eq(TENANT), eq(CANDIDATES_REQ), any(), any(), eq(List.of()));
            verify(admissions, never()).collectCandidates(any());
        }
    }

    @Nested
    class OnlineRouteMatching {

        private final InterfaceAdmissionSnapshotAssembler realAssembler = new InterfaceAdmissionSnapshotAssembler(
            operationPermissionMapper, typeResolutionService, JsonMapper.builder().configureForJackson2()
                .findAndAddModules().build(), EngineLimits.unlimited(), ZoneOffset.UTC);
        private final PermissionAdmissionAppServiceImpl online = new PermissionAdmissionAppServiceImpl(
            admissions, typeResolutionService, apiMappingMapper, serviceConfigMapper, realAssembler);
        private final TypeOperation view = new TypeOperation("REPORT", "VIEW");
        private final TypeOperation export = new TypeOperation("REPORT", "EXPORT");

        private ResourceApiMapping mapping(String pathPattern, Long requiredOperationId) {
            ResourceApiMapping mapping = new ResourceApiMapping();
            mapping.setHttpMethod("POST");
            mapping.setPathPattern(pathPattern);
            mapping.setRequiredOperationId(requiredOperationId);
            return mapping;
        }

        private OperationPermission operation(long id, String code) {
            OperationPermission operation = new OperationPermission();
            operation.setId(id);
            operation.setResourceType(3);
            operation.setCode(code);
            return operation;
        }

        private void givenService(ResourceApiMapping... mappings) {
            when(serviceConfigMapper.selectByTenantAndServiceCode(TENANT, SERVICE)).thenReturn(enabledConfig());
            when(typeResolutionService.resolveUserId(TENANT, "LOCAL_USER", "1")).thenReturn(1L);
            when(apiMappingMapper.selectForInterfaceCheck(TENANT, SERVICE, "POST")).thenReturn(List.of(mappings));
            when(operationPermissionMapper.selectValidByIds(eq(TENANT), any()))
                .thenReturn(List.of(operation(11L, "VIEW"), operation(12L, "EXPORT")));
            when(typeResolutionService.batchResolveTypeCodes(eq(TENANT), eq("resource_type"), any()))
                .thenReturn(Map.of(3, "REPORT"));
            when(admissions.checkAdmission(any())).thenReturn(
                new AdmissionCheckResult("exec", LocalDateTime.now(), true, null));
        }

        /** 在线判定交给引擎的要求；无命中时引擎不会被调用，此处断言失败。 */
        private TypeOperation requirementOf(String path) {
            online.interfaceAdmission(TENANT,
                new InterfaceAdmissionReq("LOCAL_USER", "1", SERVICE, "POST", path, Map.of()));
            ArgumentCaptor<AdmissionCheckRequest> captor = ArgumentCaptor.forClass(AdmissionCheckRequest.class);
            verify(admissions, atLeastOnce()).checkAdmission(captor.capture());
            return captor.getValue().requirement();
        }

        /** 在线判定抛出的业务异常；正常返回时为 null。 */
        private BizException faultOf(String path) {
            return catchThrowableOfType(() -> online.interfaceAdmission(TENANT,
                new InterfaceAdmissionReq("LOCAL_USER", "1", SERVICE, "POST", path, Map.of())), BizException.class);
        }

        @ParameterizedTest(name = "精确路由的写法变体：{0}")
        @ValueSource(strings = {"/api/example/report/export;x=1", "/api/example/report/export/",
            "/api/example/report/%65xport"})
        @DisplayName("精确路由的写法变体（矩阵参数、尾斜杠、百分号转义）仍命中精确路由")
        void reachesTheExactRoute_whenPathIsWrittenAsVariant(String path) {
            givenService(mapping("/api/example/report/export", 12L));

            assertThat(requirementOf(path)).as(path).isEqualTo(export);
        }

        @ParameterizedTest(name = "路径写法变体：{0}")
        @ValueSource(strings = {"/api/example/report/export;x=1", "/api/example/report/export/",
            "/api/example/report/%65xport"})
        @DisplayName("变体与规范写法取到同一命中集合：同时命中要求不同的通配与精确 → 20070，不会只按较弱的通配路由放行")
        void variantAndCanonicalPathReachTheSameMatchSet(String path) {
            givenService(mapping("/api/example/report/**", 11L), mapping("/api/example/report/export", 12L));

            assertThat(faultOf("/api/example/report/export").getErrorCode()).isEqualTo(20070);
            assertThat(faultOf(path).getErrorCode()).as(path).isEqualTo(20070);
            verify(admissions, never()).checkAdmission(any());
        }

        @ParameterizedTest(name = "通配路由下的路径：{0}")
        @ValueSource(strings = {"/api/example/report", "/api/example/report/list", "/api/example/report/list;x=1"})
        @DisplayName("通配路由覆盖基础路径与子路径（含带矩阵参数的写法）")
        void resolvesTheWildcardRoute_forBasePathAndChildren(String path) {
            givenService(mapping("/api/example/report/**", 11L));

            assertThat(requirementOf(path)).as(path).isEqualTo(view);
        }

        @Test
        @DisplayName("精确与通配同时命中且要求相同 → 去重为一次判定")
        void dedupesSameRequirement_whenExactAndWildcardBothMatch() {
            givenService(mapping("/api/example/report/**", 11L), mapping("/api/example/report/list", 11L));

            assertThat(requirementOf("/api/example/report/list")).isEqualTo(view);
            verify(admissions, times(1)).checkAdmission(any());
        }

        @Test
        @DisplayName("无注册匹配 → 无注册拒绝，不评估任何要求")
        void returnsNotRegistered_whenNoRouteMatches() {
            givenService(mapping("/api/example/report/**", 11L));

            assertThat(online.interfaceAdmission(TENANT,
                new InterfaceAdmissionReq("LOCAL_USER", "1", SERVICE, "POST", "/api/example/other", Map.of())).decision())
                .isEqualTo("DENY");
            verify(admissions, never()).checkAdmission(any());
        }

        @ParameterizedTest(name = "无法规范化的请求路径：{0}")
        @ValueSource(strings = {"/api/example/report/../other", "api/example/report", "/api/example/report/%"})
        @DisplayName("请求路径无法规范化 → 按无注册拒绝，不进入路由匹配")
        void returnsNotRegistered_whenPathCannotBeNormalized(String path) {
            givenService(mapping("/api/example/report/**", 11L));

            assertThat(online.interfaceAdmission(TENANT,
                new InterfaceAdmissionReq("LOCAL_USER", "1", SERVICE, "POST", path, Map.of())).decision())
                .as(path).isEqualTo("DENY");
            verify(admissions, never()).checkAdmission(any());
        }

        @Test
        @DisplayName("与当前路径无关的映射损坏不牵连这次判定（目录检查限于当前命中的路由）")
        void ignoresBrokenMappingsThatTheRequestDoesNotHit() {
            // 第二条映射的操作引用悬空：请求没有命中它，不得因此把这次判定变成配置故障
            givenService(mapping("/api/example/report/list", 11L), mapping("/api/other", null));

            assertThat(requirementOf("/api/example/report/list")).isEqualTo(view);
            verify(operationPermissionMapper).selectValidByIds(TENANT, Set.of(11L));
        }

        @Test
        @DisplayName("精确与通配同时命中且要求不同 → 20070 配置故障，不挑较弱要求")
        void throwsAmbiguousRequirement_whenExactAndWildcardDiffer() {
            givenService(mapping("/api/example/report/**", 11L), mapping("/api/example/report/list", 12L));

            assertThat(faultOf("/api/example/report/list").getErrorCode()).isEqualTo(20070);
            verify(admissions, never()).checkAdmission(any());
        }

        @Test
        @DisplayName("不受支持的路径模式（中间的 **）→ 20071 配置故障，不猜测其意图")
        void throwsConfigFault_whenStoredPatternIsNotSupported() {
            givenService(mapping("/api/**/report", 11L));

            assertThat(faultOf("/a/report").getErrorCode()).isEqualTo(20071);
            verify(admissions, never()).checkAdmission(any());
        }
    }
}
