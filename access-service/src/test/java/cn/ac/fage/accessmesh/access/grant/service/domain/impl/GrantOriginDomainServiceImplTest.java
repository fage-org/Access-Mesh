package cn.ac.fage.accessmesh.access.grant.service.domain.impl;

import cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.access.grant.entity.RoleResourcePermission;
import cn.ac.fage.accessmesh.access.grant.mapper.RoleResourcePermissionMapper;
import cn.ac.fage.accessmesh.access.grant.service.domain.GrantOriginDomainService;
import cn.ac.fage.accessmesh.access.grant.service.domain.PermissionGrantPlanDomainService;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.role.entity.AbstractRole;
import cn.ac.fage.accessmesh.access.type.entity.OperationPermission;
import cn.ac.fage.accessmesh.access.type.entity.TypeDefinition;
import cn.ac.fage.accessmesh.access.type.service.domain.OperationPermissionDomainService;
import cn.ac.fage.accessmesh.access.type.service.domain.TypeDefinitionDomainService;
import cn.ac.fage.accessmesh.common.exception.BizException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 类型授权根领域服务单测（T-ACCESS-169：全面切换至结构化列 {@code type_definition.grant_origin_role_id}；
 * T-ACCESS-171：授权根行软删统一经授权事实门面）。
 */
@ExtendWith(MockitoExtension.class)
class GrantOriginDomainServiceImplTest {

    @Mock private TypeResolutionService typeResolutionService;
    @Mock private SubjectDomainService subjectDomainService;
    @Mock private RoleResourcePermissionMapper roleResourcePermissionMapper;
    @Mock private OperationPermissionDomainService operationPermissionMapper;
    @Mock private PermissionGrantPlanDomainService permissionGrantPlanDomainService;
    @Mock private TypeDefinitionDomainService typeDefinitionDomainService;
    @Mock private cn.ac.fage.accessmesh.access.grant.service.domain.RoleResourcePermissionDomainService roleResourcePermissionDomainService;

    private GrantOriginDomainServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new GrantOriginDomainServiceImpl(
            typeResolutionService,
            subjectDomainService,
            roleResourcePermissionMapper,
            operationPermissionMapper,
            permissionGrantPlanDomainService,
            typeDefinitionDomainService,
            roleResourcePermissionDomainService
        );
    }

    // ===== 按业务键解析 =====

    @Test
    void shouldResolveOwnerByBusinessKey() {
        when(typeResolutionService.resolveRoleId(1L, "BASIC_ROLE", "order-admin", null)).thenReturn(66L);
        when(subjectDomainService.selectValidRoleById(1L, 66L)).thenReturn(enabledRole(66L, "order-admin"));

        assertEquals(66L, service.resolveOwnerRoleIdByBusinessKey(1L, "BASIC_ROLE", "order-admin"));
    }

    @Test
    void shouldFallbackToBootstrapAdminWhenBusinessKeyBlank() {
        when(typeResolutionService.resolveRoleId(1L,
            GrantOriginDomainService.DEFAULT_OWNER_ROLE_TYPE_CODE,
            GrantOriginDomainService.DEFAULT_OWNER_ROLE_EXTERNAL_ID, null)).thenReturn(55L);
        when(subjectDomainService.selectValidRoleById(1L, 55L)).thenReturn(enabledRole(55L, "bootstrap-admin"));

        assertEquals(55L, service.resolveOwnerRoleIdByBusinessKey(1L, null, null));
    }

    @Test
    void shouldRejectHalfFilledOrNonBasicRoleOwnerKey() {
        BizException half = assertThrows(BizException.class,
            () -> service.resolveOwnerRoleIdByBusinessKey(1L, "BASIC_ROLE", null));
        assertEquals(AccessErrorCode.PERM_INVALID_PARAM.getCode(), half.getErrorCode());

        BizException nonBasic = assertThrows(BizException.class,
            () -> service.resolveOwnerRoleIdByBusinessKey(1L, "ORG", "org-x"));
        assertEquals(AccessErrorCode.PERM_INVALID_PARAM.getCode(), nonBasic.getErrorCode());
    }

    @Test
    void shouldRejectMissingAndDisabledOwnerByBusinessKey() {
        when(typeResolutionService.resolveRoleId(anyLong(), any(), any(), isNull())).thenReturn(null);
        BizException missing = assertThrows(BizException.class,
            () -> service.resolveOwnerRoleIdByBusinessKey(1L, "BASIC_ROLE", "ghost"));
        assertEquals(AccessErrorCode.ROLE_NOT_FOUND.getCode(), missing.getErrorCode());

        when(typeResolutionService.resolveRoleId(anyLong(), any(), any(), isNull())).thenReturn(55L);
        AbstractRole disabled = enabledRole(55L, "disabled-admin");
        disabled.setStatus(0);
        when(subjectDomainService.selectValidRoleById(1L, 55L)).thenReturn(disabled);
        BizException disabledEx = assertThrows(BizException.class,
            () -> service.resolveOwnerRoleIdByBusinessKey(1L, "BASIC_ROLE", "disabled-admin"));
        assertEquals(AccessErrorCode.ROLE_DISABLED.getCode(), disabledEx.getErrorCode());
    }

    // ===== 按结构化列解析 =====

    @Test
    void shouldResolveOwnerFromStructuredColumnOrFallbackToBootstrapAdmin() {
        TypeDefinition explicit = resourceType("PROJECT", 77L);
        when(subjectDomainService.selectValidRoleById(1L, 77L)).thenReturn(enabledRole(77L, "pm-admin"));
        assertEquals(77L, service.resolveOwnerRoleId(1L, explicit));

        TypeDefinition implicit = resourceType("USER", null);
        when(typeResolutionService.resolveRoleId(1L,
            GrantOriginDomainService.DEFAULT_OWNER_ROLE_TYPE_CODE,
            GrantOriginDomainService.DEFAULT_OWNER_ROLE_EXTERNAL_ID, null)).thenReturn(55L);
        when(subjectDomainService.selectValidRoleById(1L, 55L)).thenReturn(enabledRole(55L, "bootstrap-admin"));
        assertEquals(55L, service.resolveOwnerRoleId(1L, implicit));
    }

    @Test
    void shouldRejectMissingOrDisabledRoleOnStructuredColumn() {
        TypeDefinition missingRef = resourceType("PROJECT", 88L);
        when(subjectDomainService.selectValidRoleById(1L, 88L)).thenReturn(null);
        BizException missing = assertThrows(BizException.class, () -> service.resolveOwnerRoleId(1L, missingRef));
        assertEquals(AccessErrorCode.ROLE_NOT_FOUND.getCode(), missing.getErrorCode());

        AbstractRole disabled = enabledRole(88L, "pm-admin");
        disabled.setStatus(0);
        when(subjectDomainService.selectValidRoleById(1L, 88L)).thenReturn(disabled);
        BizException disabledEx = assertThrows(BizException.class, () -> service.resolveOwnerRoleId(1L, missingRef));
        assertEquals(AccessErrorCode.ROLE_DISABLED.getCode(), disabledEx.getErrorCode());
    }

    // ===== 种子行构造 =====

    @Test
    void shouldSeedAuthorityRootRowsWithWeldedShape() {
        service.seedAuthorityRootGrants(1L, 55L, 12, List.of(1L, 2L, 4L, 8L), 100L);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<RoleResourcePermission>> captor = ArgumentCaptor.forClass(List.class);
        verify(permissionGrantPlanDomainService).seedGrants(eq(1L), eq(55L), captor.capture());
        List<RoleResourcePermission> grants = captor.getValue();
        assertEquals(4, grants.size());
        for (RoleResourcePermission grant : grants) {
            assertEquals("AUTHORITY_ROOT", grant.getGrantSource());
            assertEquals(Boolean.TRUE, grant.getScopeAll());
            assertEquals(Boolean.TRUE, grant.getCanGrant());
            assertNull(grant.getConditionId());
            assertNull(grant.getResourceEntityId());
            assertNull(grant.getDependOn());
            assertEquals(12, grant.getResourceType());
            assertEquals(0L, grant.getDeleteFlag());
        }
        assertEquals(Set.of(1L, 2L, 4L, 8L),
            grants.stream().map(RoleResourcePermission::getGrantedBits).collect(java.util.stream.Collectors.toSet()));
    }

    @Test
    void shouldSkipSeedingWhenNoBits() {
        service.seedAuthorityRootGrants(1L, 55L, 12, List.of(), 100L);
        verify(permissionGrantPlanDomainService, never()).seedGrants(anyLong(), anyLong(), any());
    }

    // ===== 所有者变更迁移 =====

    @Test
    void shouldRematerializeByClearingAndReseedingAllOperationBits() {
        RoleResourcePermission staleRow = new RoleResourcePermission();
        staleRow.setId(900L);
        staleRow.setAbstractRoleId(66L);
        when(roleResourcePermissionMapper.selectValidAuthorityRootsByTypes(1L, Set.of(12)))
            .thenReturn(List.of(staleRow));
        when(operationPermissionMapper.selectByTenantAndResourceTypes(1L, Set.of(12)))
            .thenReturn(List.of(operation(16L), operation(32L)));

        Set<Long> affected = service.rematerializeAuthorityRootGrants(1L, 12, 77L, 100L);

        assertEquals(Set.of(66L), affected);
        // 授权根行的软删经授权事实门面（归属角色授权版本同事务递增），不再直写 mapper
        verify(roleResourcePermissionDomainService).softDeleteBatch(eq(1L), eq(List.of(900L)), any());
        verify(roleResourcePermissionMapper, never()).softDeleteBatch(anyLong(), any(), any());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<RoleResourcePermission>> captor = ArgumentCaptor.forClass(List.class);
        verify(permissionGrantPlanDomainService).seedGrants(eq(1L), eq(77L), captor.capture());
        assertEquals(Set.of(16L, 32L),
            captor.getValue().stream().map(RoleResourcePermission::getGrantedBits)
                .collect(java.util.stream.Collectors.toSet()));
    }

    @Test
    void shouldSeedEvenWhenNoStaleRowsExist() {
        when(roleResourcePermissionMapper.selectValidAuthorityRootsByTypes(1L, Set.of(12)))
            .thenReturn(List.of());
        when(operationPermissionMapper.selectByTenantAndResourceTypes(1L, Set.of(12)))
            .thenReturn(List.of(operation(2L)));

        Set<Long> affected = service.rematerializeAuthorityRootGrants(1L, 12, 77L, 100L);

        assertTrue(affected.isEmpty());
        verify(roleResourcePermissionDomainService, never()).softDeleteBatch(anyLong(), any(), any());
        verify(permissionGrantPlanDomainService).seedGrants(eq(1L), eq(77L), any());
    }

    @Test
    void shouldMigrateOperationSeedOnBitChange() {
        RoleResourcePermission oldBitRow = new RoleResourcePermission();
        oldBitRow.setId(900L);
        oldBitRow.setAbstractRoleId(66L);
        oldBitRow.setResourceType(12);
        oldBitRow.setGrantedBits(16L);
        RoleResourcePermission otherBitRow = new RoleResourcePermission();
        otherBitRow.setId(901L);
        otherBitRow.setAbstractRoleId(66L);
        otherBitRow.setResourceType(12);
        otherBitRow.setGrantedBits(2L);
        when(roleResourcePermissionMapper.selectValidAuthorityRootsByTypes(1L, Set.of(12)))
            .thenReturn(List.of(oldBitRow, otherBitRow));

        Set<Long> affected = service.migrateOperationAuthorityRootGrants(1L, 77L, 12, 16L, 32L, 100L);

        assertEquals(Set.of(66L), affected);
        // 授权根行的软删经授权事实门面（归属角色授权版本同事务递增），不再直写 mapper
        verify(roleResourcePermissionDomainService).softDeleteBatch(eq(1L), eq(List.of(900L)), any());
        verify(roleResourcePermissionMapper, never()).softDeleteBatch(anyLong(), any(), any());
        verify(permissionGrantPlanDomainService).seedGrants(eq(1L), eq(77L), any());
    }

    @Test
    void shouldRemoveOperationSeedsByBitsMapOnly() {
        RoleResourcePermission target = new RoleResourcePermission();
        target.setId(900L);
        target.setAbstractRoleId(66L);
        target.setResourceType(12);
        target.setGrantedBits(16L);
        RoleResourcePermission otherType = new RoleResourcePermission();
        otherType.setId(901L);
        otherType.setAbstractRoleId(66L);
        otherType.setResourceType(5);
        otherType.setGrantedBits(16L);
        when(roleResourcePermissionMapper.selectValidAuthorityRootsByTypes(1L, Set.of(12)))
            .thenReturn(List.of(target, otherType));

        Set<Long> affected = service.removeOperationAuthorityRootGrants(
            1L, Map.of(12, Set.of(16L)));

        assertEquals(Set.of(66L), affected);
        // 授权根行的软删经授权事实门面（归属角色授权版本同事务递增），不再直写 mapper
        verify(roleResourcePermissionDomainService).softDeleteBatch(eq(1L), eq(List.of(900L)), any());
        verify(roleResourcePermissionMapper, never()).softDeleteBatch(anyLong(), any(), any());
    }

    // ===== 角色删除引用守卫反查（结构化列 + 缺省引导角色引用） =====

    @Test
    void shouldFindExplicitAndDefaultGrantOriginReferences() {
        AbstractRole pmRole = enabledRole(77L, "pm-admin");
        pmRole.setRoleType(1);
        AbstractRole bootRole = enabledRole(55L, "bootstrap-admin");
        bootRole.setRoleType(1);

        when(subjectDomainService.selectValidRolesByIds(1L, Set.of(77L, 55L)))
            .thenReturn(List.of(pmRole, bootRole));
        when(typeResolutionService.batchResolveTypeCodes(1L, "role_type", Set.of(1)))
            .thenReturn(Map.of(1, "BASIC_ROLE"));
        when(typeDefinitionDomainService.selectByTenantAndTypeKey(1L, "resource_type"))
            .thenReturn(List.of(
                resourceType("PROJECT", 77L),
                resourceType("USER", null),
                resourceType("OTHER", 88L)
            ));

        String detail = service.resolveGrantOriginReferenceDetail(1L, Set.of(77L, 55L));
        assertTrue(detail.contains("BASIC_ROLE/pm-admin <- [PROJECT]"));
        assertTrue(detail.contains("BASIC_ROLE/bootstrap-admin <- [USER]"));
    }

    @Test
    void shouldReturnNullWhenNoGrantOriginReferenceMatches() {
        AbstractRole unrelated = enabledRole(99L, "unrelated");
        unrelated.setRoleType(1);
        when(subjectDomainService.selectValidRolesByIds(1L, Set.of(99L))).thenReturn(List.of(unrelated));
        when(typeResolutionService.batchResolveTypeCodes(1L, "role_type", Set.of(1)))
            .thenReturn(Map.of(1, "BASIC_ROLE"));
        when(typeDefinitionDomainService.selectByTenantAndTypeKey(1L, "resource_type"))
            .thenReturn(List.of(resourceType("PROJECT", 77L), resourceType("USER", null)));

        assertNull(service.resolveGrantOriginReferenceDetail(1L, Set.of(99L)));
    }

    @Test
    void shouldShortCircuitWhenCandidatesEmpty() {
        assertNull(service.resolveGrantOriginReferenceDetail(1L, Set.of()));
        verifyNoInteractions(typeDefinitionDomainService);
    }

    private AbstractRole enabledRole(Long id, String externalId) {
        AbstractRole role = new AbstractRole();
        role.setId(id);
        role.setExternalId(externalId);
        role.setStatus(1);
        return role;
    }

    private OperationPermission operation(Long bit) {
        OperationPermission op = new OperationPermission();
        op.setResourceType(12);
        op.setBinaryBit(bit);
        return op;
    }

    private TypeDefinition resourceType(String typeCode, Long grantOriginRoleId) {
        TypeDefinition type = new TypeDefinition();
        type.setTypeCode(typeCode);
        type.setGrantOriginRoleId(grantOriginRoleId);
        return type;
    }
}
