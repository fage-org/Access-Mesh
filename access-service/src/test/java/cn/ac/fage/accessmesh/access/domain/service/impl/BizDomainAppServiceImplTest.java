package cn.ac.fage.accessmesh.access.domain.service.impl;

import cn.ac.fage.accessmesh.access.domain.dto.req.BizDomainCreateReq;
import cn.ac.fage.accessmesh.access.domain.dto.req.BizDomainUpdateReq;
import cn.ac.fage.accessmesh.access.domain.dto.resp.BizDomainResp;
import cn.ac.fage.accessmesh.access.domain.entity.BizDomain;
import cn.ac.fage.accessmesh.access.domain.entity.BizDomainResourceType;
import cn.ac.fage.accessmesh.access.domain.mapper.BizDomainMapper;
import cn.ac.fage.accessmesh.access.domain.mapper.BizDomainResourceTypeMapper;
import cn.ac.fage.accessmesh.access.engine.query.QueryGate;
import cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.infrastructure.util.OperatorContext;
import cn.ac.fage.accessmesh.access.type.entity.TypeDefinition;
import cn.ac.fage.accessmesh.access.type.service.domain.TypeDefinitionDomainService;
import cn.ac.fage.accessmesh.common.exception.BizException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 业务域应用服务单测（T-ACCESS-169：以 {@code biz_domain.classification_declared} 与
 * {@code biz_domain_resource_type} 取代原 {@code domain_config(CLASSIFY)}）。
 */
@ExtendWith(MockitoExtension.class)
class BizDomainAppServiceImplTest {

    @Mock private BizDomainMapper bizDomainMapper;
    @Mock private BizDomainResourceTypeMapper bizDomainResourceTypeMapper;
    @Mock private TypeDefinitionDomainService typeDefinitionDomainService;
    @Mock private TreeWriteLockSupport treeWriteLockSupport;
    @Mock private QueryGate engine;

    private BizDomainAppServiceImpl service;

    @BeforeEach
    void setUp() {
        lenient().when(bizDomainMapper.selectByCodeForUpdate(any(), any()))
            .thenAnswer(call -> bizDomainMapper.selectByCode(call.getArgument(0), call.getArgument(1)));
        lenient().when(bizDomainResourceTypeMapper.selectByDomainIds(any(), anySet()))
            .thenReturn(List.of());

        service = new BizDomainAppServiceImpl(
            bizDomainMapper,
            bizDomainResourceTypeMapper,
            typeDefinitionDomainService,
            treeWriteLockSupport,
            engine
        );
    }

    private BizDomain entity(Long id, String code, boolean global) {
        BizDomain domain = new BizDomain();
        domain.setId(id);
        domain.setTenantId(1L);
        domain.setCode(code);
        domain.setName(code + " 域");
        domain.setGlobal(global);
        domain.setClassificationDeclared(false);
        return domain;
    }

    private TypeDefinition resourceType(Long id, String code) {
        TypeDefinition td = new TypeDefinition();
        td.setId(id);
        td.setTenantId(1L);
        td.setTypeKey("resource_type");
        td.setTypeCode(code);
        return td;
    }

    // ===== create =====

    @Test
    void shouldCreateBizDomainWhenPermissionGranted() {
        when(engine.hasPermissionByCode(eq(1L), eq(100L), any(), eq((String) null), any()))
            .thenReturn(true);
        when(bizDomainMapper.selectByCode(1L, "HR")).thenReturn(null);

        BizDomainCreateReq req = new BizDomainCreateReq("HR", "人力资源", "desc", null);
        BizDomainResp result = service.createBizDomain(1L, req, 100L);

        ArgumentCaptor<BizDomain> captor = ArgumentCaptor.forClass(BizDomain.class);
        verify(bizDomainMapper).insert(captor.capture());
        BizDomain inserted = captor.getValue();

        assertNotNull(result);
        assertEquals("HR", inserted.getCode());
        assertEquals("人力资源", inserted.getName());
        assertEquals(Boolean.FALSE, inserted.getGlobal());
        assertEquals(Boolean.FALSE, inserted.getClassificationDeclared());
        assertEquals(Boolean.FALSE, result.global());
        assertEquals(Boolean.FALSE, result.classificationDeclared());
        assertEquals(List.of(), result.resourceTypeCodes());
    }

    @Test
    void shouldCreateBizDomainWithClassifiedResourceTypesAndUppercaseNormalization() {
        when(engine.hasPermissionByCode(eq(1L), eq(100L), any(), eq((String) null), any()))
            .thenReturn(true);
        when(bizDomainMapper.selectByCode(1L, "ORDER_DOMAIN")).thenReturn(null);
        TypeDefinition order = resourceType(501L, "ORDER");
        when(typeDefinitionDomainService.selectResourceTypesByCodes(1L, Set.of("ORDER")))
            .thenReturn(List.of(order));
        when(bizDomainMapper.insert(any(BizDomain.class))).thenAnswer(inv -> {
            BizDomain d = inv.getArgument(0);
            d.setId(10L);
            return 1;
        });
        BizDomainResourceType mapping = new BizDomainResourceType();
        mapping.setBizDomainId(10L);
        mapping.setResourceTypeId(501L);
        when(bizDomainResourceTypeMapper.selectByDomainIds(1L, Set.of(10L)))
            .thenReturn(List.of(mapping));
        when(typeDefinitionDomainService.selectValidByIds(1L, Set.of(501L)))
            .thenReturn(List.of(order));

        BizDomainCreateReq req = new BizDomainCreateReq(
            "ORDER_DOMAIN", "订单域", null, false, true, List.of(" order "));
        BizDomainResp result = service.createBizDomain(1L, req, 100L);

        verify(treeWriteLockSupport).lockTreeWrites(1L, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        verify(bizDomainResourceTypeMapper).insertMappings(any());
        assertTrue(result.classificationDeclared());
        assertEquals(List.of("ORDER"), result.resourceTypeCodes());
    }

    @Test
    void shouldRejectCreateWhenClassificationDeclaredFalseWithNonEmptyTypes() {
        when(engine.hasPermissionByCode(eq(1L), eq(100L), any(), eq((String) null), any()))
            .thenReturn(true);

        BizDomainCreateReq req = new BizDomainCreateReq(
            "GLOBAL", "全局域", null, true, false, List.of("ORDER"));
        BizException ex = assertThrows(BizException.class, () -> service.createBizDomain(1L, req, 100L));
        assertEquals(AccessErrorCode.PERM_INVALID_PARAM.getCode(), ex.getErrorCode());
    }

    @Test
    void shouldThrowWhenCreateBizDomainPermissionDenied() {
        when(engine.hasPermissionByCode(eq(1L), eq(100L), any(), eq((String) null), any()))
            .thenReturn(false);

        BizDomainCreateReq req = new BizDomainCreateReq("HR", "人力资源", "desc", null);
        assertThrows(SecurityException.class, () -> service.createBizDomain(1L, req, 100L));
    }

    @Test
    void shouldRejectCreateWithDuplicateCode() {
        when(engine.hasPermissionByCode(eq(1L), eq(100L), any(), eq((String) null), any()))
            .thenReturn(true);
        when(bizDomainMapper.selectByCode(1L, "HR")).thenReturn(entity(10L, "HR", false));

        BizException ex = assertThrows(BizException.class,
            () -> service.createBizDomain(1L, new BizDomainCreateReq("HR", "人力资源", null, null), 100L));
        assertEquals(AccessErrorCode.DOMAIN_CODE_DUPLICATE.getCode(), ex.getErrorCode());
        verify(bizDomainMapper, never()).insert(any(BizDomain.class));
    }

    @Test
    void shouldMapUniqueIndexViolationOnCreateTo20052() {
        when(engine.hasPermissionByCode(eq(1L), eq(100L), any(), eq((String) null), any()))
            .thenReturn(true);
        when(bizDomainMapper.selectByCode(1L, "HR")).thenReturn(null);
        when(bizDomainMapper.insert(any(BizDomain.class)))
            .thenThrow(new DataIntegrityViolationException(
                "duplicate key value violates unique constraint \"uk_biz_domain\""));

        BizException ex = assertThrows(BizException.class,
            () -> service.createBizDomain(1L, new BizDomainCreateReq("HR", "人力资源", null, null), 100L));
        assertEquals(AccessErrorCode.DOMAIN_CODE_DUPLICATE.getCode(), ex.getErrorCode());
    }

    @Test
    void shouldRethrowNonUniqueIndexDiveOnCreate() {
        when(engine.hasPermissionByCode(eq(1L), eq(100L), any(), eq((String) null), any()))
            .thenReturn(true);
        when(bizDomainMapper.selectByCode(1L, "HR")).thenReturn(null);
        when(bizDomainMapper.insert(any(BizDomain.class)))
            .thenThrow(new DataIntegrityViolationException("NOT NULL violation on other column"));

        assertThrows(DataIntegrityViolationException.class,
            () -> service.createBizDomain(1L, new BizDomainCreateReq("HR", "人力资源", null, null), 100L));
    }

    @Test
    void shouldRejectCreateGlobalWhenGlobalDomainExists() {
        when(engine.hasPermissionByCode(eq(1L), eq(100L), any(), eq((String) null), any()))
            .thenReturn(true);
        when(bizDomainMapper.selectByCode(1L, "GLOBAL")).thenReturn(null);
        when(bizDomainMapper.selectGlobalByTenant(1L)).thenReturn(entity(99L, "GLOBAL_OLD", true));

        BizException ex = assertThrows(BizException.class,
            () -> service.createBizDomain(1L, new BizDomainCreateReq("GLOBAL", "全局域", null, true), 100L));
        assertEquals(AccessErrorCode.DOMAIN_GLOBAL_EXISTS.getCode(), ex.getErrorCode());
        verify(bizDomainMapper, never()).insert(any(BizDomain.class));
    }

    @Test
    void shouldCreateGlobalDomainWhenGlobalFieldTrue() {
        when(engine.hasPermissionByCode(eq(1L), eq(100L), any(), eq((String) null), any()))
            .thenReturn(true);
        when(bizDomainMapper.selectByCode(1L, "GLOBAL")).thenReturn(null);
        when(bizDomainMapper.selectGlobalByTenant(1L)).thenReturn(null);

        BizDomainResp result = service.createBizDomain(1L,
            new BizDomainCreateReq("GLOBAL", "全局域", null, true), 100L);

        ArgumentCaptor<BizDomain> captor = ArgumentCaptor.forClass(BizDomain.class);
        verify(bizDomainMapper).insert(captor.capture());
        assertEquals(Boolean.TRUE, captor.getValue().getGlobal());
        assertEquals(Boolean.TRUE, result.global());
    }

    @Test
    void shouldMapGlobalUniqueIndexViolationOnCreateTo20057() {
        when(engine.hasPermissionByCode(eq(1L), eq(100L), any(), eq((String) null), any()))
            .thenReturn(true);
        when(bizDomainMapper.selectByCode(1L, "GLOBAL")).thenReturn(null);
        when(bizDomainMapper.selectGlobalByTenant(1L)).thenReturn(null);
        when(bizDomainMapper.insert(any(BizDomain.class)))
            .thenThrow(new DataIntegrityViolationException(
                "duplicate key value violates unique constraint \"uk_biz_domain_global\""));

        BizException ex = assertThrows(BizException.class,
            () -> service.createBizDomain(1L, new BizDomainCreateReq("GLOBAL", "全局域", null, true), 100L));
        assertEquals(AccessErrorCode.DOMAIN_GLOBAL_EXISTS.getCode(), ex.getErrorCode());
        assertNotEquals(AccessErrorCode.DOMAIN_CODE_DUPLICATE.getCode(), ex.getErrorCode());
    }

    // ===== detail =====

    @Test
    void shouldReturnDomainWithGlobalFlagOnDetail() {
        try (MockedStatic<OperatorContext> ctx = mockStaticOperator()) {
            when(engine.hasPermissionByCode(eq(1L), eq(100L), any(), eq((String) null), any()))
                .thenReturn(true);
            when(bizDomainMapper.selectByCode(1L, "GLOBAL")).thenReturn(entity(10L, "GLOBAL", true));

            BizDomainResp result = service.getBizDomain(1L, "GLOBAL");
            assertNotNull(result);
            assertEquals("GLOBAL", result.code());
            assertEquals(Boolean.TRUE, result.global());
        }
    }

    @Test
    void shouldReturnNullForUnknownDomainCodeOnDetail() {
        try (MockedStatic<OperatorContext> ctx = mockStaticOperator()) {
            when(engine.hasPermissionByCode(eq(1L), eq(100L), any(), eq((String) null), any()))
                .thenReturn(true);
            when(bizDomainMapper.selectByCode(1L, "NOPE")).thenReturn(null);

            assertNull(service.getBizDomain(1L, "NOPE"));
        }
    }

    @Test
    void shouldThrowWhenDetailPermissionDenied() {
        try (MockedStatic<OperatorContext> ctx = mockStaticOperator()) {
            when(engine.hasPermissionByCode(eq(1L), eq(100L), any(), eq((String) null), any()))
                .thenReturn(false);

            assertThrows(SecurityException.class, () -> service.getBizDomain(1L, "HR"));
            verify(bizDomainMapper, never()).selectByCode(anyLong(), anyString());
        }
    }

    // ===== list/count =====

    @Test
    void shouldNormalizeKeywordAndPassPagingParamsOnListAndCount() {
        try (MockedStatic<OperatorContext> ctx = mockStaticOperator()) {
            when(engine.hasPermissionByCode(eq(1L), eq(100L), any(), eq((String) null), any()))
                .thenReturn(true);
            when(bizDomainMapper.countByCondition(1L, null)).thenReturn(0L);
            when(bizDomainMapper.countByCondition(1L, "HR")).thenReturn(1L);
            when(bizDomainMapper.selectPageByCondition(eq(1L), eq("HR"), eq(15), eq(0)))
                .thenReturn(List.of(entity(10L, "HR", false)));

            assertEquals(0L, service.countBizDomains(1L, "   "));
            verify(bizDomainMapper).countByCondition(1L, null);
            assertEquals(1L, service.countBizDomains(1L, " HR "));

            List<BizDomainResp> items = service.listBizDomains(1L, " HR ", 0, 15);
            assertEquals(1, items.size());
            verify(bizDomainMapper).selectPageByCondition(1L, "HR", 15, 0);
        }
    }

    @Test
    void shouldThrowWhenListPermissionDenied() {
        try (MockedStatic<OperatorContext> ctx = mockStaticOperator()) {
            when(engine.hasPermissionByCode(eq(1L), eq(100L), any(), eq((String) null), any()))
                .thenReturn(false);

            assertThrows(SecurityException.class, () -> service.countBizDomains(1L, null));
            assertThrows(SecurityException.class, () -> service.listBizDomains(1L, null, 0, 15));
        }
    }

    // ===== update =====

    @Test
    void shouldUpdateDomainByCodeWithNullSkipAndEmptyClear() {
        when(engine.hasPermissionByCode(eq(1L), eq(100L), any(), eq((String) null), any()))
            .thenReturn(true);
        BizDomain existing = entity(10L, "HR", false);
        existing.setName("旧名");
        existing.setDescription("旧描述");
        when(bizDomainMapper.selectByCode(1L, "HR")).thenReturn(existing);

        BizDomainResp result = service.updateBizDomain(1L,
            new BizDomainUpdateReq("HR", null, ""), 100L);

        ArgumentCaptor<BizDomain> captor = ArgumentCaptor.forClass(BizDomain.class);
        verify(bizDomainMapper).update(captor.capture());
        assertFalse(com.mybatisflex.core.update.UpdateWrapper.of(captor.getValue()).getUpdates().containsKey("name"));
        assertEquals("", captor.getValue().getDescription());
        assertEquals("旧名", result.name());
    }

    @Test
    void shouldUpdateClassificationDeclaredEmptySetForGlobalDomain() {
        when(engine.hasPermissionByCode(eq(1L), eq(100L), any(), eq((String) null), any()))
            .thenReturn(true);
        BizDomain global = entity(99L, "GLOBAL", true);
        when(bizDomainMapper.selectByCode(1L, "GLOBAL")).thenReturn(global);

        BizDomainResp result = service.updateBizDomain(1L,
            new BizDomainUpdateReq("GLOBAL", null, null, true, List.of()), 100L);

        verify(treeWriteLockSupport).lockTreeWrites(1L, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        verify(bizDomainResourceTypeMapper).deleteByDomainId(1L, 99L);
        assertTrue(result.classificationDeclared());
        assertEquals(List.of(), result.resourceTypeCodes());
    }

    @Test
    void shouldThrowUpdateUnknownDomainCode() {
        when(engine.hasPermissionByCode(eq(1L), eq(100L), any(), eq((String) null), any()))
            .thenReturn(true);
        when(bizDomainMapper.selectByCode(1L, "NOPE")).thenReturn(null);

        BizException ex = assertThrows(BizException.class,
            () -> service.updateBizDomain(1L, new BizDomainUpdateReq("NOPE", "新名", null), 100L));
        assertEquals(AccessErrorCode.DOMAIN_NOT_FOUND.getCode(), ex.getErrorCode());
    }

    @Test
    void shouldRejectUpdateWhenClassificationDeclaredTrueWithoutResourceTypeCodes() {
        when(engine.hasPermissionByCode(eq(1L), eq(100L), any(), eq((String) null), any()))
            .thenReturn(true);

        BizException ex = assertThrows(BizException.class, () -> service.updateBizDomain(1L,
            new BizDomainUpdateReq("FIN", "财务域", null, true, null), 100L));
        assertEquals(AccessErrorCode.PERM_INVALID_PARAM.getCode(), ex.getErrorCode());
        verify(bizDomainResourceTypeMapper, never()).deleteByDomainId(anyLong(), anyLong());
        verify(bizDomainMapper, never()).update(any(BizDomain.class));
    }

    @Test
    void shouldAllowCreateWhenClassificationDeclaredTrueWithoutResourceTypeCodes() {
        when(engine.hasPermissionByCode(eq(1L), eq(100L), any(), eq((String) null), any()))
            .thenReturn(true);
        when(bizDomainMapper.selectByCode(1L, "EMPTY_DECLARED")).thenReturn(null);

        BizDomainResp resp = service.createBizDomain(1L,
            new BizDomainCreateReq("EMPTY_DECLARED", "显式空声明域", null, false, true, null), 100L);
        assertTrue(resp.classificationDeclared());
        assertEquals(List.of(), resp.resourceTypeCodes());
    }

    @Test
    void shouldValidateResourceTypeCodesLimitBlankPatternWildcardAndDuplicates() {
        when(engine.hasPermissionByCode(eq(1L), eq(100L), any(), eq((String) null), any()))
            .thenReturn(true);

        List<String> overLimit = java.util.stream.IntStream.range(0, 201)
            .mapToObj(i -> "TYPE_" + i).toList();
        assertEquals(AccessErrorCode.PERM_INVALID_PARAM.getCode(),
            assertThrows(BizException.class, () -> service.createBizDomain(1L,
                new BizDomainCreateReq("D1", "域1", null, false, true, overLimit), 100L)).getErrorCode());

        assertEquals(AccessErrorCode.PERM_INVALID_PARAM.getCode(),
            assertThrows(BizException.class, () -> service.createBizDomain(1L,
                new BizDomainCreateReq("D1", "域1", null, false, true, List.of("   ")), 100L)).getErrorCode());

        assertEquals(AccessErrorCode.PERM_INVALID_PARAM.getCode(),
            assertThrows(BizException.class, () -> service.createBizDomain(1L,
                new BizDomainCreateReq("D1", "域1", null, false, true, List.of("123_BAD")), 100L)).getErrorCode());

        assertEquals(AccessErrorCode.PERM_INVALID_PARAM.getCode(),
            assertThrows(BizException.class, () -> service.createBizDomain(1L,
                new BizDomainCreateReq("D1", "域1", null, false, true, List.of("*")), 100L)).getErrorCode());

        assertEquals(AccessErrorCode.PERM_INVALID_PARAM.getCode(),
            assertThrows(BizException.class, () -> service.createBizDomain(1L,
                new BizDomainCreateReq("D1", "域1", null, false, true, List.of("ORDER", "order")), 100L)).getErrorCode());
    }

    // ===== remove =====

    @Test
    void shouldRejectRemoveGlobalDomain() {
        when(engine.hasPermissionByCode(eq(1L), eq(100L), any(), eq((String) null), any()))
            .thenReturn(true);
        when(bizDomainMapper.selectValidByIdsForUpdate(eq(1L), anySet()))
            .thenReturn(List.of(entity(10L, "GLOBAL", true)));

        BizException ex = assertThrows(BizException.class,
            () -> service.deleteBizDomainsByIds(1L, List.of(10L), 100L));
        assertEquals(AccessErrorCode.DOMAIN_DELETE_CONFLICT.getCode(), ex.getErrorCode());
        assertTrue(ex.getMessage().contains("GLOBAL"));
        verify(bizDomainMapper, never()).softDeleteBatch(anyLong(), any(), any());
    }

    @Test
    void shouldRejectRemoveWhenClassifiedResourceTypesReferenced() {
        when(engine.hasPermissionByCode(eq(1L), eq(100L), any(), eq((String) null), any()))
            .thenReturn(true);
        when(bizDomainMapper.selectValidByIdsForUpdate(eq(1L), anySet()))
            .thenReturn(List.of(entity(10L, "HR", false)));
        BizDomainResourceType mapping = new BizDomainResourceType();
        mapping.setId(99L);
        mapping.setBizDomainId(10L);
        mapping.setResourceTypeId(501L);
        when(bizDomainResourceTypeMapper.selectByDomainIds(eq(1L), anySet()))
            .thenReturn(List.of(mapping));

        BizException ex = assertThrows(BizException.class,
            () -> service.deleteBizDomainsByIds(1L, List.of(10L), 100L));
        assertEquals(AccessErrorCode.DOMAIN_DELETE_CONFLICT.getCode(), ex.getErrorCode());
        verify(bizDomainMapper, never()).softDeleteBatch(anyLong(), any(), any());
    }

    @Test
    void shouldSoftDeleteDomainsWithoutConflicts() {
        when(engine.hasPermissionByCode(eq(1L), eq(100L), any(), eq((String) null), any()))
            .thenReturn(true);
        when(bizDomainMapper.selectValidByIdsForUpdate(eq(1L), anySet()))
            .thenReturn(List.of(entity(10L, "HR", false), entity(11L, "ORDER", false)));
        when(bizDomainResourceTypeMapper.selectByDomainIds(eq(1L), anySet()))
            .thenReturn(List.of());

        service.deleteBizDomainsByIds(1L, List.of(10L, 11L, 999L), 100L);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Long>> idsCaptor = ArgumentCaptor.forClass(List.class);
        verify(bizDomainMapper).softDeleteBatch(eq(1L), idsCaptor.capture(), any());
        assertEquals(Set.of(10L, 11L), Set.copyOf(idsCaptor.getValue()));
    }

    private MockedStatic<OperatorContext> mockStaticOperator() {
        MockedStatic<OperatorContext> ctx = org.mockito.Mockito.mockStatic(OperatorContext.class);
        ctx.when(OperatorContext::getOperatorId).thenReturn(100L);
        return ctx;
    }
}
