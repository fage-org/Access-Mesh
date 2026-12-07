package cn.ac.fage.accessmesh.access.user.service;

import cn.ac.fage.accessmesh.access.engine.AdminPermissionValidator;
import cn.ac.fage.accessmesh.access.engine.constant.OperationCode;
import cn.ac.fage.accessmesh.access.infrastructure.AccessRequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.PermissionChangeContext;
import cn.ac.fage.accessmesh.access.infrastructure.RequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.TenantContextHolder;
import cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport;
import cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport.TreeLockTarget;
import cn.ac.fage.accessmesh.access.infrastructure.dto.IdsReq;
import cn.ac.fage.accessmesh.access.org.service.OrgVisibilityQueryAppService;
import cn.ac.fage.accessmesh.access.org.service.domain.OrgDomainService;
import cn.ac.fage.accessmesh.access.org.service.domain.OrgTreeConfigDomainService;
import cn.ac.fage.accessmesh.access.org.service.domain.UserOrgDomainService;
import cn.ac.fage.accessmesh.access.projection.LocalProjectionDomainService;
import cn.ac.fage.accessmesh.access.projection.ProjectionCleanupDomainService;
import cn.ac.fage.accessmesh.access.type.enums.ResourceTypeCode;
import cn.ac.fage.accessmesh.access.user.entity.SysUser;
import cn.ac.fage.accessmesh.access.user.service.domain.TenantAdminContinuityDomainService;
import cn.ac.fage.accessmesh.access.user.service.domain.UserDomainService;
import cn.ac.fage.accessmesh.access.user.service.impl.UserWriteAppServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Set;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T-ACCESS-170（claude 外评 P2）：{@code deleteUser} 经统一清理软删指向 USER 投影行的目标侧授权，
 * 授权写入口（{@code PermissionGrantAppServiceImpl}）持的是 RESOURCE_ENTITY 树写锁——两段写入必须
 * 用同一把锁互斥，否则并发新增的授权成为孤儿行、并发撤回让删除报「回收期间被并发改动」。
 * <p>
 * 契约锁序：主体事务锁 → RESOURCE_ENTITY，且都先于入口内的任何读取与清理。
 * 旧实现（仅主体事务锁）下 RESOURCE_ENTITY 取锁断言必红。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
class UserWriteAppServiceDeleteLockTest {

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
    void shouldAcquireResourceEntityLockAfterSubjectTxnLock_beforeAnyReadOrCleanup() {
        when(orgTreeConfigDomainService.findDefaultConfigs(TENANT)).thenReturn(List.of());
        when(userDomainService.selectValidByIds(TENANT, Set.of(77L))).thenReturn(List.of(user(77L)));
        when(userOrgDomainService.findByUserIds(TENANT, List.of(77L))).thenReturn(List.of());

        service.deleteUser(new IdsReq(List.of(77L)));

        InOrder order = inOrder(tenantAdminContinuity, treeWriteLockSupport,
            permissionValidator, projectionCleanupDomainService);
        order.verify(tenantAdminContinuity).begin(TENANT);
        order.verify(treeWriteLockSupport).lockTreeWrites(TENANT, TreeLockTarget.RESOURCE_ENTITY);
        order.verify(permissionValidator).checkBatchInstanceLevel(
            ResourceTypeCode.USER, List.of("77"), OperationCode.DELETE);
        order.verify(projectionCleanupDomainService).cleanupUserProjections(TENANT, Set.of(77L));
        order.verify(tenantAdminContinuity).finish(any());
        // 删除不改组织/角色结构：不取更高序树锁
        verify(treeWriteLockSupport, never()).lockTreeWrites(any(), eq(TreeLockTarget.SYS_ORG));
        verify(treeWriteLockSupport, never()).lockTreeWrites(any(), eq(TreeLockTarget.ABSTRACT_ROLE));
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
