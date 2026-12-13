package cn.ac.fage.accessmesh.access.projection;

import cn.ac.fage.accessmesh.access.support.OperationFixtures;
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
import cn.ac.fage.accessmesh.access.role.service.AbstractRoleSyncAppService;
import cn.ac.fage.accessmesh.access.role.service.RoleManageAppService;
import cn.ac.fage.accessmesh.access.sync.dto.AbstractRoleFullSyncReq;
import cn.ac.fage.accessmesh.access.sync.dto.AbstractRoleSyncItem;
import cn.ac.fage.accessmesh.access.sync.dto.AbstractRoleSyncReq;
import cn.ac.fage.accessmesh.access.sync.dto.AbstractRoleSyncScope;
import cn.ac.fage.accessmesh.access.sync.dto.AbstractUserFullSyncReq;
import cn.ac.fage.accessmesh.access.sync.dto.AbstractUserSyncItem;
import cn.ac.fage.accessmesh.access.sync.dto.AbstractUserSyncReq;
import cn.ac.fage.accessmesh.access.sync.dto.AbstractUserSyncScope;
import cn.ac.fage.accessmesh.access.sync.SyncResultBuilder;
import cn.ac.fage.accessmesh.access.sync.guard.SyncTypeGuard;
import cn.ac.fage.accessmesh.access.user.dto.req.AbstractUserCreateReq;
import cn.ac.fage.accessmesh.access.user.dto.req.UserCreateReq;
import cn.ac.fage.accessmesh.access.user.dto.resp.AbstractUserResp;
import cn.ac.fage.accessmesh.access.user.dto.resp.UserCreateResp;
import cn.ac.fage.accessmesh.access.user.service.AbstractUserSyncAppService;
import cn.ac.fage.accessmesh.access.user.service.UserManageAppService;
import cn.ac.fage.accessmesh.access.user.service.UserWriteAppService;
import cn.ac.fage.accessmesh.perm.common.dto.req.RoleCreateReq;
import cn.ac.fage.accessmesh.perm.common.dto.req.SyncVersionRef;
import cn.ac.fage.accessmesh.perm.common.dto.resp.SyncResultResp;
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

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static cn.ac.fage.accessmesh.access.it.GatewayTestSignatures.PUBLIC_KEYS;

/**
 * T-ACCESS-170 统一投影清理（{@code ProjectionCleanupDomainService}）的真实级联回归锁
 * （真实 PostgreSQL + Redis，Testcontainers；Docker 不可用时自动跳过）。
 * <p>
 * 经生产写入口（{@code deleteUser}/{@code deleteUsers}/{@code deleteOrg}/{@code deleteRoles}，带真实事务代理与
 * {@code @PermissionChange} 切面）删除 USER（本地租户用户与外部主体）/ORG/ROLE 投影实体，断言同一事务内：
 * 投影行（abstract_user / abstract_role / resource_entity）软删；指向投影资源行的目标侧授权行
 * 及其 {@code depend_on} 子权限软删；角色持有的授权行回收；
 * {@code user_role} 绑定行软删；级联删除的子孙角色同样清理；无关授权行不受影响；
 * 提交后广播失效事件携带受影响角色与用户。旧实现（清理散落在各入口且不回收目标侧授权与
 * depend_on 子权限）下目标侧授权残留，本类必红。
 * </p>
 * <p>
 * 同步通道删除外部主体（单条同步 {@code DELETE} 与全量同步缺失差异校准，Q-095）经同一清理，
 * 与经管理入口删除得到同一业务结果；只软删主体行的旧实现下 USER 投影行、目标侧授权与
 * {@code user_role} 绑定行残留，同步通道用例必红。
 * </p>
 * <p>
 * 同步通道删除外部角色（单条角色同步 {@code DELETE} 与全量角色同步缺失差异校准）同样经这一清理，
 * 与经管理入口删除角色得到同一业务结果；只回收角色持有授权行的旧实现下 ROLE 投影行、目标侧授权与
 * {@code user_role} 绑定行残留，角色同步通道用例必红。单条角色同步 {@code DELETE} 在目标角色仍有子角色时
 * 拒绝（{@code CHILDREN_EXIST}），不留投影父链断裂的子角色。
 * </p>
 * <p>装配策略：事实与授权经 jdbc 直插，先于相关主体首次引擎调用；用户/组织门禁经
 * {@code @MockitoBean AdminPermissionValidator} 放行（角色删除走真实引擎，操作者授予
 * {@code ROLE:MANAGE} 全量），同步通道的服务-类型白名单以 mock 放行（语义见
 * {@code SyncTypeGuardTest}），失效广播以 mock 接管用于断言。</p>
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
    "ACCESSMESH_SIGNATURE_PUBLIC_KEYS=" + PUBLIC_KEYS,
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
    /** 同步通道用例的服务来源（每个用例一个独立来源）与首个同步版本 */
    private static final String SYNC_SOURCE_SINGLE = "t171-hr-sync-single";
    private static final String SYNC_SOURCE_DRIFT = "t171-hr-sync-drift";
    private static final String SYNC_SOURCE_ROLE_SINGLE = "t171-team-sync-single";
    private static final String SYNC_SOURCE_ROLE_DRIFT = "t171-team-sync-drift";
    private static final String SYNC_SOURCE_ROLE_CHILDREN = "t171-team-sync-children";
    /** 角色同步的树根外部 ID（单条同步与全量同步共用同一 scope） */
    private static final String ROLE_TREE_ROOT = "ROOT";
    private static final LocalDateTime SYNCED_AT = LocalDateTime.of(2026, 12, 1, 0, 0);

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        ItInfra.register(registry, ProjectionCleanupPgIT.class);
    }

    @Autowired
    private UserWriteAppService userWriteAppService;
    @Autowired
    private UserManageAppService userManageAppService;
    @Autowired
    private AbstractUserSyncAppService abstractUserSyncAppService;
    @Autowired
    private AbstractRoleSyncAppService abstractRoleSyncAppService;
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

    /** 服务-类型白名单 mock：同步通道用例只关心级联清理的真实落库。 */
    @MockitoBean
    private SyncTypeGuard syncTypeGuard;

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
        String parentCondition = "t170-user-cond-parent";
        String bystanderCondition = "t170-user-cond-bystander";
        Long parentGrant = insertGrant(holderRole, userResourceId, RESOURCE_TYPE_USER, "VIEW", null, parentCondition);
        Long childGrant = insertGrant(holderRole, apiResource, RESOURCE_TYPE_API, "VIEW", parentGrant, null);
        Long bystanderGrant = insertGrant(holderRole, apiResource, RESOURCE_TYPE_API, "CREATE", null, bystanderCondition);

        userWriteAppService.deleteUser(new IdsReq(List.of(userId)));

        assertThat(deleteFlag("sys_user", userId)).isNotZero();
        assertThat(deleteFlag("abstract_user", abstractUserId)).isNotZero();
        assertThat(deleteFlag("resource_entity", userResourceId)).isNotZero();
        assertThat(validGrantCount(parentGrant, childGrant)).isZero();
        assertThat(validGrantCount(bystanderGrant)).isEqualTo(1);
        // 内联条件随授权行消亡：被清理行连同其内联条件一起失效，无关授权行上的内联条件原样保留
        assertThat(grantInlineHash(bystanderGrant)).isEqualTo(inlineHashOf(bystanderCondition));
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
        // MANUAL 授权行 一行一操作：CREATE/DELETE 分两行授予
        insertScopeAllGrant(operatorRole, RESOURCE_TYPE_USER, "CREATE");
        insertScopeAllGrant(operatorRole, RESOURCE_TYPE_USER, "DELETE");
        bindOperator(operator);
        AbstractUserResp target = userManageAppService.createUser(
            TENANT, new AbstractUserCreateReq("USER", "t170-ext-target", "外部用户", true, null));
        Long userResourceId = resourceId("USER", String.valueOf(target.id()));
        assertThat(userResourceId).isNotNull();

        Long holderRole = insertBasicRole("t170-holder-ext-user");
        Long memberRole = insertBasicRole("t170-ext-member-role");
        insertUserRole(target.id(), memberRole);
        Long apiResource = insertApiResource("t170-ext-child-api");
        String parentCondition = "t170-ext-cond-parent";
        String bystanderCondition = "t170-ext-cond-bystander";
        Long parentGrant = insertGrant(holderRole, userResourceId, RESOURCE_TYPE_USER, "VIEW", null, parentCondition);
        Long childGrant = insertGrant(holderRole, apiResource, RESOURCE_TYPE_API, "VIEW", parentGrant, null);
        Long bystanderGrant = insertGrant(holderRole, apiResource, RESOURCE_TYPE_API, "CREATE", null, bystanderCondition);

        userManageAppService.deleteUsers(TENANT, List.of(target.id()));

        assertThat(deleteFlag("abstract_user", target.id())).isNotZero();
        assertThat(deleteFlag("resource_entity", userResourceId)).isNotZero();
        // 旧实现（只软删投影行、不回收目标侧授权）下 parentGrant/childGrant 残留，本断言必红
        assertThat(validGrantCount(parentGrant, childGrant)).isZero();
        assertThat(validGrantCount(bystanderGrant)).isEqualTo(1);
        // 内联条件随授权行消亡：被清理行连同其内联条件一起失效，无关授权行上的内联条件原样保留
        assertThat(grantInlineHash(bystanderGrant)).isEqualTo(inlineHashOf(bystanderCondition));
        assertThat(jdbc.queryForObject(
            "SELECT COUNT(*) FROM user_role WHERE tenant_id = ? AND abstract_user_id = ? AND delete_flag = 0",
            Long.class, TENANT, target.id())).isZero();
    }

    // ---- 同步通道删除外部主体（Q-095，T-ACCESS-171）：与经管理入口删除同一业务结果 ----

    @Test
    @DisplayName("单条同步 DELETE：主体行、USER 投影行、目标侧授权（含 depend_on 子权限与内联条件）、user_role 绑定同事务清理")
    void syncDeleteShouldCleanupSubjectProjectionLikeManagementDelete() {
        Long operator = bindSubjectCreator("t171-sync-delete");
        SubjectFootprint subject = syncSubjectWithFootprint("t171-sync-delete", operator, SYNC_SOURCE_SINGLE);

        SyncResultResp resp = abstractUserSyncAppService.sync(TENANT, new AbstractUserSyncReq("DELETE", "USER",
            subject.externalId(), null, null, null, SYNC_SOURCE_SINGLE, "user", subject.externalId(),
            new SyncVersionRef(SYNCED_AT.plusDays(1), 2L)), null);

        assertThat(resp.applied()).isTrue();
        assertFootprintRecycled(subject);

        // 同一 external_id 再次同步新建主体行（新 id）：已回收的授权不会回到新主体行上
        assertThat(abstractUserSyncAppService.sync(TENANT, new AbstractUserSyncReq("UPSERT", "USER",
            subject.externalId(), "re-synced", Boolean.TRUE, null, SYNC_SOURCE_SINGLE, "user", subject.externalId(),
            new SyncVersionRef(SYNCED_AT.plusDays(2), 3L)), null).applied()).isTrue();
        Long resynced = jdbc.queryForObject(
            "SELECT id FROM abstract_user WHERE tenant_id = ? AND external_id = ? AND delete_flag = 0",
            Long.class, TENANT, subject.externalId());
        assertThat(resynced).isNotNull().isNotEqualTo(subject.subjectId());
        assertThat(validGrantCount(subject.parentGrant(), subject.childGrant())).isZero();
    }

    @Test
    @DisplayName("全量同步缺失差异校准：缺失主体经同一清理回收，本次在册主体的投影行、绑定与授权不受影响")
    void fullSyncDriftDeletionShouldCleanupMissingSubjectOnly() {
        Long operator = bindSubjectCreator("t171-sync-drift");
        // 全量同步的缺失判定覆盖该服务的整个 scope：用例各用独立来源，同类其他用例的在册主体不介入
        SubjectFootprint gone = syncSubjectWithFootprint("t171-sync-drift-gone", operator, SYNC_SOURCE_DRIFT);
        SubjectFootprint kept = syncSubjectWithFootprint("t171-sync-drift-kept", operator, SYNC_SOURCE_DRIFT);

        SyncResultResp resp = abstractUserSyncAppService.fullSync(TENANT, new AbstractUserFullSyncReq(
            new AbstractUserSyncScope(SYNC_SOURCE_DRIFT, "USER"),
            List.of(new AbstractUserSyncItem(kept.externalId(), kept.externalId(), Boolean.TRUE, null, null, null,
                new SyncVersionRef(SYNCED_AT.plusDays(1), 2L)))), null);

        assertThat(resp.detail().deactivatedCount()).isEqualTo(1);
        assertFootprintRecycled(gone);
        assertThat(deleteFlag("abstract_user", kept.subjectId())).isZero();
        assertThat(deleteFlag("resource_entity", kept.userResourceId())).isZero();
        assertThat(validGrantCount(kept.parentGrant(), kept.childGrant(), kept.bystanderGrant())).isEqualTo(3);
        assertThat(validUserRoles(kept.subjectId())).isEqualTo(1);
        assertThat(grantVersion(kept.holderRole())).isZero();
    }

    // ---- 同步通道删除外部角色（Q-095，T-ACCESS-171）：与经管理入口删除同一业务结果 ----

    @Test
    @DisplayName("单条角色同步 DELETE：角色行、ROLE 投影行、持有授权、目标侧授权（含 depend_on 子权限与内联条件）、user_role 绑定同事务清理")
    void roleSyncDeleteShouldCleanupRoleProjectionLikeManagementDelete() {
        Long operator = bindRoleEditor("t171-team-delete");
        String roleTypeCode = insertCustomRoleType("T171_TEAM_SINGLE", 70001);
        RoleFootprint gone = syncRoleWithFootprint("t171-team-delete", null, operator, SYNC_SOURCE_ROLE_SINGLE, roleTypeCode);

        SyncResultResp resp = abstractRoleSyncAppService.sync(TENANT,
            roleDeleteReq(roleTypeCode, gone.externalId(), SYNC_SOURCE_ROLE_SINGLE), null);

        assertThat(resp.applied()).isTrue();
        assertRoleFootprintRecycled(gone);

        // 同一 external_id 再次同步新建角色行（新 id）：已回收的授权与绑定不会回到新角色行上
        assertThat(abstractRoleSyncAppService.sync(TENANT, new AbstractRoleSyncReq("UPSERT", roleTypeCode,
            gone.externalId(), "re-synced", null, null, ROLE_TREE_ROOT, 1, 0, null, SYNC_SOURCE_ROLE_SINGLE, "role",
            gone.externalId(), new SyncVersionRef(SYNCED_AT.plusDays(2), 3L)), null).applied()).isTrue();
        Long resynced = jdbc.queryForObject(
            "SELECT id FROM abstract_role WHERE tenant_id = ? AND external_id = ? AND delete_flag = 0",
            Long.class, TENANT, gone.externalId());
        assertThat(resynced).isNotNull().isNotEqualTo(gone.roleId());
        assertThat(deleteFlag("resource_entity", gone.roleResourceId())).isNotZero();
        assertThat(validGrantCount(gone.heldGrant(), gone.parentGrant(), gone.childGrant())).isZero();
    }

    @Test
    @DisplayName("全量角色同步缺失差异校准：缺失角色经同一清理回收，本次在册角色的投影行、绑定与授权不受影响")
    void roleFullSyncDriftDeletionShouldCleanupMissingRoleOnly() {
        Long operator = bindRoleEditor("t171-team-drift");
        String roleTypeCode = insertCustomRoleType("T171_TEAM_DRIFT", 70002);
        // 全量同步的缺失判定覆盖该服务该角色类型的整棵树：用例各用独立来源，同类其他用例的在册角色不介入
        RoleFootprint gone = syncRoleWithFootprint("t171-team-drift-gone", null, operator, SYNC_SOURCE_ROLE_DRIFT, roleTypeCode);
        RoleFootprint kept = syncRoleWithFootprint("t171-team-drift-kept", null, operator, SYNC_SOURCE_ROLE_DRIFT, roleTypeCode);

        SyncResultResp resp = abstractRoleSyncAppService.fullSync(TENANT, new AbstractRoleFullSyncReq(
            new AbstractRoleSyncScope(SYNC_SOURCE_ROLE_DRIFT, roleTypeCode, ROLE_TREE_ROOT),
            List.of(new AbstractRoleSyncItem(kept.externalId(), kept.externalId(), null, null, 1, 0, null,
                "role", kept.externalId(), new SyncVersionRef(SYNCED_AT.plusDays(1), 2L)))), null);

        assertThat(resp.detail().deactivatedCount()).isEqualTo(1);
        assertRoleFootprintRecycled(gone);
        assertThat(deleteFlag("abstract_role", kept.roleId())).isZero();
        assertThat(deleteFlag("resource_entity", kept.roleResourceId())).isZero();
        assertThat(validGrantCount(kept.heldGrant(), kept.parentGrant(), kept.childGrant(), kept.bystanderGrant()))
            .isEqualTo(4);
        assertThat(validUserRoles(kept.member())).isEqualTo(1);
        assertThat(grantVersion(kept.holderRole())).isZero();
    }

    @Test
    @DisplayName("角色同步 DELETE 有子拒绝：目标角色仍有子角色时返回 CHILDREN_EXIST 且不消耗版本；先删子后同版本重发父即应用")
    void roleSyncDeleteShouldBeRejectedWhileChildRolesRemain() {
        Long operator = bindRoleEditor("t171-team-children");
        String roleTypeCode = insertCustomRoleType("T171_TEAM_CHILDREN", 70003);
        RoleFootprint parent = syncRoleWithFootprint("t171-team-children-parent", null, operator,
            SYNC_SOURCE_ROLE_CHILDREN, roleTypeCode);
        RoleFootprint child = syncRoleWithFootprint("t171-team-children-child", parent.externalId(), operator,
            SYNC_SOURCE_ROLE_CHILDREN, roleTypeCode);

        SyncResultResp resp = abstractRoleSyncAppService.sync(TENANT,
            roleDeleteReq(roleTypeCode, parent.externalId(), SYNC_SOURCE_ROLE_CHILDREN), null);

        assertThat(resp.applied()).isFalse();
        assertThat(resp.retryClass()).isEqualTo(SyncResultBuilder.RETRY_DEPENDENCY_MISSING);
        assertThat(resp.reason()).isEqualTo("CHILDREN_EXIST");
        // 父角色连同子角色原样保留：父被删而子留存会让子角色的投影父链断裂。
        // 旧实现（直接删除父角色）下父角色行已软删，以下断言必红
        assertThat(deleteFlag("abstract_role", parent.roleId())).isZero();
        assertThat(deleteFlag("resource_entity", parent.roleResourceId())).isZero();
        assertThat(validGrantCount(parent.heldGrant(), parent.parentGrant(), parent.childGrant(), parent.bystanderGrant()))
            .isEqualTo(4);
        assertThat(validUserRoles(parent.member())).isEqualTo(1);
        assertThat(deleteFlag("abstract_role", child.roleId())).isZero();

        // 先删子，再按同一版本重发父：两次都应用——拒绝没有消耗同步版本
        assertThat(abstractRoleSyncAppService.sync(TENANT,
            roleDeleteReq(roleTypeCode, child.externalId(), SYNC_SOURCE_ROLE_CHILDREN), null).applied()).isTrue();
        assertThat(abstractRoleSyncAppService.sync(TENANT,
            roleDeleteReq(roleTypeCode, parent.externalId(), SYNC_SOURCE_ROLE_CHILDREN), null).applied()).isTrue();
        assertRoleFootprintRecycled(parent);
    }

    @Test
    @DisplayName("角色全量同步缺失校准有子拒绝：漏父保子时返回 CHILDREN_EXIST 零删；父子同缺失时一并删除回收")
    void roleFullSyncDriftDeletionShouldRejectSurvivingChildAndAllowDeletingParentWithChild() {
        Long operator = bindRoleEditor("t171-team-full-children");
        String roleTypeCode = insertCustomRoleType("T171_TEAM_FULL_CH", 70004);
        String source = "t171-team-sync-full-children";
        RoleFootprint parent = syncRoleWithFootprint("t171-full-ch-parent", null, operator, source, roleTypeCode);
        RoleFootprint child = syncRoleWithFootprint("t171-full-ch-child", parent.externalId(), operator, source, roleTypeCode);

        // 清单漏了父角色但保留子角色 → 缺失集 {parent} 存在留在集外的子角色 child → 拒绝 CHILDREN_EXIST
        SyncResultResp rejected = abstractRoleSyncAppService.fullSync(TENANT, new AbstractRoleFullSyncReq(
            new AbstractRoleSyncScope(source, roleTypeCode, ROLE_TREE_ROOT),
            List.of(new AbstractRoleSyncItem(child.externalId(), child.externalId(), roleTypeCode, parent.externalId(),
                1, 0, null, "role", child.externalId(), new SyncVersionRef(SYNCED_AT.plusDays(1), 2L)))), null);

        assertThat(rejected.accepted()).isFalse();
        assertThat(rejected.retryClass()).isEqualTo(SyncResultBuilder.RETRY_DEPENDENCY_MISSING);
        assertThat(rejected.reason()).isEqualTo("CHILDREN_EXIST");
        assertThat(deleteFlag("abstract_role", parent.roleId())).isZero();
        assertThat(deleteFlag("resource_entity", parent.roleResourceId())).isZero();
        assertThat(deleteFlag("abstract_role", child.roleId())).isZero();

        // 空清单：父与子同在缺失集 {parent, child} 中 → 放行并全部软删清理
        SyncResultResp allowed = abstractRoleSyncAppService.fullSync(TENANT, new AbstractRoleFullSyncReq(
            new AbstractRoleSyncScope(source, roleTypeCode, ROLE_TREE_ROOT), List.of()), null);

        assertThat(allowed.detail().deactivatedCount()).isEqualTo(2);
        assertRoleFootprintRecycled(parent);
        assertRoleFootprintRecycled(child);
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
        Long heldGrant = insertGrant(orgRoleId, heldApiResource, RESOURCE_TYPE_API, "VIEW", null, null);
        String parentCondition = "t170-org-cond-parent";
        Long targetGrant = insertGrant(holderRole, orgResourceId, RESOURCE_TYPE_ORG, "CREATE_POSITION", null, parentCondition);
        Long childGrant = insertGrant(holderRole, childApiResource, RESOURCE_TYPE_API, "VIEW", targetGrant, null);
        Long bystanderGrant = insertGrant(holderRole, childApiResource, RESOURCE_TYPE_API, "CREATE", null, null);

        orgWriteAppService.deleteOrg(orgId);

        assertThat(deleteFlag("sys_org", orgId)).isNotZero();
        assertThat(deleteFlag("abstract_role", orgRoleId)).isNotZero();
        assertThat(deleteFlag("resource_entity", orgResourceId)).isNotZero();
        assertThat(validGrantCount(heldGrant, targetGrant, childGrant)).isZero();
        assertThat(validGrantCount(bystanderGrant)).isEqualTo(1);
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
        insertScopeAllGrant(operatorRole, RESOURCE_TYPE_ROLE, "CREATE");
        insertScopeAllGrant(operatorRole, RESOURCE_TYPE_ROLE, "MANAGE");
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
        Long heldGrant = insertGrant(parent.id(), heldApiResource, RESOURCE_TYPE_API, "VIEW", null, null);
        String parentCondition = "t170-role-cond-parent";
        Long targetGrant = insertGrant(holderRole, parentResourceId, RESOURCE_TYPE_ROLE, "MANAGE", null, parentCondition);
        Long childGrant = insertGrant(holderRole, childResourceId, RESOURCE_TYPE_ROLE, "VIEW", targetGrant, null);
        Long bystanderGrant = insertGrant(holderRole, heldApiResource, RESOURCE_TYPE_API, "CREATE", null, null);

        roleManageAppService.deleteRoles(TENANT, List.of(parent.id()), operator);

        assertThat(deleteFlag("abstract_role", parent.id())).isNotZero();
        assertThat(deleteFlag("abstract_role", child.id())).isNotZero();
        assertThat(deleteFlag("resource_entity", parentResourceId)).isNotZero();
        assertThat(deleteFlag("resource_entity", childResourceId)).isNotZero();
        assertThat(validGrantCount(heldGrant, targetGrant, childGrant)).isZero();
        assertThat(validGrantCount(bystanderGrant)).isEqualTo(1);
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

    private void insertScopeAllGrant(Long roleId, int resourceType, String operationCode) {
        jdbc.update(
            "INSERT INTO role_resource_permission "
                + "(tenant_id, abstract_role_id, resource_entity_id, operation_permission_id, resource_type, scope_all, grant_source) "
                + "VALUES (?, ?, NULL, ?, ?, true, 'MANUAL')",
            TENANT, roleId, operationId(resourceType, operationCode), resourceType);
    }

    /** 授权行夹具：inlineTag 非空时行上带内联条件（表达式由标签还原，三列同步写入，T-ACCESS-175）。 */
    private Long insertGrant(Long roleId, Long resourceEntityId, int resourceType, String operationCode,
                             Long dependOn, String inlineTag) {
        String expression = inlineTag == null ? null : inlineExpression(inlineTag);
        return jdbc.queryForObject(
            "INSERT INTO role_resource_permission "
                + "(tenant_id, abstract_role_id, resource_entity_id, operation_permission_id, resource_type, depend_on, grant_source, "
                + "inline_condition, inline_condition_hash, inline_gateway_evaluable) "
                + "VALUES (?, ?, ?, ?, ?, ?, 'MANUAL', ?, ?, ?) RETURNING id",
            Long.class, TENANT, roleId, resourceEntityId, operationId(resourceType, operationCode), resourceType, dependOn,
            expression, expression == null ? null : sha256(expression), expression == null ? null : Boolean.FALSE);
    }

    private Long insertApiResource(String code) {
        return jdbc.queryForObject(
            "INSERT INTO resource_entity (tenant_id, resource_type, code, name) VALUES (?, ?, ?, ?) RETURNING id",
            Long.class, TENANT, RESOURCE_TYPE_API, code, code);
    }

    /** 内联条件表达式（规范化形态）：标签进表达式，使各夹具内联条件的哈希互不相同。 */
    private static String inlineExpression(String tag) {
        return "resource.code != \"" + tag + "\"";
    }

    /** 内联条件身份：标签对应表达式的 SHA-256。 */
    private static String inlineHashOf(String tag) {
        return sha256(inlineExpression(tag));
    }

    /** 有效授权行上的内联条件哈希；行已软删或无内联条件时为 null。 */
    private String grantInlineHash(Long grantId) {
        return jdbc.queryForObject("SELECT inline_condition_hash FROM role_resource_permission WHERE id = ? AND delete_flag = 0",
            String.class, grantId);
    }

    private static String sha256(String text) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private void insertOrg(long orgId, Long parentId, String code) {
        jdbc.update(
            "INSERT INTO sys_org (id, tenant_id, parent_id, org_type, code, name, level, sort_order, status, delete_flag) "
                + "VALUES (?, ?, ?, 1, ?, ?, 1, 0, 1, 0)",
            orgId, TENANT, parentId, code, code);
    }

    /** 创建外部主体的操作者：USER 类型级 CREATE（scope-all）授权行，经真实引擎放行。 */
    private Long bindSubjectCreator(String tag) {
        Long operator = insertSubject(tag + "-operator");
        Long operatorRole = insertBasicRole(tag + "-operator-role");
        insertUserRole(operator, operatorRole);
        insertScopeAllGrant(operatorRole, RESOURCE_TYPE_USER, "CREATE");
        return operator;
    }

    /**
     * 外部主体及其全部附着事实：经管理入口建立（USER 投影行随行创建）并绑定角色、挂上目标侧授权，
     * 再由同步服务经真实同步入口把主体登记到该服务的 scope（单条 DELETE 与全量差异校准都按这份登记定位主体）。
     */
    private SubjectFootprint syncSubjectWithFootprint(String externalId, Long operator, String source) {
        // 管理入口以操作者身份执行：前一个主体的同步登记已把上下文切到服务身份，这里切回操作者
        bindOperator(operator);
        AbstractUserResp target = userManageAppService.createUser(
            TENANT, new AbstractUserCreateReq("USER", externalId, externalId, true, null));
        Long userResourceId = resourceId("USER", String.valueOf(target.id()));
        assertThat(userResourceId).isNotNull();
        Long holderRole = insertBasicRole(externalId + "-holder");
        Long memberRole = insertBasicRole(externalId + "-member");
        insertUserRole(target.id(), memberRole);
        Long apiResource = insertApiResource(externalId + "-child-api");
        String parentCondition = externalId + "-cond-parent";
        String bystanderCondition = externalId + "-cond-bystander";
        Long parentGrant = insertGrant(holderRole, userResourceId, RESOURCE_TYPE_USER, "VIEW", null, parentCondition);
        Long childGrant = insertGrant(holderRole, apiResource, RESOURCE_TYPE_API, "VIEW", parentGrant, null);
        Long bystanderGrant = insertGrant(holderRole, apiResource, RESOURCE_TYPE_API, "CREATE", null, bystanderCondition);

        // 服务身份由凭证行派生，这里直接绑定服务上下文；白名单放行后走真实同步入口
        org.mockito.Mockito.when(syncTypeGuard.validate(any(), any(), any())).thenReturn(true);
        TenantContextHolder.setTenantId(TENANT);
        AccessRequestContext.bind(RequestContext.service(TENANT, source));
        assertThat(abstractUserSyncAppService.sync(TENANT, new AbstractUserSyncReq("UPSERT", "USER",
            externalId, externalId, Boolean.TRUE, null, source, "user", externalId,
            new SyncVersionRef(SYNCED_AT, 1L)), null).applied()).isTrue();
        return new SubjectFootprint(target.id(), externalId, userResourceId, holderRole, parentGrant, childGrant,
            bystanderGrant, parentCondition, bystanderCondition);
    }

    private void assertFootprintRecycled(SubjectFootprint subject) {
        assertThat(deleteFlag("abstract_user", subject.subjectId())).isNotZero();
        assertThat(deleteFlag("resource_entity", subject.userResourceId())).isNotZero();
        assertThat(validGrantCount(subject.parentGrant(), subject.childGrant())).isZero();
        assertThat(validGrantCount(subject.bystanderGrant())).isEqualTo(1);
        // 内联条件随授权行消亡：无关授权行上的内联条件原样保留
        assertThat(grantInlineHash(subject.bystanderGrant())).isEqualTo(inlineHashOf(subject.bystanderCondition()));
        assertThat(validUserRoles(subject.subjectId())).isZero();
        // 目标侧授权行经授权事实门面软删：持有角色的授权版本随之递增
        assertThat(grantVersion(subject.holderRole())).isPositive();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Set<Long>> roleIds = ArgumentCaptor.forClass(Set.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Set<Long>> userIds = ArgumentCaptor.forClass(Set.class);
        verify(publisher, atLeastOnce()).publish(eq(TENANT), roleIds.capture(), userIds.capture(), anySet());
        assertThat(userIds.getValue()).contains(subject.subjectId());
        assertThat(roleIds.getValue()).contains(subject.holderRole());
    }

    private long validUserRoles(Long abstractUserId) {
        return jdbc.queryForObject(
            "SELECT COUNT(*) FROM user_role WHERE tenant_id = ? AND abstract_user_id = ? AND delete_flag = 0",
            Long.class, TENANT, abstractUserId);
    }

    /** 角色授权版本（无版本行视为 0）。 */
    private long grantVersion(Long roleId) {
        return jdbc.queryForObject("SELECT coalesce((SELECT grant_version FROM role_grant_version "
            + "WHERE tenant_id = ? AND abstract_role_id = ?), 0)", Long.class, TENANT, roleId);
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

    /** 创建并编辑外部角色的操作者：ROLE 类型级 MANAGE（scope-all）授权行，经真实引擎放行管理入口的更新。 */
    private Long bindRoleEditor(String tag) {
        Long operator = insertSubject(tag + "-editor");
        Long operatorRole = insertBasicRole(tag + "-editor-role");
        insertUserRole(operator, operatorRole);
        insertScopeAllGrant(operatorRole, RESOURCE_TYPE_ROLE, "MANAGE");
        return operator;
    }

    /** 测试内建的自定义角色类型（角色同步只接受自定义类型，T-PERM-124）；类型值取 70000 起的独立号段。 */
    private String insertCustomRoleType(String typeCode, int typeValue) {
        jdbc.update("INSERT INTO type_definition (tenant_id, type_key, type_code, type_value, name) "
                + "VALUES (?, 'role_type', ?, ?, ?)", TENANT, typeCode, typeValue, typeCode);
        return typeCode;
    }

    /**
     * 外部角色及其全部附着事实：经真实同步入口建档（{@code parentExternalId} 非空时挂到该父角色下），再经管理入口
     * 更新一次（ROLE 投影行随行创建，即外部角色被管理面编辑后的真实形态），绑定成员、挂上持有授权与目标侧授权。
     * 单条 DELETE 与全量差异校准都按同步登记定位角色。
     */
    private RoleFootprint syncRoleWithFootprint(String externalId, String parentExternalId, Long operator,
                                                String source, String roleTypeCode) {
        // 服务身份由凭证行派生，这里直接绑定服务上下文；白名单放行后走真实同步入口
        org.mockito.Mockito.when(syncTypeGuard.validate(any(), any(), any())).thenReturn(true);
        TenantContextHolder.setTenantId(TENANT);
        AccessRequestContext.bind(RequestContext.service(TENANT, source));
        assertThat(abstractRoleSyncAppService.sync(TENANT, new AbstractRoleSyncReq("UPSERT", roleTypeCode, externalId,
            externalId, parentExternalId == null ? null : roleTypeCode, parentExternalId, ROLE_TREE_ROOT, 1, 0, null,
            source, "role", externalId, new SyncVersionRef(SYNCED_AT, 1L)), null).applied()).isTrue();
        Long roleId = jdbc.queryForObject(
            "SELECT id FROM abstract_role WHERE tenant_id = ? AND external_id = ? AND delete_flag = 0",
            Long.class, TENANT, externalId);

        // 管理入口以操作者身份执行：ROLE 投影行随行创建
        bindOperator(operator);
        roleManageAppService.updateRole(TENANT, roleId, externalId, null, null, null, null, operator);
        Long roleResourceId = resourceId("ROLE", String.valueOf(roleId));
        assertThat(roleResourceId).isNotNull();

        Long member = insertSubject(externalId + "-member");
        insertUserRole(member, roleId);
        Long heldApiResource = insertApiResource(externalId + "-held-api");
        Long heldGrant = insertGrant(roleId, heldApiResource, RESOURCE_TYPE_API, "VIEW", null, null);
        Long holderRole = insertBasicRole(externalId + "-holder");
        Long childApiResource = insertApiResource(externalId + "-child-api");
        String parentCondition = externalId + "-cond-parent";
        String bystanderCondition = externalId + "-cond-bystander";
        Long parentGrant = insertGrant(holderRole, roleResourceId, RESOURCE_TYPE_ROLE, "MANAGE", null, parentCondition);
        Long childGrant = insertGrant(holderRole, childApiResource, RESOURCE_TYPE_API, "VIEW", parentGrant, null);
        Long bystanderGrant = insertGrant(holderRole, childApiResource, RESOURCE_TYPE_API, "CREATE", null, bystanderCondition);

        // 回到服务身份：随后的同步 DELETE / 全量同步以该服务身份执行
        TenantContextHolder.setTenantId(TENANT);
        AccessRequestContext.bind(RequestContext.service(TENANT, source));
        return new RoleFootprint(roleId, externalId, roleResourceId, heldGrant, holderRole, parentGrant, childGrant,
            bystanderGrant, parentCondition, bystanderCondition, member);
    }

    /** 角色同步的单条 DELETE 请求：版本取建档版本（{@code SYNCED_AT}/1）之后的下一个版本。 */
    private AbstractRoleSyncReq roleDeleteReq(String roleTypeCode, String externalId, String source) {
        return new AbstractRoleSyncReq("DELETE", roleTypeCode, externalId, null, null, null, ROLE_TREE_ROOT,
            null, null, null, source, "role", externalId, new SyncVersionRef(SYNCED_AT.plusDays(1), 2L));
    }

    private void assertRoleFootprintRecycled(RoleFootprint role) {
        assertThat(deleteFlag("abstract_role", role.roleId())).isNotZero();
        // 旧实现（只回收角色持有的授权行）下 ROLE 投影行、绑定行与目标侧授权残留，以下断言必红
        assertThat(deleteFlag("resource_entity", role.roleResourceId())).isNotZero();
        assertThat(validGrantCount(role.heldGrant(), role.parentGrant(), role.childGrant())).isZero();
        assertThat(validGrantCount(role.bystanderGrant())).isEqualTo(1);
        // 内联条件随授权行消亡：无关授权行上的内联条件原样保留
        assertThat(grantInlineHash(role.bystanderGrant())).isEqualTo(inlineHashOf(role.bystanderCondition()));
        assertThat(validUserRoles(role.member())).isZero();
        // 目标侧授权行经授权事实门面软删：持有角色的授权版本随之递增
        assertThat(grantVersion(role.holderRole())).isPositive();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Set<Long>> roleIds = ArgumentCaptor.forClass(Set.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Set<Long>> userIds = ArgumentCaptor.forClass(Set.class);
        verify(publisher, atLeastOnce()).publish(eq(TENANT), roleIds.capture(), userIds.capture(), anySet());
        assertThat(roleIds.getValue()).contains(role.holderRole());
        assertThat(userIds.getValue()).contains(role.member());
    }

    /** 外部主体及其附着事实（USER 投影行、目标侧授权），供同步删除前后比对。 */
    private record SubjectFootprint(Long subjectId, String externalId, Long userResourceId, Long holderRole,
                                    Long parentGrant, Long childGrant, Long bystanderGrant,
                                    String parentCondition, String bystanderCondition) {
    }

    /** 外部角色及其附着事实（ROLE 投影行、成员绑定、持有授权与目标侧授权），供同步删除前后比对。 */
    private record RoleFootprint(Long roleId, String externalId, Long roleResourceId, Long heldGrant,
                                 Long holderRole, Long parentGrant, Long childGrant, Long bystanderGrant,
                                 String parentCondition, String bystanderCondition, Long member) {
    }

    /** 操作 ID（T-ACCESS-172：授权行引用 operation_permission.id，按业务键解析）。 */
    private long operationId(int resourceType, String operationCode) {
        return OperationFixtures.operationId(jdbc, TENANT, resourceType, operationCode);
    }
}
