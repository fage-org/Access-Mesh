package cn.ac.fage.accessmesh.access.projection;

import cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService;
import cn.ac.fage.accessmesh.access.grant.service.domain.AutoGrantMaterializationDomainService;
import cn.ac.fage.accessmesh.access.grant.service.domain.RoleResourcePermissionDomainService;
import cn.ac.fage.accessmesh.access.infrastructure.PermissionChangeContext;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.resource.entity.ResourceApiMapping;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceApiMappingDomainService;
import cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConditionDomainService;
import cn.ac.fage.accessmesh.access.type.enums.ResourceTypeCode;
import cn.ac.fage.accessmesh.common.exception.BizException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** T-ACCESS-170：USER/ORG/ROLE 本地投影软删的统一级联清理（重构方案 §4.1）。 */
@ExtendWith(MockitoExtension.class)
class ProjectionCleanupDomainServiceImplTest {

    @Mock private LocalProjectionDomainService localProjectionDomainService;
    @Mock private SubjectDomainService subjectDomainService;
    @Mock private AutoGrantMaterializationDomainService autoGrantMaterializationDomainService;
    @Mock private RoleResourcePermissionDomainService roleResourcePermissionDomainService;
    @Mock private ResourceApiMappingDomainService apiMappingDomainService;
    @Mock private PermissionConditionDomainService conditionDomainService;

    private ProjectionCleanupDomainServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new ProjectionCleanupDomainServiceImpl(localProjectionDomainService,
            subjectDomainService, autoGrantMaterializationDomainService,
            roleResourcePermissionDomainService, apiMappingDomainService, conditionDomainService);
        PermissionChangeContext.bindIfAbsent();
    }

    @AfterEach
    void tearDown() {
        PermissionChangeContext.clear();
    }

    @Test
    void shouldRecycleTargetGrantsWithChildrenAndInlineConditions_whenUserProjectionHasInstanceGrants() {
        when(localProjectionDomainService.findProjectionResourceIds(1L, ResourceTypeCode.USER, Set.of("7")))
            .thenReturn(List.of(900L));
        when(roleResourcePermissionDomainService.selectRoleIdsByResourceIds(1L, List.of(900L)))
            .thenReturn(Set.of(50L));
        when(apiMappingDomainService.selectByResourceEntityIds(1L, Set.of(900L))).thenReturn(List.of());
        when(roleResourcePermissionDomainService.selectValidPermIdsByResourceIds(1L, List.of(900L)))
            .thenReturn(List.of(1000L));
        when(roleResourcePermissionDomainService.selectValidChildPermIdsByDependOnIds(1L, List.of(1000L)))
            .thenReturn(List.of(1001L));
        when(roleResourcePermissionDomainService.selectConditionIdsByPermIds(1L, List.of(1000L, 1001L)))
            .thenReturn(Set.of(77L));
        when(roleResourcePermissionDomainService.softDeleteBatch(eq(1L), anyList(), any())).thenReturn(2);

        service.cleanupUserProjections(1L, Set.of(7L));

        InOrder inOrder = Mockito.inOrder(roleResourcePermissionDomainService, conditionDomainService,
            localProjectionDomainService);
        inOrder.verify(roleResourcePermissionDomainService).softDeleteBatch(
            eq(1L), eq(List.of(1000L, 1001L)), any(LocalDateTime.class));
        inOrder.verify(conditionDomainService).recycleOrphanInlineConditions(1L, Set.of(77L));
        inOrder.verify(localProjectionDomainService).batchDeleteAdminUsers(1L, Set.of(7L));
        assertThat(PermissionChangeContext.snapshot().roleIds()).containsExactly(50L);
    }

    @Test
    void shouldRejectAndKeepProjection_whenTargetGrantRowsChangedConcurrently() {
        when(localProjectionDomainService.findProjectionResourceIds(1L, ResourceTypeCode.USER, Set.of("7")))
            .thenReturn(List.of(900L));
        when(roleResourcePermissionDomainService.selectValidPermIdsByResourceIds(1L, List.of(900L)))
            .thenReturn(List.of(1000L));
        when(roleResourcePermissionDomainService.softDeleteBatch(eq(1L), anyList(), any())).thenReturn(0);

        assertThatThrownBy(() -> service.cleanupUserProjections(1L, Set.of(7L)))
            .isInstanceOf(BizException.class)
            .extracting(ex -> ((BizException) ex).getErrorCode())
            .isEqualTo(AccessErrorCode.PERMISSION_NOT_FOUND.getCode());

        verify(conditionDomainService, never()).recycleOrphanInlineConditions(any(), any());
        verify(localProjectionDomainService, never()).batchDeleteAdminUsers(any(), any());
    }

    @Test
    void shouldSkipGrantRecycle_whenUserHasNoProjectionRow() {
        when(localProjectionDomainService.findProjectionResourceIds(1L, ResourceTypeCode.USER, Set.of("7")))
            .thenReturn(List.of());

        service.cleanupUserProjections(1L, Set.of(7L));

        verifyNoInteractions(roleResourcePermissionDomainService);
        verify(localProjectionDomainService).batchDeleteAdminUsers(1L, Set.of(7L));
    }

    @Test
    void shouldRecycleTargetGrantsThenSoftDeleteResources_whenSubjectUserProjectionDeleted() {
        when(localProjectionDomainService.findProjectionResourceIds(1L, ResourceTypeCode.USER, Set.of("7")))
            .thenReturn(List.of(900L));
        when(roleResourcePermissionDomainService.selectRoleIdsByResourceIds(1L, List.of(900L)))
            .thenReturn(Set.of(50L));
        when(apiMappingDomainService.selectByResourceEntityIds(1L, Set.of(900L))).thenReturn(List.of());
        when(roleResourcePermissionDomainService.selectValidPermIdsByResourceIds(1L, List.of(900L)))
            .thenReturn(List.of(1000L));
        when(roleResourcePermissionDomainService.selectValidChildPermIdsByDependOnIds(1L, List.of(1000L)))
            .thenReturn(List.of(1001L));
        when(roleResourcePermissionDomainService.selectConditionIdsByPermIds(1L, List.of(1000L, 1001L)))
            .thenReturn(Set.of(77L));
        when(roleResourcePermissionDomainService.softDeleteBatch(eq(1L), anyList(), any())).thenReturn(2);

        // 外部主体删除（UserManageAppServiceImpl.deleteUsers）：主体行与 user_role 绑定行由调用方软删
        service.cleanupSubjectUserProjections(1L, Set.of(7L));

        InOrder inOrder = Mockito.inOrder(roleResourcePermissionDomainService, conditionDomainService,
            localProjectionDomainService);
        inOrder.verify(roleResourcePermissionDomainService).softDeleteBatch(
            eq(1L), eq(List.of(1000L, 1001L)), any(LocalDateTime.class));
        inOrder.verify(conditionDomainService).recycleOrphanInlineConditions(1L, Set.of(77L));
        inOrder.verify(localProjectionDomainService).softDeleteUserResources(1L, Set.of(7L));
        // 不触发本地投影主体删除（那条路径另删主体行与绑定行）
        verify(localProjectionDomainService, never()).batchDeleteAdminUsers(any(), any());
        assertThat(PermissionChangeContext.snapshot().roleIds()).containsExactly(50L);
    }

    @Test
    void shouldOnlySoftDeleteResources_whenSubjectUserHasNoProjectionRow() {
        when(localProjectionDomainService.findProjectionResourceIds(1L, ResourceTypeCode.USER, Set.of("7")))
            .thenReturn(List.of());

        service.cleanupSubjectUserProjections(1L, Set.of(7L));

        verifyNoInteractions(roleResourcePermissionDomainService);
        verify(localProjectionDomainService).softDeleteUserResources(1L, Set.of(7L));
    }

    @Test
    void shouldRegisterServiceCodes_whenProjectionResourceHasApiMappings() {
        ResourceApiMapping mapping = new ResourceApiMapping();
        mapping.setServiceCode("access-service");
        when(localProjectionDomainService.findProjectionResourceIds(1L, ResourceTypeCode.ORG, Set.of("9")))
            .thenReturn(List.of(900L));
        when(apiMappingDomainService.selectByResourceEntityIds(1L, Set.of(900L))).thenReturn(List.of(mapping));

        service.cleanupOrgProjection(1L, 9L, 1);

        assertThat(PermissionChangeContext.snapshot().serviceCodes()).containsExactly("access-service");
    }

    @Test
    void shouldSoftDeleteBindingsThenHeldGrantsThenProjection_whenRoleDeleted() {
        when(subjectDomainService.findUserIdsByEffectiveRoles(1L, Set.of(123L))).thenReturn(Set.of(55L));
        when(localProjectionDomainService.findProjectionResourceIds(1L, ResourceTypeCode.ROLE, Set.of("123")))
            .thenReturn(List.of(900L));
        when(roleResourcePermissionDomainService.selectRoleIdsByResourceIds(1L, List.of(900L)))
            .thenReturn(Set.of());
        when(apiMappingDomainService.selectByResourceEntityIds(1L, Set.of(900L))).thenReturn(List.of());
        when(roleResourcePermissionDomainService.selectValidPermIdsByResourceIds(1L, List.of(900L)))
            .thenReturn(List.of());

        service.cleanupRoleProjections(1L, Set.of(123L));

        InOrder inOrder = Mockito.inOrder(subjectDomainService, autoGrantMaterializationDomainService,
            localProjectionDomainService);
        inOrder.verify(subjectDomainService).softDeleteUserRolesByTargetRoleIds(
            eq(1L), eq(Set.of(123L)), any(LocalDateTime.class));
        inOrder.verify(autoGrantMaterializationDomainService).recycleRoleGrants(1L, Set.of(123L));
        inOrder.verify(localProjectionDomainService).softDeleteRoleResources(1L, Set.of(123L));
        assertThat(PermissionChangeContext.snapshot().userIds()).containsExactly(55L);
        assertThat(PermissionChangeContext.snapshot().roleSnapshotIds()).containsExactly(123L);
    }

    @Test
    void shouldRecycleContainerRoleGrants_whenOrgProjectionDeleted() {
        when(localProjectionDomainService.findAdminOrgRoleId(1L, 9L, 1)).thenReturn(321L);
        when(localProjectionDomainService.findProjectionResourceIds(1L, ResourceTypeCode.ORG, Set.of("9")))
            .thenReturn(List.of());

        service.cleanupOrgProjection(1L, 9L, 1);

        InOrder inOrder = Mockito.inOrder(autoGrantMaterializationDomainService, localProjectionDomainService);
        inOrder.verify(autoGrantMaterializationDomainService).recycleRoleGrants(1L, Set.of(321L));
        inOrder.verify(localProjectionDomainService).deleteAdminOrg(1L, 9L, 1);
        assertThat(PermissionChangeContext.snapshot().roleIds()).containsExactly(321L);
        assertThat(PermissionChangeContext.snapshot().roleSnapshotIds()).containsExactly(321L);
    }

    @Test
    void shouldSkipContainerRoleRecycle_whenOrgHasNoRoleProjection() {
        when(localProjectionDomainService.findAdminOrgRoleId(1L, 9L, 1)).thenReturn(null);

        service.cleanupOrgProjection(1L, 9L, 1);

        verifyNoInteractions(autoGrantMaterializationDomainService);
        verify(localProjectionDomainService).deleteAdminOrg(1L, 9L, 1);
        assertThat(PermissionChangeContext.snapshot().isEmpty()).isTrue();
    }

    @Test
    void shouldDoNothing_whenInputIsEmpty() {
        service.cleanupUserProjections(1L, Set.of());
        service.cleanupSubjectUserProjections(1L, Set.of());
        service.cleanupRoleProjections(1L, Set.of());
        service.cleanupOrgProjection(1L, null, 1);

        verifyNoInteractions(localProjectionDomainService, subjectDomainService,
            autoGrantMaterializationDomainService, roleResourcePermissionDomainService);
    }
}
