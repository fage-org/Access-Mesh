package cn.ac.fage.accessmesh.access.menu.service.impl;

import cn.ac.fage.accessmesh.access.auth.dto.UserInfoResp;
import cn.ac.fage.accessmesh.access.menu.dto.resp.UserMenuResp;
import cn.ac.fage.accessmesh.access.menu.service.impl.UserMenuQueryAppServiceImpl;
import cn.ac.fage.accessmesh.access.menu.mapper.UserMenuQueryMapper;
import cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService;
import cn.ac.fage.accessmesh.access.menu.dto.projection.MenuProjection;
import cn.ac.fage.accessmesh.access.menu.dto.projection.UserOrgProjection;
import cn.ac.fage.accessmesh.access.role.dto.projection.UserRoleProjection;
import cn.ac.fage.accessmesh.access.infrastructure.TenantContextHolder;
import cn.ac.fage.accessmesh.access.sync.guard.LocalProjectionOwner;
import cn.ac.fage.accessmesh.access.resource.dto.req.ResourceResolveKey;
import cn.ac.fage.accessmesh.access.engine.service.PermissionViewAppService;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.perm.common.dto.req.UserEffectivePermissionCodesReq;
import cn.ac.fage.accessmesh.perm.common.dto.resp.UserEffectivePermissionCodesResp;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 用户菜单聚合查询服务（跨域只读）行为测试。
 * <p>
 * 覆盖 v3.5 §4.1 菜单可见性派生公式（业务菜单资源匹配 / scopeAll 全范围 / 纯展示全员可见 /
 * DIR 剪枝 / HIDDEN 排除）、菜单树构建默认值与过滤、聚合读取失败的表达。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
class UserMenuQueryAppServiceImplTest {

    private static final Long TENANT = 1L;
    private static final Long USER = 100L;
    private static final String SUBJECT = LocalProjectionOwner.SUBJECT_LOCAL_USER;

    @Mock private UserMenuQueryMapper userMenuQueryMapper;
    @Mock private SubjectDomainService subjectDomainService;
    @Mock private PermissionViewAppService permissionViewAppService;
    @Mock private TypeResolutionService typeResolutionService;

    private UserMenuQueryAppServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new UserMenuQueryAppServiceImpl(
            userMenuQueryMapper, subjectDomainService, permissionViewAppService, typeResolutionService);
        TenantContextHolder.setTenantId(TENANT);
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
    }

    @Test
    @DisplayName("perm 串下发白名单包含前端消费的独立权限码（防再犯回归锁，T-PERM-025 P0 教训）")
    void effectivePermissionWhitelistCoversFrontendConsumedCodes() throws Exception {
        // 新增独立权限码若漏加 EFFECTIVE_PERMISSION_CODE_RESOURCE_TYPES，前端 hasPerms 永远拿不到该串
        //（页面按钮/路由静默消失，DB 授权真实存在也无效）——反射锁定关键成员防止再漏。
        var field = UserMenuQueryAppServiceImpl.class.getDeclaredField("EFFECTIVE_PERMISSION_CODE_RESOURCE_TYPES");
        field.setAccessible(true);
        @SuppressWarnings("unchecked")
        java.util.List<String> whitelist = (java.util.List<String>) field.get(null);
        // 前端 grep 权限串全集（2026-08-28）：任一缺失即对应页面按钮真实链路隐藏
        org.assertj.core.api.Assertions.assertThat(whitelist).contains(
            "ORG", "USER", "ROLE", "TYPE_DEFINITION", "RESOURCE", "OPERATION", "CONDITION",
            "CONFLICT_RULE", "DEPENDENCY", "DOMAIN", "SERVICE", "SYSTEM_CONFIG", "OPERATION_LOG",
            "PERMISSION_CHANGE_LOG");
    }

    @Nested
    @DisplayName("loadUserRolesAndPermissions")
    class LoadUserRolesAndPermissions {

        @Test
        @DisplayName("聚合组织关系、角色名与权限码")
        void aggregatesUserContext() {
            when(userMenuQueryMapper.selectUserOrgsByUserIds(TENANT, List.of(USER)))
                .thenReturn(List.of(
                    new UserOrgProjection(USER, 10L, true),
                    new UserOrgProjection(USER, 20L, false)));
            when(typeResolutionService.resolveUserId(TENANT, SUBJECT, "100")).thenReturn(9000L);
            when(subjectDomainService.selectUserRoleProjections(eq(TENANT), eq(9000L), any()))
                .thenReturn(List.of(new UserRoleProjection(null, "ROLE", 6, "r-1", "基础管理员", null, null, null)));
            when(permissionViewAppService.getEffectivePermissionCodes(eq(TENANT), any(UserEffectivePermissionCodesReq.class)))
                .thenReturn(new UserEffectivePermissionCodesResp(List.of("USER:VIEW", "ORG:VIEW")));

            UserInfoResp result = service.loadUserRolesAndPermissions(USER);

            assertThat(result.userId()).isEqualTo(USER);
            assertThat(result.orgs()).hasSize(2);
            assertThat(result.orgs().get(0).orgId()).isEqualTo(10L);
            assertThat(result.orgs().get(0).isPrimary()).isTrue();
            assertThat(result.roles()).extracting(UserInfoResp.RoleInfo::roleName)
                .containsExactly("基础管理员");
            assertThat(result.permissions()).containsExactly("USER:VIEW", "ORG:VIEW");
        }

        @Test
        @DisplayName("解析不到投影主体不是读取失败：按无角色处理，权限码照常聚合")
        void shouldReturnEmptyRoles_whenSubjectNotProjected() {
            when(userMenuQueryMapper.selectUserOrgsByUserIds(TENANT, List.of(USER)))
                .thenReturn(List.of());
            when(typeResolutionService.resolveUserId(TENANT, SUBJECT, "100")).thenReturn(null);
            when(permissionViewAppService.getEffectivePermissionCodes(eq(TENANT), any(UserEffectivePermissionCodesReq.class)))
                .thenReturn(new UserEffectivePermissionCodesResp(List.of("USER:VIEW")));

            UserInfoResp result = service.loadUserRolesAndPermissions(USER);

            assertThat(result.roles()).isEmpty();
            assertThat(result.permissions()).containsExactly("USER:VIEW");
            verifyNoInteractions(subjectDomainService);
        }

        @Test
        @DisplayName("主体解析读取失败原样抛出，不降级为空角色")
        void shouldPropagate_whenSubjectResolutionFails() {
            when(userMenuQueryMapper.selectUserOrgsByUserIds(TENANT, List.of(USER)))
                .thenReturn(List.of());
            RuntimeException failure = new RuntimeException("subject resolution failure");
            when(typeResolutionService.resolveUserId(TENANT, SUBJECT, "100")).thenThrow(failure);

            assertThatThrownBy(() -> service.loadUserRolesAndPermissions(USER)).isSameAs(failure);
        }

        @Test
        @DisplayName("角色投影读取失败原样抛出，不降级为空角色")
        void shouldPropagate_whenRoleProjectionReadFails() {
            when(userMenuQueryMapper.selectUserOrgsByUserIds(TENANT, List.of(USER)))
                .thenReturn(List.of());
            when(typeResolutionService.resolveUserId(TENANT, SUBJECT, "100")).thenReturn(9000L);
            RuntimeException failure = new RuntimeException("role projection read failure");
            when(subjectDomainService.selectUserRoleProjections(eq(TENANT), eq(9000L), any()))
                .thenThrow(failure);

            assertThatThrownBy(() -> service.loadUserRolesAndPermissions(USER)).isSameAs(failure);
        }

        @Test
        @DisplayName("权限码读取失败原样抛出，不降级为空权限")
        void shouldPropagate_whenPermissionCodesReadFails() {
            when(userMenuQueryMapper.selectUserOrgsByUserIds(TENANT, List.of(USER)))
                .thenReturn(List.of());
            when(typeResolutionService.resolveUserId(TENANT, SUBJECT, "100")).thenReturn(9000L);
            when(subjectDomainService.selectUserRoleProjections(eq(TENANT), eq(9000L), any()))
                .thenReturn(List.of());
            RuntimeException failure = new RuntimeException("permission codes read failure");
            when(permissionViewAppService.getEffectivePermissionCodes(eq(TENANT), any(UserEffectivePermissionCodesReq.class)))
                .thenThrow(failure);

            assertThatThrownBy(() -> service.loadUserRolesAndPermissions(USER)).isSameAs(failure);
        }
    }

    @Nested
    @DisplayName("buildUserMenuTree（v3.5 §4.1 派生公式）")
    class BuildUserMenuTree {

        private void mockUserContext() {
            when(userMenuQueryMapper.selectUserOrgsByUserIds(TENANT, List.of(USER))).thenReturn(List.of());
            when(typeResolutionService.resolveUserId(TENANT, SUBJECT, "100")).thenReturn(9000L);
            when(subjectDomainService.selectUserRoleProjections(eq(TENANT), eq(9000L), any()))
                .thenReturn(List.of());
            when(permissionViewAppService.getEffectivePermissionCodes(eq(TENANT), any(UserEffectivePermissionCodesReq.class)))
                .thenReturn(new UserEffectivePermissionCodesResp(List.of()));
        }

        private void stubMenusWithBusinessAndPlain() {
            when(userMenuQueryMapper.selectMenus(TENANT)).thenReturn(List.of(
                new MenuProjection(1L, null, "MENU", "业务菜单", "/biz", null, 1, 1, "USER", "100"),
                new MenuProjection(2L, null, "MENU", "纯展示", "/plain", null, 2, 1, null, null)));
        }

        private void stubEmptyResourceAccess() {
            when(permissionViewAppService.getEffectiveResourceAccess(eq(TENANT), any(UserEffectivePermissionCodesReq.class)))
                .thenReturn(new PermissionViewAppService.EffectiveResourceAccess(Set.of(), Set.of(), Map.of()));
        }

        @Test
        @DisplayName("业务菜单按资源实例匹配派生，纯展示全员可见，DIR 剪枝，HIDDEN 排除")
        void derivedVisibility() {
            mockUserContext();
            when(userMenuQueryMapper.selectMenus(TENANT)).thenReturn(List.of(
                new MenuProjection(1L, null, "DIR", "系统管理", "/system", "setting", 1, 1, null, null),
                new MenuProjection(2L, 1L, "MENU", "用户管理", "/system/user", null, 2, 1, "USER", "100"),
                new MenuProjection(3L, 1L, "MENU", "组织管理", "/system/org", null, 3, 1, "ORG", "200"),
                new MenuProjection(4L, null, "MENU", "纯展示菜单", "/plain", null, 4, 1, null, null),
                new MenuProjection(5L, null, "HIDDEN", "隐藏路由", "/hidden", null, 5, 1, "USER", "100"),
                new MenuProjection(6L, null, "MENU", "停用菜单", "/disabled", null, 6, 0, "USER", "100"),
                new MenuProjection(7L, 1L, "MENU", "无权限菜单", "/no-perm", null, 7, 1, "ORG", "300")));
            // 有效资源访问事实：USER:100 有权限（实例匹配），ORG 类型 scopeAll 全范围
            when(permissionViewAppService.getEffectiveResourceAccess(eq(TENANT), any(UserEffectivePermissionCodesReq.class)))
                .thenReturn(new PermissionViewAppService.EffectiveResourceAccess(
                    Set.of(2), Set.of(9001L), Map.of(1, Set.of(9001L)))); // typeValue 2 = ORG（scopeAll），USER:100 → entity 9001（instanceIdsByType: USER 类型实例分组）
            when(typeResolutionService.batchResolveTypeValues(eq(TENANT), eq("resource_type"), anySet()))
                .thenReturn(Map.of("USER", 1, "ORG", 2));
            when(typeResolutionService.batchResolveResourceIds(eq(TENANT), anyList()))
                .thenReturn(Map.of(
                    new ResourceResolveKey("USER", "100", null, null), 9001L,
                    new ResourceResolveKey("ORG", "200", null, null), 9002L,
                    new ResourceResolveKey("ORG", "300", null, null), 9003L));

            UserMenuResp result = service.buildUserMenuTree(USER);

            // 可见：DIR(1)（子菜单可见 → 剪枝保留）；菜单 2（USER:100 实例匹配 9001）；
            // 菜单 3 与 7（ORG 类型 scopeAll 全范围 → 该类型所有资源可见）；菜单 4（纯展示）
            // 不可见：5（HIDDEN 不进 menus[]）、6（status=0）
            assertThat(result.menus()).hasSize(2);
            UserMenuResp.MenuRouteItem dir = result.menus().get(0);
            assertThat(dir.path()).isEqualTo("/system");
            assertThat(dir.name()).endsWith("Parent");
            assertThat(dir.component()).isNull();
            assertThat(dir.meta().title()).isEqualTo("系统管理");
            assertThat(dir.meta().showLink()).isTrue();
            assertThat(dir.meta().keepAlive()).isFalse();
            assertThat(dir.meta().auths()).isNull();
            assertThat(dir.children()).extracting(UserMenuResp.MenuRouteItem::path)
                .containsExactly("/system/user", "/system/org", "/no-perm");
            // 纯展示菜单在顶层
            assertThat(result.menus()).extracting(UserMenuResp.MenuRouteItem::path)
                .contains("/plain");
            assertThat(result.menus()).extracting(UserMenuResp.MenuRouteItem::path)
                .doesNotContain("/hidden", "/disabled");
        }

        @Test
        @DisplayName("全业务菜单：未解析资源且非 scopeAll → 不可见（fail-closed）")
        void unresolvedResource_failClosed() {
            mockUserContext();
            when(userMenuQueryMapper.selectMenus(TENANT)).thenReturn(List.of(
                new MenuProjection(1L, null, "MENU", "无投影资源", "/x", null, 1, 1, "USER", "999")));
            when(permissionViewAppService.getEffectiveResourceAccess(eq(TENANT), any(UserEffectivePermissionCodesReq.class)))
                .thenReturn(new PermissionViewAppService.EffectiveResourceAccess(Set.of(), Set.of(), Map.of()));
            when(typeResolutionService.batchResolveTypeValues(eq(TENANT), eq("resource_type"), anySet()))
                .thenReturn(Map.of("USER", 1));
            when(typeResolutionService.batchResolveResourceIds(eq(TENANT), anyList()))
                .thenReturn(Map.of()); // 资源无投影

            UserMenuResp result = service.buildUserMenuTree(USER);

            assertThat(result.menus()).isEmpty();
        }

        @Test
        @DisplayName("DIR 无可见子节点时剪枝（不渲染空目录）")
        void dirWithNoVisibleChild_pruned() {
            mockUserContext();
            when(userMenuQueryMapper.selectMenus(TENANT)).thenReturn(List.of(
                new MenuProjection(1L, null, "DIR", "空目录", "/empty", null, 1, 1, null, null),
                new MenuProjection(2L, 1L, "MENU", "不可见子", "/empty/x", null, 2, 1, "USER", "999")));
            when(permissionViewAppService.getEffectiveResourceAccess(eq(TENANT), any(UserEffectivePermissionCodesReq.class)))
                .thenReturn(new PermissionViewAppService.EffectiveResourceAccess(Set.of(), Set.of(), Map.of()));
            when(typeResolutionService.batchResolveTypeValues(eq(TENANT), eq("resource_type"), anySet()))
                .thenReturn(Map.of("USER", 1));
            when(typeResolutionService.batchResolveResourceIds(eq(TENANT), anyList()))
                .thenReturn(Map.of());

            UserMenuResp result = service.buildUserMenuTree(USER);

            assertThat(result.menus()).isEmpty();
        }

        @Test
        @DisplayName("组织关系读取失败原样抛出，不返回空角色权限的菜单树")
        void shouldPropagate_whenOrgReadFails() {
            RuntimeException failure = new RuntimeException("org read failure");
            when(userMenuQueryMapper.selectUserOrgsByUserIds(TENANT, List.of(USER))).thenThrow(failure);

            assertThatThrownBy(() -> service.buildUserMenuTree(USER)).isSameAs(failure);
        }

        @Test
        @DisplayName("权限码读取失败原样抛出，不返回空权限码的菜单树")
        void shouldPropagate_whenPermissionCodesReadFails() {
            when(userMenuQueryMapper.selectUserOrgsByUserIds(TENANT, List.of(USER))).thenReturn(List.of());
            when(typeResolutionService.resolveUserId(TENANT, SUBJECT, "100")).thenReturn(9000L);
            when(subjectDomainService.selectUserRoleProjections(eq(TENANT), eq(9000L), any()))
                .thenReturn(List.of());
            RuntimeException failure = new RuntimeException("permission codes read failure");
            when(permissionViewAppService.getEffectivePermissionCodes(eq(TENANT), any(UserEffectivePermissionCodesReq.class)))
                .thenThrow(failure);

            assertThatThrownBy(() -> service.buildUserMenuTree(USER)).isSameAs(failure);
        }

        @Test
        @DisplayName("有效资源访问读取失败原样抛出，不降级为纯展示菜单")
        void shouldPropagate_whenResourceAccessReadFails() {
            mockUserContext();
            stubMenusWithBusinessAndPlain();
            RuntimeException failure = new RuntimeException("resource access read failure");
            when(permissionViewAppService.getEffectiveResourceAccess(eq(TENANT), any(UserEffectivePermissionCodesReq.class)))
                .thenThrow(failure);

            assertThatThrownBy(() -> service.buildUserMenuTree(USER)).isSameAs(failure);
        }

        @Test
        @DisplayName("类型值解析失败原样抛出，不降级为纯展示菜单")
        void shouldPropagate_whenTypeValueResolutionFails() {
            mockUserContext();
            stubMenusWithBusinessAndPlain();
            stubEmptyResourceAccess();
            RuntimeException failure = new RuntimeException("type value resolution failure");
            when(typeResolutionService.batchResolveTypeValues(eq(TENANT), eq("resource_type"), anySet()))
                .thenThrow(failure);

            assertThatThrownBy(() -> service.buildUserMenuTree(USER)).isSameAs(failure);
        }

        @Test
        @DisplayName("资源实例解析失败原样抛出，不降级为纯展示菜单")
        void shouldPropagate_whenResourceResolutionFails() {
            mockUserContext();
            stubMenusWithBusinessAndPlain();
            stubEmptyResourceAccess();
            when(typeResolutionService.batchResolveTypeValues(eq(TENANT), eq("resource_type"), anySet()))
                .thenReturn(Map.of("USER", 1));
            RuntimeException failure = new RuntimeException("resource resolution failure");
            when(typeResolutionService.batchResolveResourceIds(eq(TENANT), anyList())).thenThrow(failure);

            assertThatThrownBy(() -> service.buildUserMenuTree(USER)).isSameAs(failure);
        }

        @Test
        @DisplayName("半缺失资源链接（resource_type 非空、resource_code 为空）无 scopeAll → fail-closed 不可见")
        void halfMissingResourceLink_withoutScopeAll_failClosed() {
            mockUserContext();
            when(userMenuQueryMapper.selectMenus(TENANT)).thenReturn(List.of(
                new MenuProjection(1L, null, "MENU", "缺实例菜单", "/missing-instance", null, 1, 1, "USER", null)));
            // 该类型无 scopeAll，且 code 为空 resolve 不到实例
            when(permissionViewAppService.getEffectiveResourceAccess(eq(TENANT), any(UserEffectivePermissionCodesReq.class)))
                .thenReturn(new PermissionViewAppService.EffectiveResourceAccess(Set.of(), Set.of(), Map.of()));
            when(typeResolutionService.batchResolveTypeValues(eq(TENANT), eq("resource_type"), anySet()))
                .thenReturn(Map.of("USER", 1));
            when(typeResolutionService.batchResolveResourceIds(eq(TENANT), anyList()))
                .thenReturn(Map.of());

            UserMenuResp result = service.buildUserMenuTree(USER);

            // 不得按纯展示 fail-open 全员可见
            assertThat(result.menus()).isEmpty();
        }

        @Test
        @DisplayName("T-ACCESS-052 类型页菜单该类型有任一直接实例授权 → 可见（实例准入）")
        void typeLevelMenu_withTypeInstanceGrant_visible() {
            mockUserContext();
            // SERVICE 类型页菜单（resourceCode=null，种子「服务与接口」形态）
            when(userMenuQueryMapper.selectMenus(TENANT)).thenReturn(List.of(
                new MenuProjection(1L, null, "MENU", "服务与接口", "/system/service-interface", null, 1, 1, "SERVICE", null)));
            // 无 SERVICE scopeAll，但持 SERVICE 类型直接实例授权（instanceIdsByType: typeValue 8 → 实例 9100）
            when(permissionViewAppService.getEffectiveResourceAccess(eq(TENANT), any(UserEffectivePermissionCodesReq.class)))
                .thenReturn(new PermissionViewAppService.EffectiveResourceAccess(
                    Set.of(), Set.of(9100L), Map.of(8, Set.of(9100L))));
            when(typeResolutionService.batchResolveTypeValues(eq(TENANT), eq("resource_type"), anySet()))
                .thenReturn(Map.of("SERVICE", 8));
            when(typeResolutionService.batchResolveResourceIds(eq(TENANT), anyList()))
                .thenReturn(Map.of());

            UserMenuResp result = service.buildUserMenuTree(USER);

            // 旧实现：resourceCode=null → resolved 无命中 → fail-closed 不可见（本用例红）；
            // 新行为：有限管理员持实例授权即见目录入口
            assertThat(result.menus()).extracting(UserMenuResp.MenuRouteItem::path)
                .containsExactly("/system/service-interface");
        }

        @Test
        @DisplayName("T-ACCESS-052 无角色用户（empty 访问事实）+ 未知类型菜单行 → 不可见不 500（NPE 回归锁）")
        void typeLevelMenu_emptyAccessAndUnknownType_noNpe() {
            mockUserContext();
            // 菜单行引用未知 resource_type（如已删类型）：typeValue=null；
            // 无角色用户 getEffectiveResourceAccess 走 EffectiveResourceAccess.empty()（不可变 Map.of()），
            // 旧实现 get(null) 抛 NPE → 登录菜单 500（评审 P2-1）
            when(userMenuQueryMapper.selectMenus(TENANT)).thenReturn(List.of(
                new MenuProjection(1L, null, "MENU", "未知类型页", "/ghost-type", null, 1, 1, "GHOST_TYPE", null)));
            when(permissionViewAppService.getEffectiveResourceAccess(eq(TENANT), any(UserEffectivePermissionCodesReq.class)))
                .thenReturn(PermissionViewAppService.EffectiveResourceAccess.empty());
            when(typeResolutionService.batchResolveTypeValues(eq(TENANT), eq("resource_type"), anySet()))
                .thenReturn(Map.of());
            when(typeResolutionService.batchResolveResourceIds(eq(TENANT), anyList()))
                .thenReturn(Map.of());

            UserMenuResp result = service.buildUserMenuTree(USER);

            assertThat(result.menus()).isEmpty();
        }

        @Test
        @DisplayName("T-ACCESS-052 类型页菜单实例授权属其他类型（菜单类型分组空）→ 不可见")
        void typeLevelMenu_instanceGrantOnOtherType_invisible() {
            mockUserContext();
            when(userMenuQueryMapper.selectMenus(TENANT)).thenReturn(List.of(
                new MenuProjection(1L, null, "MENU", "服务与接口", "/system/service-interface", null, 1, 1, "SERVICE", null)));
            // 实例授权在 USER 类型（typeValue 1），SERVICE 类型（typeValue 8）无直接实例
            when(permissionViewAppService.getEffectiveResourceAccess(eq(TENANT), any(UserEffectivePermissionCodesReq.class)))
                .thenReturn(new PermissionViewAppService.EffectiveResourceAccess(
                    Set.of(), Set.of(9001L), Map.of(1, Set.of(9001L))));
            when(typeResolutionService.batchResolveTypeValues(eq(TENANT), eq("resource_type"), anySet()))
                .thenReturn(Map.of("SERVICE", 8));
            when(typeResolutionService.batchResolveResourceIds(eq(TENANT), anyList()))
                .thenReturn(Map.of());

            UserMenuResp result = service.buildUserMenuTree(USER);

            // 菜单准入按挂接类型判定，其他类型的实例授权不点亮入口
            assertThat(result.menus()).isEmpty();
        }

        @Test
        @DisplayName("半缺失资源链接（resource_code 为空）但该资源类型有 scopeAll → 可见")
        void halfMissingResourceLink_withScopeAll_visible() {
            mockUserContext();
            when(userMenuQueryMapper.selectMenus(TENANT)).thenReturn(List.of(
                new MenuProjection(1L, null, "MENU", "类型级菜单", "/type-level", null, 1, 1, "ORG", null)));
            // ORG 类型 scopeAll 全范围授权（typeValue=2）
            when(permissionViewAppService.getEffectiveResourceAccess(eq(TENANT), any(UserEffectivePermissionCodesReq.class)))
                .thenReturn(new PermissionViewAppService.EffectiveResourceAccess(Set.of(2), Set.of(), Map.of()));
            when(typeResolutionService.batchResolveTypeValues(eq(TENANT), eq("resource_type"), anySet()))
                .thenReturn(Map.of("ORG", 2));
            when(typeResolutionService.batchResolveResourceIds(eq(TENANT), anyList()))
                .thenReturn(Map.of());

            UserMenuResp result = service.buildUserMenuTree(USER);

            assertThat(result.menus()).extracting(UserMenuResp.MenuRouteItem::path)
                .containsExactly("/type-level");
        }

        @Test
        @DisplayName("EXTERNAL/IFRAME 且 resource_type 为空 → fail-closed 不可见（不按纯展示放行）")
        void externalIframe_withoutResource_failClosed() {
            mockUserContext();
            when(userMenuQueryMapper.selectMenus(TENANT)).thenReturn(List.of(
                new MenuProjection(1L, null, "EXTERNAL", "外链", "https://x", null, 1, 1, null, null),
                new MenuProjection(2L, null, "IFRAME", "内嵌", "/iframe", null, 2, 1, null, null)));
            // 两个菜单 resource_type 均空 → 不进业务匹配、不入 visible（fail-closed）；
            // businessMenus 为空 → 提前返回，不触发 getEffectiveResourceAccess / 类型解析

            UserMenuResp result = service.buildUserMenuTree(USER);

            assertThat(result.menus()).isEmpty();
        }

        @Test
        @DisplayName("未知 menu_type + 关联可访问资源 → 仍不可见（fail-closed，不按业务菜单误放行）")
        void unknownMenuType_withAccessibleResource_failClosed() {
            mockUserContext();
            when(userMenuQueryMapper.selectMenus(TENANT)).thenReturn(List.of(
                new MenuProjection(1L, null, "GADGET", "未知类型", "/gadget", null, 1, 1, "USER", "100")));
            // 即便 USER:100 是用户可访问的资源实例，未知 menu_type 也不得进入业务匹配

            UserMenuResp result = service.buildUserMenuTree(USER);

            assertThat(result.menus()).isEmpty();
        }

        @Test
        @DisplayName("未知 menu_type + resource_type 为空 → 不可见（fail-closed，不按纯展示放行）")
        void unknownMenuType_withoutResource_failClosed() {
            mockUserContext();
            when(userMenuQueryMapper.selectMenus(TENANT)).thenReturn(List.of(
                new MenuProjection(1L, null, "GADGET", "未知类型", "/gadget", null, 1, 1, null, null)));
            // 未知类型既非纯展示 MENU 也非 DIR，不得全员可见

            UserMenuResp result = service.buildUserMenuTree(USER);

            assertThat(result.menus()).isEmpty();
        }

        @Test
        @DisplayName("EXTERNAL/IFRAME 派生同业务 MENU：资源实例匹配即可见，frameSrc 取 path")
        void externalIframe_withResourceMatch_visible() {
            mockUserContext();
            when(userMenuQueryMapper.selectMenus(TENANT)).thenReturn(List.of(
                new MenuProjection(1L, null, "EXTERNAL", "外链", "https://x", null, 1, 1, "USER", "100"),
                new MenuProjection(2L, null, "IFRAME", "内嵌", "/iframe", null, 2, 1, "USER", "100")));
            when(permissionViewAppService.getEffectiveResourceAccess(eq(TENANT), any(UserEffectivePermissionCodesReq.class)))
                .thenReturn(new PermissionViewAppService.EffectiveResourceAccess(Set.of(), Set.of(9001L), Map.of(1, Set.of(9001L))));
            when(typeResolutionService.batchResolveTypeValues(eq(TENANT), eq("resource_type"), anySet()))
                .thenReturn(Map.of("USER", 1));
            when(typeResolutionService.batchResolveResourceIds(eq(TENANT), anyList()))
                .thenReturn(Map.of(new ResourceResolveKey("USER", "100", null, null), 9001L));

            UserMenuResp result = service.buildUserMenuTree(USER);

            assertThat(result.menus()).hasSize(2);
            assertThat(result.menus()).extracting(UserMenuResp.MenuRouteItem::path)
                .containsExactly("https://x", "/iframe");
            // external/iframe 时 frameSrc = path（外链跳转 / iframe 嵌入地址）
            assertThat(result.menus()).extracting(m -> m.meta().frameSrc())
                .containsExactly("https://x", "/iframe");
        }

        @Test
        @DisplayName("DIR 带 resource_type 仍由子节点决定：自身资源不匹配不丢子树")
        void dirWithResourceType_keptWhenChildVisible() {
            mockUserContext();
            when(userMenuQueryMapper.selectMenus(TENANT)).thenReturn(List.of(
                // DIR 自身带 USER:999（无可访问资源），不得按业务菜单 fail-closed 丢整棵子树
                new MenuProjection(1L, null, "DIR", "目录", "/dir", null, 1, 1, "USER", "999"),
                new MenuProjection(2L, 1L, "MENU", "子菜单", "/dir/child", null, 2, 1, "USER", "100")));
            when(permissionViewAppService.getEffectiveResourceAccess(eq(TENANT), any(UserEffectivePermissionCodesReq.class)))
                .thenReturn(new PermissionViewAppService.EffectiveResourceAccess(Set.of(), Set.of(9001L), Map.of(1, Set.of(9001L))));
            when(typeResolutionService.batchResolveTypeValues(eq(TENANT), eq("resource_type"), anySet()))
                .thenReturn(Map.of("USER", 1));
            when(typeResolutionService.batchResolveResourceIds(eq(TENANT), anyList()))
                .thenReturn(Map.of(new ResourceResolveKey("USER", "100", null, null), 9001L));

            UserMenuResp result = service.buildUserMenuTree(USER);

            assertThat(result.menus()).hasSize(1);
            assertThat(result.menus().get(0).path()).isEqualTo("/dir");
            assertThat(result.menus().get(0).children()).extracting(UserMenuResp.MenuRouteItem::path)
                .containsExactly("/dir/child");
        }

        @Test
        @DisplayName("DIR 带 resource_type 但无可见子节点 → 仍剪枝（不因自身资源渲染空目录）")
        void dirWithResourceType_noVisibleChild_pruned() {
            mockUserContext();
            when(userMenuQueryMapper.selectMenus(TENANT)).thenReturn(List.of(
                new MenuProjection(1L, null, "DIR", "目录", "/dir", null, 1, 1, "USER", "999"),
                new MenuProjection(2L, 1L, "MENU", "子菜单", "/dir/child", null, 2, 1, "USER", "999")));
            when(permissionViewAppService.getEffectiveResourceAccess(eq(TENANT), any(UserEffectivePermissionCodesReq.class)))
                .thenReturn(new PermissionViewAppService.EffectiveResourceAccess(Set.of(), Set.of(), Map.of()));
            when(typeResolutionService.batchResolveTypeValues(eq(TENANT), eq("resource_type"), anySet()))
                .thenReturn(Map.of("USER", 1));
            when(typeResolutionService.batchResolveResourceIds(eq(TENANT), anyList()))
                .thenReturn(Map.of());

            UserMenuResp result = service.buildUserMenuTree(USER);

            assertThat(result.menus()).isEmpty();
        }
    }
}
