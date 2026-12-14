package cn.ac.fage.accessmesh.access.resource.service.domain.impl;

import cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport;
import cn.ac.fage.accessmesh.access.resource.dto.RequiredPermission;
import cn.ac.fage.accessmesh.access.resource.entity.ResourceApiMapping;
import cn.ac.fage.accessmesh.access.resource.entity.ResourceEntity;
import cn.ac.fage.accessmesh.access.resource.entity.ServiceConfig;
import cn.ac.fage.accessmesh.access.resource.enums.ApiMappingSource;
import cn.ac.fage.accessmesh.access.resource.mapper.ResourceApiMappingMapper;
import cn.ac.fage.accessmesh.access.resource.mapper.ResourceEntityMapper;
import cn.ac.fage.accessmesh.access.resource.mapper.ServiceConfigMapper;
import cn.ac.fage.accessmesh.access.resource.service.domain.ApiMappingWriteDomainService.Write;
import cn.ac.fage.accessmesh.access.type.entity.OperationPermission;
import cn.ac.fage.accessmesh.access.type.entity.TypeDefinition;
import cn.ac.fage.accessmesh.access.type.service.domain.OperationPermissionDomainService;
import cn.ac.fage.accessmesh.access.type.service.domain.TypeDefinitionDomainService;
import cn.ac.fage.accessmesh.common.exception.BizException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ApiMappingWriteDomainServiceImplTest {
    @Mock ResourceApiMappingMapper mappings;
    @Mock ResourceEntityMapper resources;
    @Mock ServiceConfigMapper services;
    @Mock TypeDefinitionDomainService types;
    @Mock OperationPermissionDomainService operations;
    @Mock TreeWriteLockSupport locks;
    ApiMappingWriteDomainServiceImpl writer;

    @BeforeEach
    void setup() {
        writer = new ApiMappingWriteDomainServiceImpl(mappings, resources, services, types, operations, locks);
        ServiceConfig service = new ServiceConfig();
        service.setStatus(1);
        lenient().when(services.selectByTenantAndServiceCode(1L, "svc-a")).thenReturn(service);
        lenient().when(types.selectByTenantAndTypeKey(1L, "resource_type"))
            .thenReturn(List.of(type("API", 1), type("REPORT", 2)));
        lenient().when(resources.selectValidByIds(1L, Set.of(10L))).thenReturn(List.of(resource(1)));
        lenient().when(operations.selectByTenantAndResourceTypes(1L, Set.of(2)))
            .thenReturn(List.of(operation(21L, 2, "VIEW")));
    }

    @Test
    void should_persistResolvedOperationAndOwnSource_whenRequirementIsValid() {
        ResourceApiMapping row = mapping(null, null);
        writer.saveAll(1L, "svc-a", ApiMappingSource.SERVICE_SYNC,
            List.of(new Write(row, new RequiredPermission("REPORT", "VIEW"))));
        assertThat(row.getRequiredOperationId()).isEqualTo(21L);
        assertThat(row.getMaintainSource()).isEqualTo("SERVICE_SYNC");
        verify(mappings).insert(row);
    }


    @Test
    void should_requireBusinessOperation_whenMappingIsSaved() {
        ServiceConfig config = new ServiceConfig();
        when(services.selectByTenantAndServiceCode(1L, "svc-a")).thenReturn(config);
        assertThatThrownBy(() -> writer.saveAll(1L, "svc-a", ApiMappingSource.MANUAL,
            List.of(new Write(mapping(null, null), null)))).isInstanceOf(BizException.class);
        verify(mappings, never()).insert(any(ResourceApiMapping.class));
    }

    @Test
    void should_rejectMissingServiceConfig_whenCreatingMapping() {
        when(services.selectByTenantAndServiceCode(1L, "svc-a")).thenReturn(null);
        assertThatThrownBy(() -> writer.saveAll(1L, "svc-a", ApiMappingSource.MANUAL,
            List.of(new Write(mapping(null, null), new RequiredPermission("REPORT", "VIEW")))))
            .isInstanceOfSatisfying(BizException.class, e -> {
                assertThat(e.getErrorCode()).isEqualTo(20071);
                assertThat(e.getMessage()).contains("服务未登记");
            });
        verify(mappings, never()).insert(any(ResourceApiMapping.class));
    }

    @Test
    void should_rejectWholeBatchBeforeWriting_whenAnyOperationIsUnknown() {
        assertThatThrownBy(() -> writer.saveAll(1L, "svc-a", ApiMappingSource.MANUAL, List.of(
            new Write(mapping(null, null), new RequiredPermission("REPORT", "VIEW")),
            new Write(mapping(null, null), new RequiredPermission("REPORT", "MISSING")))))
            .isInstanceOf(BizException.class);
        verify(mappings, never()).insert(any(ResourceApiMapping.class));
    }

    @Test
    void should_rejectNonApiRegistration_whenResourceHasBusinessType() {
        when(resources.selectValidByIds(1L, Set.of(10L))).thenReturn(List.of(resource(2)));
        assertThatThrownBy(() -> writer.saveAll(1L, "svc-a", ApiMappingSource.MANUAL,
            List.of(new Write(mapping(null, null), new RequiredPermission("REPORT", "VIEW")))))
            .isInstanceOfSatisfying(BizException.class, e -> {
                assertThat(e.getErrorCode()).isEqualTo(20071);
                assertThat(e.getMessage()).contains("API 登记实体");
            });
        verify(mappings, never()).insert(any(ResourceApiMapping.class));
        verify(services, never()).incrementConfigGeneration(anyLong(), anyString());
    }

    @Test
    void should_rejectApiAccessRequirement_whenProvidedExplicitly() {
        when(operations.selectByTenantAndResourceTypes(1L, Set.of(1)))
            .thenReturn(List.of(operation(22L, 1, "ACCESS")));
        assertThatThrownBy(() -> writer.saveAll(1L, "svc-a", ApiMappingSource.MANUAL,
            List.of(new Write(mapping(null, null), new RequiredPermission("API", "ACCESS")))))
            .isInstanceOfSatisfying(BizException.class, e -> {
                assertThat(e.getErrorCode()).isEqualTo(20071);
                assertThat(e.getMessage()).contains("API 类型操作");
            });
        verify(mappings, never()).insert(any(ResourceApiMapping.class));
        verify(services, never()).incrementConfigGeneration(anyLong(), anyString());
    }

    @Test
    void should_rejectApiTypeRequirement_forAnyNonAccessOperation() {
        // T-ACCESS-062 后 API 授权全灭，API 类型任意操作作准入要求均恒无候选——写侧整类拒绝
        // （2026-09-28 拍板收窄）。旧实现只拒 API:ACCESS 组合，EXPORT 反例放行保存，本用例在其下失败
        when(operations.selectByTenantAndResourceTypes(1L, Set.of(1)))
            .thenReturn(List.of(operation(23L, 1, "EXPORT")));
        assertThatThrownBy(() -> writer.saveAll(1L, "svc-a", ApiMappingSource.MANUAL,
            List.of(new Write(mapping(null, null), new RequiredPermission("API", "EXPORT")))))
            .isInstanceOfSatisfying(BizException.class, e -> {
                assertThat(e.getErrorCode()).isEqualTo(20071);
                assertThat(e.getMessage()).contains("API 类型操作");
            });
        verify(mappings, never()).insert(any(ResourceApiMapping.class));
        verify(services, never()).incrementConfigGeneration(anyLong(), anyString());
    }

    @Test
    void should_rejectSourceConflict_whenSameRouteIsManuallyOwned() {
        when(mappings.selectByTenantAndServiceCode(1L, "svc-a"))
            .thenReturn(List.of(mapping(20L, "MANUAL")));
        assertThatThrownBy(() -> writer.saveAll(1L, "svc-a", ApiMappingSource.SERVICE_SYNC,
            List.of(new Write(mapping(null, null), new RequiredPermission("REPORT", "VIEW")))))
            .isInstanceOf(BizException.class);
        verify(mappings, never()).insert(any(ResourceApiMapping.class));
    }

    @Test
    void should_rejectCrossTenantResource_whenNoValidRegistrationWasFound() {
        when(resources.selectValidByIds(1L, Set.of(10L))).thenReturn(List.of());
        assertThatThrownBy(() -> writer.saveAll(1L, "svc-a", ApiMappingSource.MANUAL,
            List.of(new Write(mapping(null, null), new RequiredPermission("REPORT", "VIEW")))))
            .isInstanceOfSatisfying(BizException.class, e -> {
                assertThat(e.getErrorCode()).isEqualTo(20071);
                assertThat(e.getMessage()).contains("本租户有效的 API 登记实体");
            });
        verify(mappings, never()).insert(any(ResourceApiMapping.class));
    }

    @ParameterizedTest(name = "不受支持的路径模式：{0}")
    @ValueSource(strings = {
        // 段内通配与路径变量（两种匹配引擎下含义不完全相同）
        "/base/*/demo", "/base/{id}/demo", "/base/dem?",
        // 中间的 **，以及头部带通配的尾 /**
        "/base/**/demo", "/base/*/demo/**", "/base/**/**",
        // 根前缀的重复斜杠：与 /** 只差一个斜杠，但不是规范化形态，预编译后只命中根路径
        "//**",
        // 未规范化：尾斜杠、重复斜杠、矩阵参数、非保留字符未转义、相对路径
        "/base/demo/", "/base//demo", "/base/demo;x=1", "/base/报表", "base/demo"})
    void should_rejectUnsupportedPathPattern_beforeAnyWrite(String pathPattern) {
        // T-ACCESS-181：准入路由只认「规范化精确路径」与「规范化前缀 + /**」，其余写法在保存入口拒绝，
        // 不等路由表构建时才让整个服务失败（存量脏数据由读侧 20071 兜底）
        ResourceApiMapping row = mapping(null, null);
        row.setPathPattern(pathPattern);

        assertThatThrownBy(() -> writer.saveAll(1L, "svc-a", ApiMappingSource.MANUAL,
            List.of(new Write(row, new RequiredPermission("REPORT", "VIEW")))))
            .isInstanceOfSatisfying(BizException.class, e -> {
                assertThat(e.getErrorCode()).isEqualTo(20071);
                assertThat(e.getMessage()).contains(pathPattern);
            });
        verify(mappings, never()).insert(any(ResourceApiMapping.class));
        verify(services, never()).incrementConfigGeneration(anyLong(), anyString());
    }

    @ParameterizedTest(name = "受支持的路径模式：{0}")
    @ValueSource(strings = {"/base/demo", "/base/demo/export", "/", "/**", "/base/**", "/base/%E6%8A%A5%E8%A1%A8/**"})
    void should_saveExactAndTrailingDoubleStarPatterns(String pathPattern) {
        ResourceApiMapping row = mapping(null, null);
        row.setPathPattern(pathPattern);

        writer.saveAll(1L, "svc-a", ApiMappingSource.MANUAL,
            List.of(new Write(row, new RequiredPermission("REPORT", "VIEW"))));

        verify(mappings).insert(row);
    }

    @Test
    void should_rejectDisablingAlone_whenStoredPatternIsNotSupported() {
        // 升级前存下的不合规写法：只传 enabled:false 停用同样被拒——保存入口对请求里的每一行都校验，
        // 与同入口的其它校验一致；要停用须在同一次请求里改掉路径（下一个用例），或删除该行
        when(mappings.selectByTenantAndServiceCode(1L, "svc-a"))
            .thenReturn(List.of(storedUnsupportedMapping()));
        when(operations.selectValidByIds(1L, Set.of(21L))).thenReturn(List.of(operation(21L, 2, "VIEW")));
        ResourceApiMapping disable = storedUnsupportedMapping();
        disable.setEnabled(false);

        assertThatThrownBy(() -> writer.saveAll(1L, "svc-a", ApiMappingSource.MANUAL, List.of(new Write(disable, null))))
            .isInstanceOfSatisfying(BizException.class, e -> {
                assertThat(e.getErrorCode()).isEqualTo(20071);
                assertThat(e.getMessage()).contains("/base/*/demo");
            });
        verify(mappings, never()).update(any(ResourceApiMapping.class));
        verify(services, never()).incrementConfigGeneration(anyLong(), anyString());
    }

    @Test
    void should_allowDisabling_whenUnsupportedPatternIsCorrectedInTheSameRequest() {
        when(mappings.selectByTenantAndServiceCode(1L, "svc-a"))
            .thenReturn(List.of(storedUnsupportedMapping()));
        when(operations.selectValidByIds(1L, Set.of(21L))).thenReturn(List.of(operation(21L, 2, "VIEW")));
        ResourceApiMapping disable = storedUnsupportedMapping();
        disable.setPathPattern("/base/demo/export");
        disable.setEnabled(false);

        writer.saveAll(1L, "svc-a", ApiMappingSource.MANUAL, List.of(new Write(disable, null)));

        verify(mappings).update(any(ResourceApiMapping.class));
        verify(services).incrementConfigGeneration(1L, "svc-a");
    }

    /** 库里一条升级前存下的手工映射：路径模式是现行规则不支持的写法。 */
    private ResourceApiMapping storedUnsupportedMapping() {
        ResourceApiMapping row = mapping(20L, "MANUAL");
        row.setPathPattern("/base/*/demo");
        row.setRequiredOperationId(21L);
        return row;
    }

    private ResourceApiMapping mapping(Long id, String source) {
        ResourceApiMapping row = new ResourceApiMapping();
        row.setId(id);
        row.setTenantId(1L);
        row.setServiceCode("svc-a");
        row.setResourceEntityId(10L);
        row.setHttpMethod("GET");
        row.setPathPattern("/base/demo");
        row.setMaintainSource(source);
        row.setEnabled(true);
        return row;
    }

    private ResourceEntity resource(int type) {
        ResourceEntity row = new ResourceEntity();
        row.setId(10L);
        row.setTenantId(1L);
        row.setResourceType(type);
        row.setStatus(1);
        return row;
    }

    private TypeDefinition type(String code, int value) {
        TypeDefinition row = new TypeDefinition();
        row.setTypeCode(code);
        row.setTypeValue(value);
        return row;
    }

    private OperationPermission operation(long id, int type, String code) {
        OperationPermission row = new OperationPermission();
        row.setId(id);
        row.setResourceType(type);
        row.setCode(code);
        return row;
    }
}
