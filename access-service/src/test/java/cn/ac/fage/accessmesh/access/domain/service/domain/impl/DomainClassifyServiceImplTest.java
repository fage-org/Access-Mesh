package cn.ac.fage.accessmesh.access.domain.service.domain.impl;

import cn.ac.fage.accessmesh.access.domain.entity.BizDomain;
import cn.ac.fage.accessmesh.access.domain.entity.BizDomainResourceType;
import cn.ac.fage.accessmesh.access.domain.enums.DomainQueryMode;
import cn.ac.fage.accessmesh.access.domain.mapper.BizDomainMapper;
import cn.ac.fage.accessmesh.access.domain.mapper.BizDomainResourceTypeMapper;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.access.type.entity.TypeDefinition;
import cn.ac.fage.accessmesh.access.type.service.domain.TypeDefinitionDomainService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 业务域分类服务单测（T-ACCESS-169：结构化 {@code biz_domain.classification_declared} 与
 * {@code biz_domain_resource_type}，移除 {@code DOMAIN_ONLY}/{@code matchesTypeCode}/{@code getClassifiedTypeCodes}）。
 */
@ExtendWith(MockitoExtension.class)
class DomainClassifyServiceImplTest {

    @Mock private BizDomainMapper bizDomainMapper;
    @Mock private BizDomainResourceTypeMapper bizDomainResourceTypeMapper;
    @Mock private TypeDefinitionDomainService typeDefinitionDomainService;
    @Mock private TypeResolutionService typeResolutionService;

    private DomainClassifyServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new DomainClassifyServiceImpl(
            bizDomainMapper,
            bizDomainResourceTypeMapper,
            typeDefinitionDomainService,
            typeResolutionService
        );
    }

    @Test
    void shouldFallbackToGlobalDomainAndResolveOverlapDeterministicallyByIdAsc() {
        BizDomain opsDomain = domain(20L, 1L, false, "OPS", true);
        BizDomain hrDomain = domain(10L, 1L, false, "HR", true);
        BizDomain globalDomain = domain(99L, 1L, true, "GLOBAL", false);

        when(typeDefinitionDomainService.selectByTenantAndTypeKey(1L, "resource_type")).thenReturn(List.of(
            typeDefinition(101L, "MENU"),
            typeDefinition(102L, "API")
        ));
        // 故意乱序返回，服务必须按 biz_domain.id ASC 确定性归属（10 < 20 → MENU 归 HR）
        when(bizDomainMapper.selectNonGlobalByTenant(1L)).thenReturn(List.of(opsDomain, hrDomain));
        when(bizDomainResourceTypeMapper.selectByTenantId(1L)).thenReturn(List.of(
            mapping(20L, 101L),
            mapping(10L, 101L)
        ));
        when(bizDomainMapper.selectGlobalByTenant(1L)).thenReturn(globalDomain);

        // 大小写标准化匹配（键保留原输入形态）
        assertEquals(Map.of("menu", 10L, "API", 99L),
            service.findDomainIdsByTypeCodes(1L, Set.of("menu", "API")));
    }

    @Test
    void shouldNotFallbackToGlobalDomainWhenGlobalClassificationDeclaredAndTypeUnclaimed() {
        BizDomain opsDomain = domain(10L, 1L, false, "OPS", true);
        BizDomain globalDomain = domain(99L, 1L, true, "GLOBAL", true);

        when(typeDefinitionDomainService.selectByTenantAndTypeKey(1L, "resource_type")).thenReturn(List.of(
            typeDefinition(101L, "MENU"),
            typeDefinition(102L, "API"),
            typeDefinition(103L, "CONDITION")
        ));
        when(bizDomainMapper.selectNonGlobalByTenant(1L)).thenReturn(List.of(opsDomain));
        when(bizDomainResourceTypeMapper.selectByTenantId(1L)).thenReturn(List.of(
            mapping(10L, 101L),
            mapping(99L, 102L)
        ));
        when(bizDomainMapper.selectGlobalByTenant(1L)).thenReturn(globalDomain);

        Map<String, Long> resolved = service.findDomainIdsByTypeCodes(1L, Set.of("MENU", "API", "CONDITION"));
        assertEquals(Map.of("MENU", 10L, "API", 99L), resolved);
        assertFalse(resolved.containsKey("CONDITION"));
    }

    @Test
    void shouldPreloadCoveredTypeCodesWhenGlobalDomainDeclaredWithSubset() {
        BizDomain opsDomain = domain(10L, 1L, false, "OPS", true);
        BizDomain globalDomain = domain(99L, 1L, true, "GLOBAL", true);

        when(typeResolutionService.resolveDomainId(1L, "OPS")).thenReturn(10L);
        when(bizDomainMapper.selectValidById(10L, 1L)).thenReturn(opsDomain);
        when(bizDomainMapper.selectGlobalByTenant(1L)).thenReturn(globalDomain);
        when(typeDefinitionDomainService.selectByTenantAndTypeKey(1L, "resource_type")).thenReturn(List.of(
            typeDefinition(101L, "MENU"),
            typeDefinition(102L, "BUTTON"),
            typeDefinition(103L, "API"),
            typeDefinition(104L, "CONDITION")
        ));
        when(bizDomainResourceTypeMapper.selectByTenantId(1L)).thenReturn(List.of(
            mapping(10L, 101L),
            mapping(99L, 103L)
        ));

        Set<String> covered = service.preloadCoveredTypeCodes(1L, DomainQueryMode.GLOBAL_PLUS, "OPS");
        assertEquals(Set.of("MENU", "API"), covered);
        assertFalse(covered.contains("CONDITION"));
    }

    @Test
    void shouldRespectGlobalExplicitEmptySetWhenClassificationDeclaredTrueAndNoMappings() {
        BizDomain opsDomain = domain(10L, 1L, false, "OPS", true);
        BizDomain globalDomain = domain(99L, 1L, true, "GLOBAL", true);

        when(typeResolutionService.resolveDomainId(1L, "OPS")).thenReturn(10L);
        when(bizDomainMapper.selectValidById(10L, 1L)).thenReturn(opsDomain);
        when(bizDomainMapper.selectGlobalByTenant(1L)).thenReturn(globalDomain);
        when(typeDefinitionDomainService.selectByTenantAndTypeKey(1L, "resource_type")).thenReturn(List.of(
            typeDefinition(101L, "MENU"),
            typeDefinition(102L, "API")
        ));
        when(bizDomainResourceTypeMapper.selectByTenantId(1L)).thenReturn(List.of(
            mapping(10L, 101L)
        ));

        Set<String> covered = service.preloadCoveredTypeCodes(1L, DomainQueryMode.GLOBAL_PLUS, "OPS");
        assertEquals(Set.of("MENU"), covered);
    }

    @Test
    void shouldUseDynamicComplementWhenGlobalDomainUndeclared() {
        BizDomain opsDomain = domain(10L, 1L, false, "OPS", true);
        BizDomain hrDomain = domain(20L, 1L, false, "HR", true);
        BizDomain globalDomain = domain(99L, 1L, true, "GLOBAL", false);

        when(typeResolutionService.resolveDomainId(1L, "OPS")).thenReturn(10L);
        when(bizDomainMapper.selectValidById(10L, 1L)).thenReturn(opsDomain);
        when(bizDomainMapper.selectGlobalByTenant(1L)).thenReturn(globalDomain);
        when(bizDomainMapper.selectNonGlobalByTenant(1L)).thenReturn(List.of(opsDomain, hrDomain));
        when(typeDefinitionDomainService.selectByTenantAndTypeKey(1L, "resource_type")).thenReturn(List.of(
            typeDefinition(101L, "MENU"),
            typeDefinition(102L, "BUTTON"),
            typeDefinition(103L, "API")
        ));
        when(bizDomainResourceTypeMapper.selectByTenantId(1L)).thenReturn(List.of(
            mapping(10L, 101L),
            mapping(20L, 102L)
        ));

        Set<String> covered = service.preloadCoveredTypeCodes(1L, DomainQueryMode.GLOBAL_PLUS, "OPS");
        verify(bizDomainResourceTypeMapper, times(1)).selectByTenantId(1L);
        assertEquals(Set.of("MENU", "API"), covered);
    }

    @Test
    void shouldHandleQueryingGlobalDomainItselfDeclaredAndUndeclared() {
        BizDomain opsDomain = domain(10L, 1L, false, "OPS", true);
        BizDomain globalDeclared = domain(99L, 1L, true, "GLOBAL", true);

        when(typeResolutionService.resolveDomainId(1L, "GLOBAL")).thenReturn(99L);
        when(bizDomainMapper.selectValidById(99L, 1L)).thenReturn(globalDeclared);
        when(typeDefinitionDomainService.selectByTenantAndTypeKey(1L, "resource_type")).thenReturn(List.of(
            typeDefinition(101L, "MENU"),
            typeDefinition(102L, "API")
        ));
        when(bizDomainResourceTypeMapper.selectByTenantId(1L)).thenReturn(List.of(mapping(99L, 102L)));

        assertEquals(Set.of("API"),
            service.preloadCoveredTypeCodes(1L, DomainQueryMode.GLOBAL_PLUS, "GLOBAL"));

        BizDomain globalUndeclared = domain(99L, 1L, true, "GLOBAL", false);
        when(bizDomainMapper.selectValidById(99L, 1L)).thenReturn(globalUndeclared);
        when(bizDomainMapper.selectNonGlobalByTenant(1L)).thenReturn(List.of(opsDomain));
        when(bizDomainResourceTypeMapper.selectByTenantId(1L)).thenReturn(List.of(mapping(10L, 101L)));

        assertEquals(Set.of("API"),
            service.preloadCoveredTypeCodes(1L, DomainQueryMode.GLOBAL_PLUS, "GLOBAL"));
    }

    @Test
    void shouldHandleAllModeBlankDomainAndUnknownDomain() {
        when(typeResolutionService.resolveDomainId(1L, "NOPE")).thenReturn(null);
        when(typeDefinitionDomainService.selectByTenantAndTypeKey(1L, "resource_type")).thenReturn(List.of(
            typeDefinition(101L, "menu"),
            typeDefinition(102L, "API")
        ));

        assertEquals(Set.of("MENU", "API"),
            service.preloadCoveredTypeCodes(1L, DomainQueryMode.ALL, null));
        assertEquals(Set.of("MENU", "API"),
            service.preloadCoveredTypeCodes(1L, DomainQueryMode.GLOBAL_PLUS, ""));
        assertTrue(service.preloadCoveredTypeCodes(1L, DomainQueryMode.GLOBAL_PLUS, "NOPE").isEmpty());
    }

    @Test
    void shouldHandleTenantWithoutGlobalDomain() {
        BizDomain opsDomain = domain(10L, 1L, false, "OPS", true);
        BizDomain hrDomain = domain(20L, 1L, false, "HR", true);

        when(typeResolutionService.resolveDomainId(1L, "OPS")).thenReturn(10L);
        when(bizDomainMapper.selectValidById(10L, 1L)).thenReturn(opsDomain);
        when(bizDomainMapper.selectGlobalByTenant(1L)).thenReturn(null);
        when(bizDomainMapper.selectNonGlobalByTenant(1L)).thenReturn(List.of(opsDomain, hrDomain));
        when(typeDefinitionDomainService.selectByTenantAndTypeKey(1L, "resource_type")).thenReturn(List.of(
            typeDefinition(101L, "MENU"),
            typeDefinition(102L, "BUTTON"),
            typeDefinition(103L, "API")
        ));
        when(bizDomainResourceTypeMapper.selectByTenantId(1L)).thenReturn(List.of(
            mapping(10L, 101L),
            mapping(20L, 102L)
        ));

        // 无全局域时：反查仅返回已命中非全局域，未认领类型不入结果（不空指针）
        assertEquals(Map.of("MENU", 10L),
            service.findDomainIdsByTypeCodes(1L, Set.of("MENU", "API")));
        // GLOBAL_PLUS 兜底：全局范围按未认领补集计算，返回 OPS 自身 ∪ 未认领补集
        assertEquals(Set.of("MENU", "API"),
            service.preloadCoveredTypeCodes(1L, DomainQueryMode.GLOBAL_PLUS, "OPS"));
    }

    private BizDomain domain(Long id, Long tenantId, boolean global, String code, boolean declared) {
        BizDomain domain = new BizDomain();
        domain.setId(id);
        domain.setTenantId(tenantId);
        domain.setGlobal(global);
        domain.setCode(code);
        domain.setClassificationDeclared(declared);
        return domain;
    }

    private BizDomainResourceType mapping(Long bizDomainId, Long resourceTypeId) {
        BizDomainResourceType row = new BizDomainResourceType();
        row.setTenantId(1L);
        row.setBizDomainId(bizDomainId);
        row.setResourceTypeId(resourceTypeId);
        return row;
    }

    private TypeDefinition typeDefinition(Long id, String typeCode) {
        TypeDefinition typeDefinition = new TypeDefinition();
        typeDefinition.setId(id);
        typeDefinition.setTenantId(1L);
        typeDefinition.setTypeKey("resource_type");
        typeDefinition.setTypeCode(typeCode);
        return typeDefinition;
    }
}
