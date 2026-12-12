package cn.ac.fage.accessmesh.access.projection;

import cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService;
import cn.ac.fage.accessmesh.access.grant.service.domain.AutoGrantMaterializationDomainService;
import cn.ac.fage.accessmesh.access.infrastructure.PermissionChangeContext;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceDeletionDomainService;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceDeletionDomainService.FootprintRecycleResult;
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
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * T-ACCESS-170：USER/ORG/ROLE 本地投影软删的统一级联清理（重构方案 §4.1）。目标侧足迹（API 映射行、
 * 授权行及其 depend_on 子权限）经统一资源删除入口的共享方法回收，本类不自行编排（T-ACCESS-178）。
 */
@ExtendWith(MockitoExtension.class)
class ProjectionCleanupDomainServiceImplTest {

    @Mock private LocalProjectionDomainService localProjectionDomainService;
    @Mock private SubjectDomainService subjectDomainService;
    @Mock private AutoGrantMaterializationDomainService autoGrantMaterializationDomainService;
    @Mock private ResourceDeletionDomainService resourceDeletionDomainService;

    private ProjectionCleanupDomainServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new ProjectionCleanupDomainServiceImpl(localProjectionDomainService,
            subjectDomainService, autoGrantMaterializationDomainService, resourceDeletionDomainService);
        PermissionChangeContext.bindIfAbsent();
    }

    @AfterEach
    void tearDown() {
        PermissionChangeContext.clear();
    }

    /** 足迹回收的返回值：持有角色 50，没有随行软删的映射行 */
    private static FootprintRecycleResult holdersOf50() {
        return new FootprintRecycleResult(Set.of(50L), Set.of());
    }

    @Test
    void shouldRecycleTargetGrantsWithChildren_whenUserProjectionHasInstanceGrants() {
        when(localProjectionDomainService.findProjectionResourceIds(1L, ResourceTypeCode.USER, Set.of("7")))
            .thenReturn(List.of(900L));
        when(resourceDeletionDomainService.recycleResourceFootprint(eq(1L), eq(List.of(900L)), any()))
            .thenReturn(holdersOf50());

        service.cleanupUserProjections(1L, Set.of(7L));

        // 投影行足迹先经共享方法回收，再软删主体与投影行
        InOrder inOrder = Mockito.inOrder(resourceDeletionDomainService, localProjectionDomainService);
        inOrder.verify(resourceDeletionDomainService).recycleResourceFootprint(
            eq(1L), eq(List.of(900L)), any(LocalDateTime.class));
        inOrder.verify(localProjectionDomainService).batchDeleteAdminUsers(1L, Set.of(7L));
        assertThat(PermissionChangeContext.snapshot().roleIds()).containsExactly(50L);
    }

    @Test
    void shouldRejectAndKeepProjection_whenTargetGrantRowsChangedConcurrently() {
        when(localProjectionDomainService.findProjectionResourceIds(1L, ResourceTypeCode.USER, Set.of("7")))
            .thenReturn(List.of(900L));
        // 共享方法内的授权行盘点与软删行数不一致：回收被拒
        when(resourceDeletionDomainService.recycleResourceFootprint(eq(1L), eq(List.of(900L)), any())).thenThrow(
            new BizException(AccessErrorCode.PERMISSION_NOT_FOUND.getCode(), "授权行在回收期间被并发改动，请重试"));

        assertThatThrownBy(() -> service.cleanupUserProjections(1L, Set.of(7L)))
            .isInstanceOf(BizException.class)
            .extracting(ex -> ((BizException) ex).getErrorCode())
            .isEqualTo(AccessErrorCode.PERMISSION_NOT_FOUND.getCode());

        verify(localProjectionDomainService, never()).batchDeleteAdminUsers(any(), any());
    }

    @Test
    void shouldSkipGrantRecycle_whenUserHasNoProjectionRow() {
        when(localProjectionDomainService.findProjectionResourceIds(1L, ResourceTypeCode.USER, Set.of("7")))
            .thenReturn(List.of());

        service.cleanupUserProjections(1L, Set.of(7L));

        verifyNoInteractions(resourceDeletionDomainService);
        verify(localProjectionDomainService).batchDeleteAdminUsers(1L, Set.of(7L));
    }

    @Test
    void shouldRecycleTargetGrantsThenSoftDeleteResources_whenSubjectUserProjectionDeleted() {
        when(localProjectionDomainService.findProjectionResourceIds(1L, ResourceTypeCode.USER, Set.of("7")))
            .thenReturn(List.of(900L));
        when(resourceDeletionDomainService.recycleResourceFootprint(eq(1L), eq(List.of(900L)), any()))
            .thenReturn(holdersOf50());

        // 外部主体删除（UserManageAppServiceImpl.deleteUsers）：主体行与 user_role 绑定行由调用方软删
        service.cleanupSubjectUserProjections(1L, Set.of(7L));

        InOrder inOrder = Mockito.inOrder(resourceDeletionDomainService, localProjectionDomainService);
        inOrder.verify(resourceDeletionDomainService).recycleResourceFootprint(
            eq(1L), eq(List.of(900L)), any(LocalDateTime.class));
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

        verifyNoInteractions(resourceDeletionDomainService);
        verify(localProjectionDomainService).softDeleteUserResources(1L, Set.of(7L));
    }

    @Test
    void shouldRegisterFootprintRolesAndServiceCodes_whenProjectionRowRecycled() {
        // 组织没有容器角色投影：受影响角色只来自足迹回收
        when(localProjectionDomainService.findAdminOrgRoleId(1L, 9L, 1)).thenReturn(null);
        when(localProjectionDomainService.findProjectionResourceIds(1L, ResourceTypeCode.ORG, Set.of("9")))
            .thenReturn(List.of(900L));
        // 投影行上有 API 映射行：映射行随行软删、所属服务编码与持有角色由共享方法盘点后返回
        when(resourceDeletionDomainService.recycleResourceFootprint(eq(1L), eq(List.of(900L)), any()))
            .thenReturn(new FootprintRecycleResult(Set.of(50L), Set.of("access-service")));

        service.cleanupOrgProjection(1L, 9L, 1);

        InOrder inOrder = Mockito.inOrder(resourceDeletionDomainService, localProjectionDomainService);
        inOrder.verify(resourceDeletionDomainService).recycleResourceFootprint(
            eq(1L), eq(List.of(900L)), any(LocalDateTime.class));
        inOrder.verify(localProjectionDomainService).deleteAdminOrg(1L, 9L, 1);
        assertThat(PermissionChangeContext.snapshot().roleIds()).containsExactly(50L);
        assertThat(PermissionChangeContext.snapshot().serviceCodes()).containsExactly("access-service");
    }

    @Test
    void shouldSoftDeleteBindingsThenHeldGrantsThenProjection_whenRoleDeleted() {
        when(subjectDomainService.findUserIdsByEffectiveRoles(1L, Set.of(123L))).thenReturn(Set.of(55L));
        when(localProjectionDomainService.findProjectionResourceIds(1L, ResourceTypeCode.ROLE, Set.of("123")))
            .thenReturn(List.of(900L));
        when(resourceDeletionDomainService.recycleResourceFootprint(eq(1L), eq(List.of(900L)), any()))
            .thenReturn(new FootprintRecycleResult(Set.of(), Set.of()));

        service.cleanupRoleProjections(1L, Set.of(123L));

        // 绑定行 → 角色持有的授权 → 投影行足迹（映射行与目标侧授权）→ 投影行
        InOrder inOrder = Mockito.inOrder(subjectDomainService, autoGrantMaterializationDomainService,
            resourceDeletionDomainService, localProjectionDomainService);
        inOrder.verify(subjectDomainService).softDeleteUserRolesByTargetRoleIds(
            eq(1L), eq(Set.of(123L)), any(LocalDateTime.class));
        inOrder.verify(autoGrantMaterializationDomainService).recycleRoleGrants(1L, Set.of(123L));
        inOrder.verify(resourceDeletionDomainService).recycleResourceFootprint(
            eq(1L), eq(List.of(900L)), any(LocalDateTime.class));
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
        // 没有 ORG 投影行：不进入足迹回收
        verifyNoInteractions(resourceDeletionDomainService);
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
            autoGrantMaterializationDomainService, resourceDeletionDomainService);
    }
}
