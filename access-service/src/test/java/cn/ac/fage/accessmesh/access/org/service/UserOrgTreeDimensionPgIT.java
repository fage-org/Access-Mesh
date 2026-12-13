package cn.ac.fage.accessmesh.access.org.service;

import cn.ac.fage.accessmesh.access.engine.AdminPermissionValidator;
import cn.ac.fage.accessmesh.access.infrastructure.AccessRequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.RequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.TenantContextHolder;
import cn.ac.fage.accessmesh.access.infrastructure.cache.PermInvalidationPublisher;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.it.ItInfra;
import cn.ac.fage.accessmesh.access.org.dto.req.OrgTreeConfigUpdateReq;
import cn.ac.fage.accessmesh.access.org.dto.req.UserOrgAssignReq;
import cn.ac.fage.accessmesh.access.projection.LocalProjectionDomainService;
import cn.ac.fage.accessmesh.access.user.dto.req.UserCreateReq;
import cn.ac.fage.accessmesh.access.user.dto.resp.UserCreateResp;
import cn.ac.fage.accessmesh.access.user.service.UserWriteAppService;
import cn.ac.fage.accessmesh.common.exception.BizException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static cn.ac.fage.accessmesh.access.it.GatewayTestSignatures.PUBLIC_KEYS;

/**
 * T-ACCESS-170 成员关系按树维度（{@code sys_user_org.tree_config_id}）的真实落库回归锁
 * （真实 PostgreSQL + Redis，Testcontainers；Docker 不可用时自动跳过）。
 * <p>
 * 经生产入口（{@code assignUserToOrgs}/{@code setPrimaryOrg}/{@code createUser(orgId)}）断言：
 * 关系行落组织所属树配置；{@code single_assoc} 按「树内已有组织归属 + 本次新增」限制且岗位关系
 * 不计入；主组织仅默认树生效、同树旧主先清再写（默认树主组织唯一部分索引不冲突）；
 * 游离组织整批拒绝。旧实现（关系行无树归属、主标记跨树误写、single_assoc 只看请求个数）
 * 下本类必红。
 * </p>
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
    "JWT_SECRET_KEY=test-jwt-secret-for-user-org-tree-dimension",
    "ACCESSMESH_SIGNATURE_PUBLIC_KEYS=" + PUBLIC_KEYS,
    "PERM_INTERNAL_SECRET=test-internal-secret-for-user-org-tree-dimension"
})
class UserOrgTreeDimensionPgIT {

    private static final Long TENANT = 1L;
    private static final Long OPERATOR = 9L;

    private static final int ORG = 1;
    private static final int POSITION = 2;

    // 默认树（single_assoc=false）：根 + 两个叶子
    private static final long DEFAULT_ROOT = 918001L;
    private static final long DEFAULT_LEAF_A = 918002L;
    private static final long DEFAULT_LEAF_B = 918003L;
    private static final long DEFAULT_TREE_CONFIG = 918011L;
    // 业务树（single_assoc=true）：根 + 两个普通组织 + 一个岗位
    private static final long BUSINESS_ROOT = 918100L;
    private static final long BUSINESS_ORG_A = 918101L;
    private static final long BUSINESS_ORG_B = 918102L;
    private static final long BUSINESS_POSITION = 918103L;
    private static final long BUSINESS_TREE_CONFIG = 918111L;
    // 游离组织（不属于任何已配置树）
    private static final long DETACHED_ORG = 918201L;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        ItInfra.register(registry, UserOrgTreeDimensionPgIT.class);
    }

    @Autowired
    private UserOrgWriteAppService userOrgWriteAppService;
    @Autowired
    private UserOrgAppService userOrgAppService;
    @Autowired
    private OrgTreeConfigAppService orgTreeConfigAppService;
    @Autowired
    private UserWriteAppService userWriteAppService;
    @Autowired
    private LocalProjectionDomainService localProjectionDomainService;
    @Autowired
    private JdbcTemplate jdbc;

    /** 门禁 mock（void 方法默认通过）：本类聚焦树维度归属事实落库。 */
    @MockitoBean
    private AdminPermissionValidator permissionValidator;

    @MockitoBean
    private PermInvalidationPublisher publisher;

    @BeforeEach
    void setUp() {
        jdbc.execute("DELETE FROM user_role WHERE tenant_id = " + TENANT);
        jdbc.execute("DELETE FROM sys_user_org WHERE tenant_id = " + TENANT);
        jdbc.execute("DELETE FROM sys_user WHERE tenant_id = " + TENANT);
        jdbc.execute("DELETE FROM sys_org_tree_config WHERE tenant_id = " + TENANT);
        jdbc.execute("DELETE FROM sys_org WHERE tenant_id = " + TENANT);
        jdbc.execute("DELETE FROM resource_entity WHERE tenant_id = " + TENANT
            + " AND owner_service_code = 'access-service'");
        jdbc.execute("DELETE FROM abstract_user WHERE tenant_id = " + TENANT
            + " AND owner_service_code = 'access-service'");
        jdbc.execute("DELETE FROM abstract_role WHERE tenant_id = " + TENANT
            + " AND owner_service_code = 'access-service'");

        insertOrg(DEFAULT_ROOT, null, ORG, "t170-default-root");
        insertOrg(DEFAULT_LEAF_A, DEFAULT_ROOT, ORG, "t170-default-leaf-a");
        insertOrg(DEFAULT_LEAF_B, DEFAULT_ROOT, ORG, "t170-default-leaf-b");
        insertOrg(BUSINESS_ROOT, null, ORG, "t170-business-root");
        insertOrg(BUSINESS_ORG_A, BUSINESS_ROOT, ORG, "t170-business-a");
        insertOrg(BUSINESS_ORG_B, BUSINESS_ROOT, ORG, "t170-business-b");
        insertOrg(BUSINESS_POSITION, BUSINESS_ROOT, POSITION, "t170-business-position");
        insertOrg(DETACHED_ORG, null, ORG, "t170-detached");
        insertTreeConfig(DEFAULT_TREE_CONFIG, DEFAULT_ROOT, true, false);
        insertTreeConfig(BUSINESS_TREE_CONFIG, BUSINESS_ROOT, false, true);
        // 组织角色投影先父后子（bindUserOrg 解析依赖）
        localProjectionDomainService.upsertAdminOrg(TENANT, DEFAULT_ROOT, ORG, "默认根", null, null, 1);
        localProjectionDomainService.upsertAdminOrg(TENANT, DEFAULT_LEAF_A, ORG, "默认叶子A", DEFAULT_ROOT, ORG, 1);
        localProjectionDomainService.upsertAdminOrg(TENANT, DEFAULT_LEAF_B, ORG, "默认叶子B", DEFAULT_ROOT, ORG, 1);
        localProjectionDomainService.upsertAdminOrg(TENANT, BUSINESS_ROOT, ORG, "业务根", null, null, 1);
        localProjectionDomainService.upsertAdminOrg(TENANT, BUSINESS_ORG_A, ORG, "业务A", BUSINESS_ROOT, ORG, 1);
        localProjectionDomainService.upsertAdminOrg(TENANT, BUSINESS_ORG_B, ORG, "业务B", BUSINESS_ROOT, ORG, 1);
        localProjectionDomainService.upsertAdminOrg(
            TENANT, BUSINESS_POSITION, POSITION, "业务岗位", BUSINESS_ROOT, ORG, 1);
        localProjectionDomainService.upsertAdminOrg(TENANT, DETACHED_ORG, ORG, "游离组织", null, null, 1);

        TenantContextHolder.setTenantId(TENANT);
        AccessRequestContext.bind(RequestContext.user(TENANT, OPERATOR));
    }

    @AfterEach
    void tearDown() {
        AccessRequestContext.clear();
        TenantContextHolder.clear();
    }

    @Test
    @DisplayName("assign：关系行按组织所属树落 tree_config_id；主组织仅默认树生效")
    void assignShouldWriteTreeConfigPerOrgAndPrimaryOnlyInDefaultTree() {
        long userId = createUserWithoutOrg("t170-tree-a");

        userOrgWriteAppService.assignUserToOrgs(
            new UserOrgAssignReq(userId, List.of(DEFAULT_LEAF_A, BUSINESS_ORG_A), DEFAULT_LEAF_A));

        Map<Long, Map<String, Object>> relations = relationsOf(userId);
        assertThat(relations).containsOnlyKeys(DEFAULT_LEAF_A, BUSINESS_ORG_A);
        assertRelation(relations.get(DEFAULT_LEAF_A), DEFAULT_TREE_CONFIG, true);
        assertRelation(relations.get(BUSINESS_ORG_A), BUSINESS_TREE_CONFIG, false);
    }

    @Test
    @DisplayName("single_assoc 树：树内第二个普通组织被拒 10106，岗位关系不计入归属数")
    void singleAssocTreeShouldRejectSecondRegularOrgButIgnorePosition() {
        long userId = createUserWithoutOrg("t170-tree-b");

        userOrgWriteAppService.assignUserToOrgs(new UserOrgAssignReq(userId, List.of(BUSINESS_ORG_A), null));

        assertBizError(() -> userOrgWriteAppService.assignUserToOrgs(
            new UserOrgAssignReq(userId, List.of(BUSINESS_ORG_B), null)), AccessErrorCode.ORG_SINGLE_ASSOC_VIOLATION);
        assertThat(relationsOf(userId)).containsOnlyKeys(BUSINESS_ORG_A);

        userOrgWriteAppService.assignUserToOrgs(new UserOrgAssignReq(userId, List.of(BUSINESS_POSITION), null));

        Map<Long, Map<String, Object>> relations = relationsOf(userId);
        assertThat(relations).containsOnlyKeys(BUSINESS_ORG_A, BUSINESS_POSITION);
        assertRelation(relations.get(BUSINESS_POSITION), BUSINESS_TREE_CONFIG, false);
    }

    @Test
    @DisplayName("非默认树的 primaryOrgId 不生效（关系行非主）；primaryOrgId 既不在 orgIds 也非已有关系 → 11015 零写入")
    void primaryOutsideDefaultTreeShouldBeIgnoredAndUnknownPrimaryRejected() {
        long userId = createUserWithoutOrg("t170-tree-c");

        userOrgWriteAppService.assignUserToOrgs(new UserOrgAssignReq(userId, List.of(BUSINESS_ORG_A), BUSINESS_ORG_A));
        assertRelation(relationsOf(userId).get(BUSINESS_ORG_A), BUSINESS_TREE_CONFIG, false);

        assertBizError(() -> userOrgWriteAppService.assignUserToOrgs(
            new UserOrgAssignReq(userId, List.of(DEFAULT_LEAF_A), DETACHED_ORG + 999_000L)),
            AccessErrorCode.USER_ORG_RELATION_NOT_FOUND);
        assertThat(relationsOf(userId)).as("拒绝路径零写入").containsOnlyKeys(BUSINESS_ORG_A);
    }

    @Test
    @DisplayName("带主组织追加：同树旧主先清再写，默认树主组织始终唯一（唯一部分索引不冲突）")
    void assignWithPrimaryShouldClearOldPrimaryBeforeInsert() {
        long userId = createUserWithoutOrg("t170-tree-d");

        userOrgWriteAppService.assignUserToOrgs(
            new UserOrgAssignReq(userId, List.of(DEFAULT_LEAF_A), DEFAULT_LEAF_A));
        assertRelation(relationsOf(userId).get(DEFAULT_LEAF_A), DEFAULT_TREE_CONFIG, true);

        userOrgWriteAppService.assignUserToOrgs(
            new UserOrgAssignReq(userId, List.of(DEFAULT_LEAF_B), DEFAULT_LEAF_B));

        Map<Long, Map<String, Object>> relations = relationsOf(userId);
        assertRelation(relations.get(DEFAULT_LEAF_B), DEFAULT_TREE_CONFIG, true);
        assertRelation(relations.get(DEFAULT_LEAF_A), DEFAULT_TREE_CONFIG, false);
        assertThat(primaryCount(userId)).isEqualTo(1);
    }

    @Test
    @DisplayName("setPrimary：默认树内切换主标记；其他树与游离组织 → 11014")
    void setPrimaryShouldSwitchWithinDefaultTreeAndRejectOthers() {
        long userId = createUserWithoutOrg("t170-tree-e");
        userOrgWriteAppService.assignUserToOrgs(
            new UserOrgAssignReq(userId, List.of(DEFAULT_LEAF_A, DEFAULT_LEAF_B), null));

        assertBizError(() -> userOrgAppService.setPrimaryOrg(userId, BUSINESS_ORG_A),
            AccessErrorCode.PRIMARY_MUST_BE_IN_DEFAULT_TREE);
        assertBizError(() -> userOrgAppService.setPrimaryOrg(userId, DETACHED_ORG),
            AccessErrorCode.PRIMARY_MUST_BE_IN_DEFAULT_TREE);

        userOrgAppService.setPrimaryOrg(userId, DEFAULT_LEAF_B);

        assertRelation(relationsOf(userId).get(DEFAULT_LEAF_B), DEFAULT_TREE_CONFIG, true);
        assertRelation(relationsOf(userId).get(DEFAULT_LEAF_A), DEFAULT_TREE_CONFIG, false);
    }

    @Test
    @DisplayName("createUser(orgId)：默认树关系行落默认树配置并为主组织")
    void createUserWithOrgShouldWriteDefaultTreeConfigAndPrimary() {
        UserCreateResp created = userWriteAppService.createUser(
            new UserCreateReq("t170-tree-f", "建用户", null, null, 1, DEFAULT_LEAF_A, null));

        Map<Long, Map<String, Object>> relations = relationsOf(created.id());
        assertThat(relations).containsOnlyKeys(DEFAULT_LEAF_A);
        assertRelation(relations.get(DEFAULT_LEAF_A), DEFAULT_TREE_CONFIG, true);
    }

    @Test
    @DisplayName("游离组织：assign 整批拒绝 11002，零写入")
    void detachedOrgShouldBeRejected() {
        long userId = createUserWithoutOrg("t170-tree-g");

        assertBizError(() -> userOrgWriteAppService.assignUserToOrgs(
            new UserOrgAssignReq(userId, List.of(DEFAULT_LEAF_A, DETACHED_ORG), null)),
            AccessErrorCode.ORG_TREE_ROOT_NOT_RESOLVED);

        assertThat(relationsOf(userId)).isEmpty();
    }

    @Test
    @DisplayName("默认树主组织唯一部分索引：同一用户第二条主归属被数据库拒绝")
    void uniqueIndexShouldRejectSecondPrimary() {
        long userId = createUserWithoutOrg("t170-tree-h");

        assertThatThrownBy(() -> {
            jdbc.update("INSERT INTO sys_user_org (tenant_id, user_id, org_id, tree_config_id, is_primary) "
                + "VALUES (?, ?, ?, ?, true)", TENANT, userId, DEFAULT_LEAF_A, DEFAULT_TREE_CONFIG);
            jdbc.update("INSERT INTO sys_user_org (tenant_id, user_id, org_id, tree_config_id, is_primary) "
                + "VALUES (?, ?, ?, ?, true)", TENANT, userId, DEFAULT_LEAF_B, DEFAULT_TREE_CONFIG);
        }).isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    @DisplayName("single_assoc 由 false 收紧为 true：存在多非岗位组织归属用户拒绝 10106；移除多余归属（仅留 1 组织 + 岗位）后放行")
    void updateOrgTreeConfigShouldGuardSingleAssocTighteningOnRealPostgres() {
        long userId = createUserWithoutOrg("t170-tighten");
        // 默认树初始 single_assoc=false，给用户分配两个非岗位组织
        userOrgWriteAppService.assignUserToOrgs(
            new UserOrgAssignReq(userId, List.of(DEFAULT_LEAF_A, DEFAULT_LEAF_B), DEFAULT_LEAF_A));

        assertBizError(() -> orgTreeConfigAppService.updateOrgTreeConfig(
            new OrgTreeConfigUpdateReq(DEFAULT_TREE_CONFIG, null, null, null, true)),
            AccessErrorCode.ORG_SINGLE_ASSOC_VIOLATION);
        assertThat(jdbc.queryForObject(
            "SELECT single_assoc FROM sys_org_tree_config WHERE tenant_id = ? AND id = ?",
            Boolean.class, TENANT, DEFAULT_TREE_CONFIG)).isFalse();

        // 移除其中一个非岗位组织，并在默认树下增加一个岗位归属：岗位不计入单关联上限，应允许收紧为 true
        userOrgWriteAppService.removeUserFromOrg(userId, DEFAULT_LEAF_B);
        long defaultPosition = 918004L;
        insertOrg(defaultPosition, DEFAULT_ROOT, POSITION, "t170-default-position");
        localProjectionDomainService.upsertAdminOrg(TENANT, defaultPosition, POSITION, "默认岗位", DEFAULT_ROOT, ORG, 1);
        userOrgWriteAppService.assignUserToOrgs(
            new UserOrgAssignReq(userId, List.of(defaultPosition), null));

        orgTreeConfigAppService.updateOrgTreeConfig(
            new OrgTreeConfigUpdateReq(DEFAULT_TREE_CONFIG, null, null, null, true));
        assertThat(jdbc.queryForObject(
            "SELECT single_assoc FROM sys_org_tree_config WHERE tenant_id = ? AND id = ?",
            Boolean.class, TENANT, DEFAULT_TREE_CONFIG)).isTrue();
    }

    // ==================== 数据装配与断言辅助 ====================

    private long createUserWithoutOrg(String username) {
        return userWriteAppService.createUser(
            new UserCreateReq(username, "树维度用户", null, null, 1, null, null)).id();
    }

    private void insertOrg(long orgId, Long parentId, int orgType, String code) {
        jdbc.update("INSERT INTO sys_org (id, tenant_id, parent_id, org_type, code, name, level, sort_order, status, delete_flag)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?, 0, 1, 0)",
            orgId, TENANT, parentId, orgType, code, code, parentId == null ? 1 : 2);
    }

    private void insertTreeConfig(long configId, long rootOrgId, boolean isDefault, boolean singleAssoc) {
        jdbc.update("INSERT INTO sys_org_tree_config"
                + " (id, tenant_id, root_org_id, tree_name, tree_type, is_default, single_assoc)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?)",
            configId, TENANT, rootOrgId, "tree-" + configId, isDefault ? "ORG" : "BUSINESS", isDefault, singleAssoc);
    }

    private static void assertBizError(org.assertj.core.api.ThrowableAssert.ThrowingCallable callable,
                                       AccessErrorCode expected) {
        assertThatThrownBy(callable)
            .isInstanceOf(BizException.class)
            .extracting(ex -> ((BizException) ex).getErrorCode())
            .isEqualTo(expected.getCode());
    }

    /** orgId → 关系行（tree_config_id / is_primary）。 */
    private Map<Long, Map<String, Object>> relationsOf(long userId) {
        Map<Long, Map<String, Object>> relations = new LinkedHashMap<>();
        for (Map<String, Object> row : jdbc.queryForList(
            "SELECT org_id, tree_config_id, is_primary FROM sys_user_org "
                + "WHERE tenant_id = ? AND user_id = ? AND delete_flag = 0 ORDER BY org_id", TENANT, userId)) {
            relations.put(((Number) row.get("org_id")).longValue(), row);
        }
        return relations;
    }

    private long primaryCount(long userId) {
        return jdbc.queryForObject(
            "SELECT COUNT(*) FROM sys_user_org WHERE tenant_id = ? AND user_id = ? AND is_primary = true AND delete_flag = 0",
            Long.class, TENANT, userId);
    }

    private static void assertRelation(Map<String, Object> row, long treeConfigId, boolean primary) {
        assertThat(row).as("关系行应存在").isNotNull();
        assertThat(((Number) row.get("tree_config_id")).longValue()).as("tree_config_id").isEqualTo(treeConfigId);
        assertThat((Boolean) row.get("is_primary")).as("is_primary").isEqualTo(primary);
    }
}
