package cn.ac.fage.accessmesh.access.user.service;

import cn.ac.fage.accessmesh.access.engine.AdminPermissionValidator;
import cn.ac.fage.accessmesh.access.infrastructure.AccessRequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.PermissionChangeContext;
import cn.ac.fage.accessmesh.access.infrastructure.RequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.TenantContextHolder;
import cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport;
import cn.ac.fage.accessmesh.access.infrastructure.dto.IdsReq;
import cn.ac.fage.accessmesh.access.org.service.OrgVisibilityQueryAppService;
import cn.ac.fage.accessmesh.access.org.service.domain.OrgDomainService;
import cn.ac.fage.accessmesh.access.org.service.domain.OrgTreeConfigDomainService;
import cn.ac.fage.accessmesh.access.org.service.domain.UserOrgDomainService;
import cn.ac.fage.accessmesh.access.projection.LocalProjectionDomainService;
import cn.ac.fage.accessmesh.access.projection.ProjectionCleanupDomainService;
import cn.ac.fage.accessmesh.access.user.dto.req.UserUpdateReq;
import cn.ac.fage.accessmesh.access.user.dto.req.UserUpdateStatusReq;
import cn.ac.fage.accessmesh.access.user.entity.SysUser;
import cn.ac.fage.accessmesh.access.user.service.domain.TenantAdminContinuityDomainService;
import cn.ac.fage.accessmesh.access.user.service.domain.UserDomainService;
import cn.ac.fage.accessmesh.access.user.service.impl.UserWriteAppServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T-ACCESS-170：停用/删除租户用户须登记「提交后吊销原生会话」。
 * <p>
 * 单测直接绑定 {@link PermissionChangeContext}（生产由 @PermissionChange AOP 绑定），
 * 断言各入口登记的待登出登录 ID；提交后登出的执行由 PermissionChangeAspectTest 覆盖。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
class UserSessionRevocationRegistrationTest {

    private static final Long TENANT = 1L;
    private static final Long OPERATOR = 900L;

    @Mock private UserDomainService userDomainService;
    @Mock private UserOrgDomainService userOrgDomainService;
    @Mock private OrgTreeConfigDomainService orgTreeConfigDomainService;
    @Mock private OrgDomainService orgDomainService;
    @Mock private AdminPermissionValidator permissionValidator;
    @Mock private OrgVisibilityQueryAppService orgVisibilityQueryService;
    @Mock private LocalProjectionDomainService localProjectionDomainService;
    @Mock private ProjectionCleanupDomainService projectionCleanupDomainService;
    @Mock private TreeWriteLockSupport treeWriteLockSupport;
    @Mock private TenantAdminContinuityDomainService tenantAdminContinuity;

    private UserWriteAppServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new UserWriteAppServiceImpl(userDomainService, userOrgDomainService,
            orgTreeConfigDomainService, orgDomainService, permissionValidator, orgVisibilityQueryService,
            localProjectionDomainService, projectionCleanupDomainService, treeWriteLockSupport,
            tenantAdminContinuity);
        TenantContextHolder.setTenantId(TENANT);
        AccessRequestContext.bind(RequestContext.user(TENANT, OPERATOR));
        PermissionChangeContext.bindIfAbsent();
    }

    @AfterEach
    void tearDown() {
        PermissionChangeContext.clear();
        AccessRequestContext.clear();
        TenantContextHolder.clear();
    }

    @Test
    void shouldRegisterDisabledUsersForLogout_whenEnableEndpointDisables() {
        when(orgTreeConfigDomainService.findDefaultConfigs(TENANT)).thenReturn(List.of());
        when(userDomainService.selectValidByIds(TENANT, Set.of(77L, 88L)))
            .thenReturn(List.of(user(77L), user(88L)));
        when(localProjectionDomainService.batchFindAdminUserIds(TENANT, Set.of(77L, 88L)))
            .thenReturn(Map.of(77L, 901L, 88L, 902L));

        service.updateStatus(new UserUpdateStatusReq(List.of(77L, 88L), 0));

        assertThat(PermissionChangeContext.snapshot().logoutUserIds()).containsExactlyInAnyOrder(77L, 88L);
    }

    @Test
    void shouldNotRegisterLogout_whenEnableEndpointEnables() {
        when(orgTreeConfigDomainService.findDefaultConfigs(TENANT)).thenReturn(List.of());
        when(userDomainService.selectValidByIds(TENANT, Set.of(77L))).thenReturn(List.of(user(77L)));

        service.updateStatus(new UserUpdateStatusReq(List.of(77L), 1));

        assertThat(PermissionChangeContext.snapshot().logoutUserIds()).isEmpty();
    }

    @Test
    void shouldNotRegisterLogout_whenNoTargetUserExists() {
        when(orgTreeConfigDomainService.findDefaultConfigs(TENANT)).thenReturn(List.of());
        when(userDomainService.selectValidByIds(TENANT, Set.of(77L))).thenReturn(List.of());

        service.updateStatus(new UserUpdateStatusReq(List.of(77L), 0));

        assertThat(PermissionChangeContext.snapshot().logoutUserIds()).isEmpty();
    }

    @Test
    void shouldRegisterUserForLogout_whenUpdateEndpointDisables() {
        when(userDomainService.selectValidById(TENANT, 77L)).thenReturn(user(77L));
        when(localProjectionDomainService.upsertAdminUser(anyLong(), anyLong(), anyString(), anyBoolean()))
            .thenReturn(901L);

        service.updateUser(new UserUpdateReq(77L, null, null, null, 0, null, null));

        assertThat(PermissionChangeContext.snapshot().logoutUserIds()).containsExactly(77L);
    }

    @Test
    void shouldNotRegisterLogout_whenUpdateEndpointEnablesOrKeepsProfile() {
        when(userDomainService.selectValidById(TENANT, 77L)).thenReturn(user(77L));
        when(localProjectionDomainService.upsertAdminUser(anyLong(), anyLong(), anyString(), anyBoolean()))
            .thenReturn(901L);

        service.updateUser(new UserUpdateReq(77L, null, null, null, 1, null, null));

        assertThat(PermissionChangeContext.snapshot().logoutUserIds()).isEmpty();
    }

    @Test
    void shouldCleanupProjectionsAndRegisterLogout_whenUserDeleted() {
        when(orgTreeConfigDomainService.findDefaultConfigs(TENANT)).thenReturn(List.of());
        when(userDomainService.selectValidByIds(TENANT, Set.of(77L))).thenReturn(List.of(user(77L)));
        when(userOrgDomainService.findByUserIds(TENANT, List.of(77L))).thenReturn(List.of());
        when(localProjectionDomainService.batchFindAdminUserIds(TENANT, Set.of(77L)))
            .thenReturn(Map.of(77L, 901L));

        service.deleteUser(new IdsReq(List.of(77L)));

        // 投影级联清理走统一清理服务（T-ACCESS-170），并登记提交后登出
        verify(projectionCleanupDomainService).cleanupUserProjections(TENANT, Set.of(77L));
        assertThat(PermissionChangeContext.snapshot().logoutUserIds()).containsExactly(77L);
    }

    private static SysUser user(Long id) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setTenantId(TENANT);
        user.setName("用户" + id);
        user.setStatus(1);
        return user;
    }
}
