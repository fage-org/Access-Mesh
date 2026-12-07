package cn.ac.fage.accessmesh.access.projection;

import cn.ac.fage.accessmesh.access.engine.AdminPermissionValidator;
import cn.ac.fage.accessmesh.access.infrastructure.AccessRequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.RequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.TenantContextHolder;
import cn.ac.fage.accessmesh.access.infrastructure.cache.PermInvalidationPublisher;
import cn.ac.fage.accessmesh.access.infrastructure.dto.IdsReq;
import cn.ac.fage.accessmesh.access.it.ItInfra;
import cn.ac.fage.accessmesh.access.org.dto.req.UserOrgAssignReq;
import cn.ac.fage.accessmesh.access.org.service.OrgWriteAppService;
import cn.ac.fage.accessmesh.access.org.service.UserOrgWriteAppService;
import cn.ac.fage.accessmesh.access.role.dto.resp.RoleResp;
import cn.ac.fage.accessmesh.access.role.service.RoleManageAppService;
import cn.ac.fage.accessmesh.access.user.dto.req.AbstractUserCreateReq;
import cn.ac.fage.accessmesh.access.user.dto.req.UserCreateReq;
import cn.ac.fage.accessmesh.access.user.dto.resp.AbstractUserResp;
import cn.ac.fage.accessmesh.access.user.dto.resp.UserCreateResp;
import cn.ac.fage.accessmesh.access.user.service.UserManageAppService;
import cn.ac.fage.accessmesh.access.user.service.UserWriteAppService;
import cn.ac.fage.accessmesh.perm.common.dto.req.RoleCreateReq;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;

/**
 * T-ACCESS-170 统一投影清理（{@code ProjectionCleanupDomainService}）的真实级联回归锁
 * （真实 PostgreSQL + Redis，Testcontainers；Docker 不可用时自动跳过）。
 * <p>
 * 经生产写入口（{@code deleteUser}/{@code deleteUsers}/{@code deleteOrg}/{@code deleteRoles}，带真实事务代理与
 * {@code @PermissionChange} 切面）删除 USER（本地租户用户与外部主体）/ORG/ROLE 投影实体，断言同一事务内：
 * 投影行（abstract_user / abstract_role / resource_entity）软删；指向投影资源行的目标侧授权行
 * 及其 {@code depend_on} 子权限软删；行上内联条件按引用归零回收；角色持有的授权行回收；
 * {@code user_role} 绑定行软删；级联删除的子孙角色同样清理；无关授权行不受影响；
 * 提交后广播失效事件携带受影响角色与用户。旧实现（清理散落在各入口且不回收目标侧授权与
 * depend_on 子权限）下目标侧授权残留，本类必红。
 * </p>
 * <p>装配策略：事实与授权经 jdbc 直插，先于相关主体首次引擎调用；用户/组织门禁经
 * {@code @MockitoBean AdminPermissionValidator} 放行（角色删除走真实引擎，操作者授予
 * {@code ROLE:MANAGE} 全量），失效广播以 mock 接管用于断言。</p>
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest
@ActiveProfiles("test")
@Tag("testcontainers")
@Testcontainers(disabledWithoutDocker = true)
@TestPropertySource(properties = {
    "spring.config.import=optional:classpath:/test-nacos-dummy.yml",
    "spring.cloud.nacos.config.enabled=false",
    "spring.cloud.nacos.config.import-check.enabled=false",
    "spring.cloud.nacos.discovery.enabled=false",
    "accessmesh.sync.scheduler.enabled=false", "access.tenant.gate-repair.enabled=false",
    "mybatis-flex.configuration.map-underscore-to-camel-case=true",
    "logging.level.cn.ac.fage.accessmesh=WARN",
    "JWT_SECRET_KEY=test-jwt-secret-for-projection-cleanup",
    "ACCESSMESH_SIGNATURE_SECRET=test-signature-secret-for-projection-cleanup",
    "PERM_INTERNAL_SECRET=test-internal-secret-for-projection-cleanup"
})
class ProjectionCleanupPgIT {

    private static final Long TENANT = 1L;
    private static final Long OPERATOR = 9L;

    /** type_definition 种子：user_type/LOCAL_USER=3；role_type/BASIC_ROLE=6；resource_type：API=3、ROLE=5、USER=6、ORG=29 */
    private static final int USER_TYPE_LOCAL = 3;
    private static final int ROLE_TYPE_BASIC = 6;
    private static final int RESOURCE_TYPE_API = 3;
    private static final int RESOURCE_TYPE_ROLE = 5;
    private static final int RESOURCE_TYPE_USER = 6;
    private static final int RESOURCE_TYPE_ORG = 29;
    private static final long VIEW_BIT = 2L;
    private static final long CREATE_BIT = 1L;
    private static final long DELETE_BIT = 8L;
    private static final long MANAGE_BIT = 16L;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        ItInfra.register(registry, ProjectionCleanupPgIT.class);
    }

    @Autowired
    private UserWriteAppService userWriteAppService;
    @Autowired
    private UserManageAppService userManageAppService;
    @Autowired
    private UserOrgWriteAppService userOrgWriteAppService;
    @Autowired
    private OrgWriteAppService orgWriteAppService;
    @Autowired
    private RoleManageAppService roleManageAppService;
    @Autowired
    private LocalProjectionDomainService localProjectionDomainService;
    @Autowired
    private JdbcTemplate jdbc;

    /** 用户/组织门禁 mock（void 方法默认通过）：本类聚焦级联清理真实落库。 */
    @MockitoBean
    private AdminPermissionValidator permissionValidator;

    /** 失效广播 mock：断言提交后广播携带受影响角色/用户。 */
    @MockitoBean
    private PermInvalidationPublisher publisher;

    @BeforeEach
    void setUp() {
        TenantContextHolder.setTenantId(TENANT);
        AccessRequestContext.bind(RequestContext.user(TENANT, OPERATOR));
        // 无默认树语义：用户删除/组织删除的身份目录守卫不介入（守卫语义见 DefaultTreeDirectoryGuardPgIT）
        jdbc.update("DELETE FROM sys_org_tree_config WHERE tenant_id = ?", TENANT);
    }

    @AfterEach
    void tearDown() {
        AccessRequestContext.clear();
        TenantContextHolder.clear();
    }

    // ==================== USER ====================

    @Test
    @DisplayName("deleteUser：USER 投影行、目标侧授权（含 depend_on 子权限与内联条件）、user_role 绑定同事务清理，无关授权不受影响")
    void deleteUserShouldCleanupUserProjectionAndTargetGrants() {
        UserCreateResp created = userWriteAppService.createUser(
            new UserCreateReq("t170-cleanup-user", "清理用户", null, null, 1, null, null));
        Long userId = created.id();
        Long abstractUserId = localProjectionDomainService.findAdminUserId(TENANT, userId);
        assertThat(abstractUserId).isNotNull();
        Long userResourceId = resourceId("USER", String.valueOf(userId));
        assertThat(userResourceId).isNotNull();

        Long holderRole = insertBasicRole("t170-holder-user");
        Long memberRole = insertBasicRole("t170-member-role");
        insertUserRole(abstractUserId, memberRole);
        Long apiResource = insertApiResource("t170-user-child-api");
        Long parentCondition = insertInlineCondition("t170-user-cond-parent");
        Long bystanderCondition = insertInlineCondition("t170-user-cond-bystander");
        Long parentGrant = insertGrant(holderRole, userResourceId, RESOURCE_TYPE_USER, VIEW_BIT, null, parentCondition);
        Long childGrant = insertGrant(holderRole, apiResource, RESOURCE_TYPE_API, VIEW_BIT, parentGrant, null);
        Long bystanderGrant = insertGrant(holderRole, apiResource, RESOURCE_TYPE_API, CREATE_BIT, null, bystanderCondition);

        userWriteAppService.deleteUser(new IdsReq(List.of(userId)));

        assertThat(deleteFlag("sys_user", userId)).isNotZero();
        assertThat(deleteFlag("abstract_user", abstractUserId)).isNotZero();
        assertThat(deleteFlag("resource_entity", userResourceId)).isNotZero();
        assertThat(validGrantCount(parentGrant, childGrant)).isZero();
        assertThat(validGrantCount(bystanderGrant)).isEqualTo(1);
        assertThat(deleteFlag("permission_condition", parentCondition)).isNotZero();
        assertThat(deleteFlag("permission_condition", bystanderCondition)).isZero();
        assertThat(jdbc.queryForObject(
            "SELECT COUNT(*) FROM user_role WHERE tenant_id = ? AND abstract_user_id = ? AND delete_flag = 0",
            Long.class, TENANT, abstractUserId)).isZero();
        assertThat(jdbc.queryForObject(
            "SELECT COUNT(*) FROM sys_user_org WHERE tenant_id = ? AND user_id = ?", Long.class, TENANT, userId))
            .isZero();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Set<Long>> userIds = ArgumentCaptor.forClass(Set.class);
        verify(publisher, atLeastOnce()).publish(eq(TENANT), anySet(), userIds.capture(), anySet());
        assertThat(userIds.getValue()).contains(abstractUserId);
    }

    @Test
    @DisplayName("deleteUsers（外部主体）：USER 投影行与目标侧授权（含 depend_on 子权限与内联条件）同事务清理，无关授权不受影响")
    void deleteExternalUserShouldCleanupTargetGrants() {
        // 外部主体经生产入口创建（USER 投影行 code=subjectId，code_type=default）
        Long operator = insertSubject("t170-ext-operator");
        Long operatorRole = insertBasicRole("t170-ext-operator-role");
        insertUserRole(operator, operatorRole);
        // MANUAL 授权行 DDL CHECK 限单操作位：CREATE/DELETE 分两行授予
        insertScopeAllGrant(operatorRole, RESOURCE_TYPE_USER, CREATE_BIT);
        insertScopeAllGrant(operatorRole, RESOURCE_TYPE_USER, DELETE_BIT);
        bindOperator(operator);
        AbstractUserResp target = userManageAppService.createUser(
            TENANT, new AbstractUserCreateReq("USER", "t170-ext-target", "外部用户", true, null));
        Long userResourceId = resourceId("USER", String.valueOf(target.id()));
        assertThat(userResourceId).isNotNull();

        Long holderRole = insertBasicRole("t170-holder-ext-user");
        Long memberRole = insertBasicRole("t170-ext-member-role");
        insertUserRole(target.id(), memberRole);
        Long apiResource = insertApiResource("t170-ext-child-api");
        Long parentCondition = insertInlineCondition("t170-ext-cond-parent");
        Long bystanderCondition = insertInlineCondition("t170-ext-cond-bystander");
        Long parentGrant = insertGrant(holderRole, userResourceId, RESOURCE_TYPE_USER, VIEW_BIT, null, parentCondition);
        Long childGrant = insertGrant(holderRole, apiResource, RESOURCE_TYPE_API, VIEW_BIT, parentGrant, null);
        Long bystanderGrant = insertGrant(holderRole, apiResource, RESOURCE_TYPE_API, CREATE_BIT, null, bystanderCondition);

        userManageAppService.deleteUsers(TENANT, List.of(target.id()));

        assertThat(deleteFlag("abstract_user", target.id())).isNotZero();
        assertThat(deleteFlag("resource_entity", userResourceId)).isNotZero();
        // 旧实现（只软删投影行、不回收目标侧授权）下 parentGrant/childGrant 残留，本断言必红
        assertThat(validGrantCount(parentGrant, childGrant)).isZero();
        assertThat(validGrantCount(bystanderGrant)).isEqualTo(1);
        assertThat(deleteFlag("permission_condition", parentCondition)).isNotZero();
        assertThat(deleteFlag("permission_condition", bystanderCondition)).isZero();
        assertThat(jdbc.queryForObject(
            "SELECT COUNT(*) FROM user_role WHERE tenant_id = ? AND abstract_user_id = ? AND delete_flag = 0",
            Long.class, TENANT, target.id())).isZero();
    }

    // ==================== ORG ====================

    @Test
    @DisplayName("deleteOrg：ORG 容器角色与投影行、角色持有授权、目标侧授权（含子权限与内联条件）、成员绑定同事务清理")
    void deleteOrgShouldCleanupOrgProjectionAndGrants() {
        long orgId = 917100L;
        long treeConfigId = 917110L;
        insertOrg(orgId, null, "t170-cleanup-org");
        // 非默认树（成员关系经生产入口写入需要可解析的树归属）
        jdbc.update("INSERT INTO sys_org_tree_config (id, tenant_id, root_org_id, tree_name, tree_type, is_default, single_assoc)"
                + " VALUES (?, ?, ?, '清理树', 'BUSINESS', false, false)", treeConfigId, TENANT, orgId);
        Long orgRoleId = localProjectionDomainService.upsertAdminOrg(
            TENANT, orgId, 1, "清理组织", null, null, 1);
        assertThat(orgRoleId).isNotNull();
        Long orgResourceId = resourceId("ORG", String.valueOf(orgId));
        assertThat(orgResourceId).isNotNull();

        Long memberUserId = userWriteAppService.createUser(
            new UserCreateReq("t170-org-member", "组织成员", null, null, 1, null, null)).id();
        userOrgWriteAppService.assignUserToOrgs(new UserOrgAssignReq(memberUserId, List.of(orgId), null));
        Long memberAbstractId = localProjectionDomainService.findAdminUserId(TENANT, memberUserId);

        Long holderRole = insertBasicRole("t170-holder-org");
        Long heldApiResource = insertApiResource("t170-org-held-api");
        Long childApiResource = insertApiResource("t170-org-child-api");
        Long heldGrant = insertGrant(orgRoleId, heldApiResource, RESOURCE_TYPE_API, VIEW_BIT, null, null);
        Long parentCondition = insertInlineCondition("t170-org-cond-parent");
        Long targetGrant = insertGrant(holderRole, orgResourceId, RESOURCE_TYPE_ORG, MANAGE_BIT, null, parentCondition);
        Long childGrant = insertGrant(holderRole, childApiResource, RESOURCE_TYPE_API, VIEW_BIT, targetGrant, null);
        Long bystanderGrant = insertGrant(holderRole, childApiResource, RESOURCE_TYPE_API, CREATE_BIT, null, null);

        orgWriteAppService.deleteOrg(orgId);

        assertThat(deleteFlag("sys_org", orgId)).isNotZero();
        assertThat(deleteFlag("abstract_role", orgRoleId)).isNotZero();
        assertThat(deleteFlag("resource_entity", orgResourceId)).isNotZero();
        assertThat(validGrantCount(heldGrant, targetGrant, childGrant)).isZero();
        assertThat(validGrantCount(bystanderGrant)).isEqualTo(1);
        assertThat(deleteFlag("permission_condition", parentCondition)).isNotZero();
        assertThat(jdbc.queryForObject(
            "SELECT COUNT(*) FROM sys_user_org WHERE tenant_id = ? AND user_id = ?", Long.class, TENANT, memberUserId))
            .isZero();
        assertThat(jdbc.queryForObject(
            "SELECT COUNT(*) FROM user_role WHERE tenant_id = ? AND abstract_user_id = ? AND delete_flag = 0",
            Long.class, TENANT, memberAbstractId)).isZero();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Set<Long>> roleIds = ArgumentCaptor.forClass(Set.class);
        verify(publisher, atLeastOnce()).publish(eq(TENANT), roleIds.capture(), anySet(), anySet());
        assertThat(roleIds.getValue()).contains(orgRoleId, holderRole);
    }

    // ==================== ROLE ====================

    @Test
    @DisplayName("deleteRoles：父子 BASIC 角色级联——角色行与投影行、持有授权、目标侧授权（含子权限与内联条件）、user_role 绑定同事务清理")
    void deleteRolesShouldCascadeDescendantsAndCleanupGrants() {
        Long operator = insertSubject("t170-role-operator");
        Long operatorRole = insertBasicRole("t170-operator-role");
        insertUserRole(operator, operatorRole);
        insertScopeAllGrant(operatorRole, RESOURCE_TYPE_ROLE, CREATE_BIT);
        insertScopeAllGrant(operatorRole, RESOURCE_TYPE_ROLE, MANAGE_BIT);
        bindOperator(operator);

        RoleResp parent = roleManageAppService.createRole(
            TENANT, new RoleCreateReq(null, "BASIC_ROLE", "t170-parent-role", "父角色", null, null), operator);
        RoleResp child = roleManageAppService.createRole(
            TENANT, new RoleCreateReq(parent.id(), "BASIC_ROLE", "t170-child-role", "子角色", null, null), operator);
        Long parentResourceId = resourceId("ROLE", String.valueOf(parent.id()));
        Long childResourceId = resourceId("ROLE", String.valueOf(child.id()));
        assertThat(parentResourceId).isNotNull();
        assertThat(childResourceId).isNotNull();

        Long member = insertSubject("t170-role-member");
        insertUserRole(member, parent.id());
        insertUserRole(member, child.id());
        Long holderRole = insertBasicRole("t170-holder-role");
        Long heldApiResource = insertApiResource("t170-role-held-api");
        Long heldGrant = insertGrant(parent.id(), heldApiResource, RESOURCE_TYPE_API, VIEW_BIT, null, null);
        Long parentCondition = insertInlineCondition("t170-role-cond-parent");
        Long targetGrant = insertGrant(holderRole, parentResourceId, RESOURCE_TYPE_ROLE, MANAGE_BIT, null, parentCondition);
        Long childGrant = insertGrant(holderRole, childResourceId, RESOURCE_TYPE_ROLE, VIEW_BIT, targetGrant, null);
        Long bystanderGrant = insertGrant(holderRole, heldApiResource, RESOURCE_TYPE_API, CREATE_BIT, null, null);

        roleManageAppService.deleteRoles(TENANT, List.of(parent.id()), operator);

        assertThat(deleteFlag("abstract_role", parent.id())).isNotZero();
        assertThat(deleteFlag("abstract_role", child.id())).isNotZero();
        assertThat(deleteFlag("resource_entity", parentResourceId)).isNotZero();
        assertThat(deleteFlag("resource_entity", childResourceId)).isNotZero();
        assertThat(validGrantCount(heldGrant, targetGrant, childGrant)).isZero();
        assertThat(validGrantCount(bystanderGrant)).isEqualTo(1);
        assertThat(deleteFlag("permission_condition", parentCondition)).isNotZero();
        assertThat(jdbc.queryForObject(
            "SELECT COUNT(*) FROM user_role WHERE tenant_id = ? AND abstract_user_id = ? AND delete_flag = 0",
            Long.class, TENANT, member)).isZero();
        // 操作者自身绑定不受影响
        assertThat(jdbc.queryForObject(
            "SELECT COUNT(*) FROM user_role WHERE tenant_id = ? AND abstract_user_id = ? AND delete_flag = 0",
            Long.class, TENANT, operator)).isEqualTo(1);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Set<Long>> userIds = ArgumentCaptor.forClass(Set.class);
        verify(publisher, atLeastOnce()).publish(eq(TENANT), anySet(), userIds.capture(), anySet());
        assertThat(userIds.getValue()).contains(member);
    }

    // ==================== 数据装配（jdbc 直插，先于相关主体首次引擎调用） ====================

    private void bindOperator(Long operatorId) {
        TenantContextHolder.setTenantId(TENANT);
        AccessRequestContext.bind(RequestContext.user(TENANT, operatorId));
    }

    private Long insertSubject(String externalId) {
        return jdbc.queryForObject(
            "INSERT INTO abstract_user (tenant_id, user_type, external_id, name, enabled, extra, owner_service_code) "
                + "VALUES (?, ?, ?, ?, true, '{}', NULL) RETURNING id",
            Long.class, TENANT, USER_TYPE_LOCAL, externalId, externalId);
    }

    private Long insertBasicRole(String externalId) {
        return jdbc.queryForObject(
            "INSERT INTO abstract_role (tenant_id, role_type, external_id, name, status, parent_id, extra) "
                + "VALUES (?, ?, ?, ?, 1, NULL, '{}') RETURNING id",
            Long.class, TENANT, ROLE_TYPE_BASIC, externalId, externalId);
    }

    private void insertUserRole(Long abstractUserId, Long targetRoleId) {
        jdbc.update(
            "INSERT INTO user_role (tenant_id, abstract_user_id, target_type, target_id) VALUES (?, ?, 'ROLE', ?)",
            TENANT, abstractUserId, targetRoleId);
    }

    private void insertScopeAllGrant(Long roleId, int resourceType, long grantedBits) {
        jdbc.update(
            "INSERT INTO role_resource_permission "
                + "(tenant_id, abstract_role_id, resource_entity_id, granted_bits, resource_type, scope_all, grant_source) "
                + "VALUES (?, ?, NULL, ?, ?, true, 'MANUAL')",
            TENANT, roleId, grantedBits, resourceType);
    }

    private Long insertGrant(Long roleId, Long resourceEntityId, int resourceType, long grantedBits,
                             Long dependOn, Long conditionId) {
        return jdbc.queryForObject(
            "INSERT INTO role_resource_permission "
                + "(tenant_id, abstract_role_id, resource_entity_id, granted_bits, resource_type, depend_on, condition_id, grant_source) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, 'MANUAL') RETURNING id",
            Long.class, TENANT, roleId, resourceEntityId, grantedBits, resourceType, dependOn, conditionId);
    }

    private Long insertApiResource(String code) {
        return jdbc.queryForObject(
            "INSERT INTO resource_entity (tenant_id, resource_type, code, name) VALUES (?, ?, ?, ?) RETURNING id",
            Long.class, TENANT, RESOURCE_TYPE_API, code, code);
    }

    private Long insertInlineCondition(String code) {
        return jdbc.queryForObject(
            "INSERT INTO permission_condition (tenant_id, code, name, source) VALUES (?, ?, ?, 'INLINE') RETURNING id",
            Long.class, TENANT, code, code);
    }

    private void insertOrg(long orgId, Long parentId, String code) {
        jdbc.update(
            "INSERT INTO sys_org (id, tenant_id, parent_id, org_type, code, name, level, sort_order, status, delete_flag) "
                + "VALUES (?, ?, ?, 1, ?, ?, 1, 0, 1, 0)",
            orgId, TENANT, parentId, code, code);
    }

    /** 本地投影资源行 id（code_type=default 的有效行）。 */
    private Long resourceId(String resourceTypeCode, String code) {
        return jdbc.queryForObject(
            "SELECT id FROM resource_entity WHERE tenant_id = ? AND code = ? AND code_type = 'default' AND delete_flag = 0 "
                + "AND resource_type = (SELECT type_value FROM type_definition "
                + "WHERE tenant_id = ? AND type_key = 'resource_type' AND type_code = ?)",
            Long.class, TENANT, code, TENANT, resourceTypeCode);
    }

    private long deleteFlag(String table, long id) {
        return jdbc.queryForObject("SELECT delete_flag FROM " + table + " WHERE id = ?", Long.class, id);
    }

    private long validGrantCount(Long... grantIds) {
        List<Object> args = new java.util.ArrayList<>();
        args.add(TENANT);
        args.addAll(List.of(grantIds));
        return jdbc.queryForObject(
            "SELECT COUNT(*) FROM role_resource_permission WHERE tenant_id = ? AND delete_flag = 0 AND id IN ("
                + String.join(",", java.util.Collections.nCopies(grantIds.length, "?")) + ")",
            Long.class, args.toArray());
    }
}
