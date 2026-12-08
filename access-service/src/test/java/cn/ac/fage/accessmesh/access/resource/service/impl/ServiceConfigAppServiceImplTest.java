package cn.ac.fage.accessmesh.access.resource.service.impl;

import tools.jackson.databind.json.JsonMapper;

import cn.ac.fage.accessmesh.access.engine.constant.OperationCode;
import cn.ac.fage.accessmesh.access.resource.dto.req.ServiceConfigReq;
import cn.ac.fage.accessmesh.access.resource.dto.resp.ApiMappingResp;
import cn.ac.fage.accessmesh.access.resource.dto.resp.ServiceConfigResp;
import cn.ac.fage.accessmesh.access.resource.entity.ResourceApiMapping;
import cn.ac.fage.accessmesh.access.resource.entity.ServiceConfig;
import cn.ac.fage.accessmesh.access.type.enums.ResourceTypeCode;
import cn.ac.fage.accessmesh.access.resource.mapper.ResourceApiMappingMapper;
import cn.ac.fage.accessmesh.access.resource.mapper.ServiceConfigMapper;
import cn.ac.fage.accessmesh.access.resource.service.domain.ServiceConfigDomainService;
import cn.ac.fage.accessmesh.access.resource.service.domain.impl.ServiceConfigDomainServiceImpl;
import cn.ac.fage.accessmesh.access.resource.service.ResourceManageAppService;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceSyncHandler;
import cn.ac.fage.accessmesh.access.sync.guard.SyncTypeGuard;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.access.engine.query.QueryGate;
import cn.ac.fage.accessmesh.access.infrastructure.util.OperatorContext;
import org.mockito.MockedStatic;
import static org.mockito.Mockito.mockStatic;
import cn.ac.fage.accessmesh.common.exception.BizException;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ServiceConfigAppServiceImplTest {

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {0, 2, -1})
    void shouldRejectDisablingBuiltInService_beforeWriting(int disabledStatus) {
        mockManagePermission();
        BizException error = assertThrows(BizException.class, () -> service.saveServiceConfig(1L,
            new ServiceConfigReq("access-service", "管理服务", null, null, disabledStatus, null, null, null, null), 100L));
        assertEquals(20044, error.getErrorCode());
        verify(serviceConfigMapper, never()).insert(any());
        verify(serviceConfigMapper, never()).update(any(ServiceConfig.class));
    }

    @Test
    void shouldRejectWholeBatch_whenDeletingBuiltInService() {
        mockManagePermission();
        ServiceConfig ordinary = new ServiceConfig();
        ordinary.setId(1L);
        ordinary.setServiceCode("example-service");
        ServiceConfig builtIn = new ServiceConfig();
        builtIn.setId(2L);
        builtIn.setServiceCode("access-service");
        when(serviceConfigMapper.lockValidByIds(eq(1L), any())).thenReturn(List.of(ordinary, builtIn));
        BizException error = assertThrows(BizException.class,
            () -> service.deleteServiceConfigsByIds(1L, List.of(1L, 2L), 100L));
        assertEquals(20044, error.getErrorCode());
        verify(serviceConfigMapper, never()).softDeleteBatch(any(), any(), any());
    }

    @Test
    void should_saveTrustedModeAndMarkService_whenModeChanges() {
        when(engine.hasPermissionByCode(any(), any(), any(), any(), any())).thenReturn(true);
        ServiceConfig existing = new ServiceConfig();
        existing.setServiceCode("my-service");
        when(serviceConfigMapper.selectByTenantAndServiceCode(1L, "my-service")).thenReturn(existing);
        cn.ac.fage.accessmesh.access.infrastructure.PermissionChangeContext.bindIfAbsent();
        try {
            var result = service.saveServiceConfig(1L,
                new ServiceConfigReq("my-service", "MyService", null, null, null, null, null, null, null), 100L);
            assertEquals(java.util.Set.of("my-service"),
                cn.ac.fage.accessmesh.access.infrastructure.PermissionChangeContext.snapshot().serviceCodes());
        } finally {
            cn.ac.fage.accessmesh.access.infrastructure.PermissionChangeContext.clear();
        }
    }

    @Mock private ServiceConfigMapper serviceConfigMapper;
    @Mock private cn.ac.fage.accessmesh.access.infrastructure.credential.service.domain.ServiceCredentialDomainService serviceCredentials;
    @Mock private QueryGate engine;
    @Mock private ResourceApiMappingMapper resourceApiMappingMapper;
    @Mock private ResourceSyncHandler resourceSyncHandler;
    @Mock private TypeResolutionService typeResolutionService;
    @Mock private ResourceManageAppService resourceManageAppService;
    @Mock private cn.ac.fage.accessmesh.access.resource.service.domain.ResourceDeletionDomainService resourceDeletion;

    private ServiceConfigAppServiceImpl service;

    @BeforeEach
    void setUp() {
        // 真实 SyncTypeGuard（validateSyncTypesExtra 不依赖 mapper）：保存边界结构校验真实生效
        //（guard 依赖的 ServiceConfigDomainService 用真实实现包 mock mapper——域服务零逻辑纯委托）
        service = new ServiceConfigAppServiceImpl(serviceConfigMapper, engine, resourceApiMappingMapper,
                new SyncTypeGuard(new ServiceConfigDomainServiceImpl(serviceConfigMapper), JsonMapper.builder().configureForJackson2().build()),
                resourceSyncHandler, typeResolutionService, resourceManageAppService, org.mockito.Mockito.mock(cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport.class), serviceCredentials,
            resourceDeletion);
    }

    /**
     * 首次创建服务配置场景：serviceCode 尚无对应资源实体，
     * 权限校验使用类型级 MANAGE（resourceCode=null）。
     */
    @Test
    void shouldSaveServiceConfigWhenPermissionGranted() {
        when(engine.hasPermissionByCode(eq(1L), eq(100L),
            eq(ResourceTypeCode.SERVICE), eq((String) null), eq(OperationCode.MANAGE)))
            .thenReturn(true);
        when(serviceConfigMapper.selectByTenantAndServiceCode(1L, "my-service")).thenReturn(null);

        ServiceConfigReq req = new ServiceConfigReq("my-service", "MyService", "/api", "desc", 1, null, null, null, null);
        ServiceConfigResp result = service.saveServiceConfig(1L, req, 100L);

        ArgumentCaptor<ServiceConfig> captor = ArgumentCaptor.forClass(ServiceConfig.class);
        verify(serviceConfigMapper).insert(captor.capture());
        ServiceConfig inserted = captor.getValue();

        assertNotNull(result);
        assertEquals("my-service", inserted.getServiceCode());
        // T-PERM-027：Resp 透出 updatedAt（§7.7），与落库实体一致
        assertEquals(inserted.getUpdatedAt(), result.updatedAt());
    }

    @Test
    void shouldThrowWhenSaveServiceConfigPermissionDenied() {
        when(engine.hasPermissionByCode(eq(1L), eq(100L),
            eq(ResourceTypeCode.SERVICE), eq((String) null), eq(OperationCode.MANAGE)))
            .thenReturn(false);

        ServiceConfigReq req = new ServiceConfigReq("my-service", "MyService", "/api", "desc", 1, null, null, null, null);
        assertThrows(SecurityException.class, () -> service.saveServiceConfig(1L, req, 100L));
    }

    @Test
    void shouldReject_whenSyncTypesNotObject() {
        mockManagePermission();

        // 结构校验在查询/写入前抛错（不 stub select——校验先于 DB 访问）
        ServiceConfigReq req = new ServiceConfigReq("my-service", "MyService", "/api", "desc", 1,
            "{\"syncTypes\": \"EMP\"}", null, null, null);

        BizException ex = assertThrows(BizException.class, () -> service.saveServiceConfig(1L, req, 100L));
        assertEquals(20044, ex.getErrorCode());
        verify(serviceConfigMapper, never()).insert(any());
    }

    @Test
    void shouldReject_whenSyncTypeCategoryNotArray() {
        mockManagePermission();

        // 合法 JSON 但错误结构（分类为字符串而非数组）——保存时必须拒绝，避免运行时空白名单
        ServiceConfigReq req = new ServiceConfigReq("my-service", "MyService", "/api", "desc", 1,
            "{\"syncTypes\": {\"subjectTypeCodes\": \"EMP\"}}", null, null, null);

        assertThrows(BizException.class, () -> service.saveServiceConfig(1L, req, 100L));
        verify(serviceConfigMapper, never()).insert(any());
    }

    @Test
    void shouldReject_whenSyncTypeEntryBlankOrNonString() {
        mockManagePermission();

        assertThrows(BizException.class, () -> service.saveServiceConfig(1L,
            new ServiceConfigReq("my-service", "MyService", "/api", "desc", 1,
                "{\"syncTypes\": {\"subjectTypeCodes\": [\"  \"]}}", null, null, null), 100L));
        assertThrows(BizException.class, () -> service.saveServiceConfig(1L,
            new ServiceConfigReq("my-service", "MyService", "/api", "desc", 1,
                "{\"syncTypes\": {\"roleTypeCodes\": [123]}}", null, null, null), 100L));
        verify(serviceConfigMapper, never()).insert(any());
    }

    @Test
    void shouldReject_whenSyncTypeUnknownField() {
        mockManagePermission();

        // 拼写错误字段（subjectTypesCode）与多余字段必须拒绝，防止错误结构保存后解释为空白名单
        assertThrows(BizException.class, () -> service.saveServiceConfig(1L,
            new ServiceConfigReq("my-service", "MyService", "/api", "desc", 1,
                "{\"syncTypes\": {\"subjectTypesCode\": [\"EMP\"]}}", null, null, null), 100L));
        assertThrows(BizException.class, () -> service.saveServiceConfig(1L,
            new ServiceConfigReq("my-service", "MyService", "/api", "desc", 1,
                "{\"syncTypes\": {\"subjectTypeCodes\": [\"EMP\"], \"extra\": \"x\"}}", null, null, null), 100L));
        verify(serviceConfigMapper, never()).insert(any());
    }

    @Test
    void shouldAccept_whenSyncTypesWellFormed() {
        mockManagePermission();
        when(serviceConfigMapper.selectByTenantAndServiceCode(1L, "my-service")).thenReturn(null);

        ServiceConfigReq req = new ServiceConfigReq("my-service", "MyService", "/api", "desc", 1,
            "{\"syncTypes\": {\"subjectTypeCodes\": [\"EMP\"], \"roleTypeCodes\": [\"TEAM_ROLE\"],"
                + " \"sourceTypes\": [\"HR_MEMBER\"]}}", null, null, null);

        ServiceConfigResp result = service.saveServiceConfig(1L, req, 100L);

        assertNotNull(result);
        verify(serviceConfigMapper).insert(any());
    }

    @Test
    void shouldAccept_whenExtraWithoutSyncTypes() {
        mockManagePermission();
        when(serviceConfigMapper.selectByTenantAndServiceCode(1L, "my-service")).thenReturn(null);

        ServiceConfigReq req = new ServiceConfigReq("my-service", "MyService", "/api", "desc", 1,
            "{\"region\": \"CN\"}", null, null, null);

        ServiceConfigResp result = service.saveServiceConfig(1L, req, 100L);

        assertNotNull(result);
        verify(serviceConfigMapper).insert(any());
    }

    // ========== T-PERM-027：删除级联清理（§7.2 设计定案） ==========

    @Test
    @DisplayName("删除服务：同事务级联软删全部映射（含 MANUAL）+ SERVICE_SYNC 孤立资源清理")
    void shouldCascadeDeleteMappingsAndSyncedResourcesOnRemove() {
        mockManagePermission();

        ServiceConfig config = new ServiceConfig();
        config.setId(10L);
        config.setTenantId(1L);
        config.setServiceCode("svc-a");
        when(serviceConfigMapper.lockValidByIds(eq(1L), any())).thenReturn(List.of(config));

        ResourceApiMapping syncMapping = mapping(301L, "svc-a");
        ResourceApiMapping manualMapping = mapping(302L, "svc-a");
        when(resourceApiMappingMapper.selectValidByServiceCodes(1L, Set.of("svc-a")))
            .thenReturn(List.of(syncMapping, manualMapping));

        when(typeResolutionService.resolveTypeValue(1L, "resource_type", ResourceTypeCode.API)).thenReturn(3);
        when(resourceSyncHandler.cleanupServiceOwnedResources(1L, Set.of("svc-a"), 3)).thenReturn(1);

        service.deleteServiceConfigsByIds(1L, List.of(10L), 100L);

        // 服务行软删
        verify(serviceConfigMapper).softDeleteBatch(eq(1L), eq(List.of(10L)), any(LocalDateTime.class));
        // 全部映射软删（含 MANUAL，一次批量，非逐条）
        verify(resourceApiMappingMapper).softDeleteBatch(eq(1L), eq(List.of(301L, 302L)), any(LocalDateTime.class));
        // SERVICE_SYNC 孤立资源清理走领域处理器（FULL diff 同边界）；随后清理该服务的依赖发布足迹
        //（manifest 状态、依赖声明、编译图）——资源先级联，重算在最终图上执行（T-ACCESS-171）
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(resourceSyncHandler, resourceDeletion);
        order.verify(resourceSyncHandler).cleanupServiceOwnedResources(1L, Set.of("svc-a"), 3);
        order.verify(resourceDeletion).deleteServiceDependencies(1L, Set.of("svc-a"));
    }

    @Test
    @DisplayName("删除服务：API 类型值缺失时跳过资源清理（不抛错，映射级联仍执行）")
    void shouldSkipResourceCleanupWhenApiTypeMissing() {
        mockManagePermission();

        ServiceConfig config = new ServiceConfig();
        config.setId(11L);
        config.setTenantId(1L);
        config.setServiceCode("svc-b");
        when(serviceConfigMapper.lockValidByIds(eq(1L), any())).thenReturn(List.of(config));
        when(resourceApiMappingMapper.selectValidByServiceCodes(1L, Set.of("svc-b"))).thenReturn(List.of());
        when(typeResolutionService.resolveTypeValue(1L, "resource_type", ResourceTypeCode.API)).thenReturn(null);

        assertDoesNotThrow(() -> service.deleteServiceConfigsByIds(1L, List.of(11L), 100L));

        verify(resourceApiMappingMapper, never()).softDeleteBatch(anyLong(), any(), any());
        verify(resourceSyncHandler, never()).cleanupServiceOwnedResources(anyLong(), any(), any());
        // 依赖发布足迹的清理不依赖 API 类型值
        verify(resourceDeletion).deleteServiceDependencies(1L, Set.of("svc-b"));
    }

    @Test
    @DisplayName("listServiceApis 委托 ResourceManageAppService.listApiMappings（同层复用，门禁/补全单点）")
    void shouldDelegateListServiceApisToMappingList() {
        ApiMappingResp resp = new ApiMappingResp(1L, 1L, 100L, "svc-a", "POST", "/api/x",
            0, true, null, null, null, "res:x", "资源X", "API", "SERVICE_SYNC", null);
        when(resourceManageAppService.listApiMappings(1L, null, "svc-a")).thenReturn(List.of(resp));

        List<ApiMappingResp> result = service.listServiceApis(1L, "svc-a");

        assertEquals(1, result.size());
        assertEquals("res:x", result.get(0).resourceCode());
        assertEquals("SERVICE_SYNC", result.get(0).maintainSource());
    }

    private ResourceApiMapping mapping(Long id, String serviceCode) {
        ResourceApiMapping mapping = new ResourceApiMapping();
        mapping.setId(id);
        mapping.setTenantId(1L);
        mapping.setResourceEntityId(1000L + id);
        mapping.setServiceCode(serviceCode);
        mapping.setHttpMethod("POST");
        mapping.setPathPattern("/api/" + id);
        mapping.setMatchOrder(0);
        mapping.setEnabled(true);
        return mapping;
    }

    // ===== T-ACCESS-052 服务目录实例准入 =====

    @Test
    void listServiceConfigs_instanceGrantee_seesOnlyVisibleServices() {
        ServiceConfig svcA = config(1L, "svc-a");
        ServiceConfig svcB = config(2L, "svc-b");
        when(serviceConfigMapper.selectByTenantId(1L)).thenReturn(List.of(svcA, svcB));
        try (MockedStatic<OperatorContext> op = mockStatic(OperatorContext.class)) {
            op.when(OperatorContext::getOperatorId).thenReturn(100L);
            // 类型级 VIEW 拒；实例批量判定仅 svc-b 被拒（持 svc-a 实例授权）
            when(engine.hasPermissionByCode(eq(1L), eq(100L),
                eq(ResourceTypeCode.SERVICE), eq((String) null), eq(OperationCode.VIEW)))
                .thenReturn(false);
            when(engine.getDeniedResourceCodes(eq(1L), eq(100L), eq(ResourceTypeCode.SERVICE),
                any(), eq(OperationCode.VIEW)))
                .thenReturn(Set.of("svc-b"));

            List<ServiceConfigResp> result = service.listServiceConfigs(1L);

            assertEquals(1, result.size());
            assertEquals("svc-a", result.get(0).serviceCode());
        }
    }

    @Test
    void listServiceConfigs_instanceGrantee_allDenied_throws403() {
        when(serviceConfigMapper.selectByTenantId(1L)).thenReturn(List.of(config(1L, "svc-a")));
        try (MockedStatic<OperatorContext> op = mockStatic(OperatorContext.class)) {
            op.when(OperatorContext::getOperatorId).thenReturn(100L);
            when(engine.hasPermissionByCode(eq(1L), eq(100L),
                eq(ResourceTypeCode.SERVICE), eq((String) null), eq(OperationCode.VIEW)))
                .thenReturn(false);
            when(engine.getDeniedResourceCodes(eq(1L), eq(100L), eq(ResourceTypeCode.SERVICE),
                any(), eq(OperationCode.VIEW)))
                .thenReturn(Set.of("svc-a"));

            assertThrows(SecurityException.class, () -> service.listServiceConfigs(1L));
        }
    }

    @Test
    void listServiceConfigs_typeLevelGrantee_getsAllServices() {
        when(serviceConfigMapper.selectByTenantId(1L)).thenReturn(
            List.of(config(1L, "svc-a"), config(2L, "svc-b")));
        try (MockedStatic<OperatorContext> op = mockStatic(OperatorContext.class)) {
            op.when(OperatorContext::getOperatorId).thenReturn(100L);
            when(engine.hasPermissionByCode(eq(1L), eq(100L),
                eq(ResourceTypeCode.SERVICE), eq((String) null), eq(OperationCode.VIEW)))
                .thenReturn(true);

            List<ServiceConfigResp> result = service.listServiceConfigs(1L);

            // 类型级保留全量语义；不触发实例批量判定
            assertEquals(2, result.size());
            verify(engine, never()).getDeniedResourceCodes(anyLong(), anyLong(), any(), any(), any());
        }
    }

    private ServiceConfig config(Long id, String serviceCode) {
        ServiceConfig c = new ServiceConfig();
        c.setId(id);
        c.setTenantId(1L);
        c.setServiceCode(serviceCode);
        c.setName(serviceCode);
        c.setStatus(1);
        return c;
    }

    private void mockManagePermission() {
        when(engine.hasPermissionByCode(eq(1L), eq(100L),
            eq(ResourceTypeCode.SERVICE), eq((String) null), eq(OperationCode.MANAGE)))
            .thenReturn(true);
    }
}
