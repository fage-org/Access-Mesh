package cn.ac.fage.accessmesh.access.org.service;

import cn.ac.fage.accessmesh.access.engine.AdminPermissionValidator;
import cn.ac.fage.accessmesh.access.infrastructure.AccessRequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.RequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.TenantContextHolder;
import cn.ac.fage.accessmesh.access.it.ItInfra;
import cn.ac.fage.accessmesh.access.infrastructure.cache.PermInvalidationPublisher;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.projection.LocalProjectionDomainService;
import cn.ac.fage.accessmesh.common.exception.BizException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static cn.ac.fage.accessmesh.access.it.GatewayTestSignatures.PUBLIC_KEYS;

/**
 * T-ACCESS-005 第十四轮评审 P2 补充：在 UNBIND 的 Spring 事务路径（removeUserFromOrg / deleteOrg）
 * 注入投影缺失故障，真实断言「管理事实整体回滚」。
 * <p>
 * 对比纯 Mock 单测（{@code LocalProjectionDomainServiceImplTest} 只 verify 投影软删未执行）：
 * 本测试经 Spring 事务代理调用真实 {@code UserOrgWriteAppService}/{@code OrgWriteAppService}
 * （@Transactional 生效），真实 PostgreSQL（Testcontainers）落库管理事实（sys_org/sys_user_org），
 * 用 @MockitoSpyBean 在 {@code unbindUserOrg}/{@code batchUnbindUserOrg} 注入投影缺失异常，
 * 断言管理事实仍存在（删除被回滚）、回滚不发布缓存失效。
 * Docker 不可用时由 Testcontainers 自动跳过。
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
    "JWT_SECRET_KEY=test-jwt-secret-for-user-org-fault-injection",
    "ACCESSMESH_SIGNATURE_PUBLIC_KEYS=" + PUBLIC_KEYS,
    "PERM_INTERNAL_SECRET=test-internal-secret-for-user-org-fault-injection"
})
class UserOrgWriteAppServiceFaultInjectionIT {

    private static final Long TENANT = 1L;
    private static final Long OPERATOR = 9L;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        ItInfra.register(registry, UserOrgWriteAppServiceFaultInjectionIT.class);
    }

    @Autowired
    private UserOrgWriteAppService userOrgWriteAppService;

    @Autowired
    private OrgWriteAppService orgWriteAppService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    /** 投影层 spy：仅指定方法注入故障，其余真实（成功用例全链路落库）。 */
    @MockitoSpyBean
    private LocalProjectionDomainService localProjectionDomainService;

    /** 失效广播 mock：断言「回滚不发布变更」。 */
    @MockitoBean
    private PermInvalidationPublisher publisher;

    /** 门禁 mock（void 方法默认通过）：解绑/删组织不依赖操作者权限数据。 */
    @MockitoBean
    private AdminPermissionValidator permissionValidator;

    @MockitoSpyBean
    private cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport treeLocks;
    @Autowired
    private org.springframework.transaction.PlatformTransactionManager transactions;

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void memberWriteMustUsePositionParentCommittedBeforeItsLock(boolean assign) {
        long user = 30101L, treeRoot = 30200L, oldOrg = 30201L, newOrg = 30202L, position = 30203L;
        // 三组织同属一棵已配置的非默认树：assign 按组织所属树配置写 tree_config_id（T-ACCESS-170），
        // 游离组织整批拒绝；岗位并发迁移到 newOrg 后仍须落在同一棵树内
        insertOrg(treeRoot, "tree-root");
        insertOrg(oldOrg, "old-org");
        insertOrg(newOrg, "new-org");
        insertOrg(position, "position");
        jdbcTemplate.update("UPDATE sys_org SET parent_id=? WHERE id IN (?, ?)", treeRoot, oldOrg, newOrg);
        jdbcTemplate.update(
            "INSERT INTO sys_org_tree_config (tenant_id, root_org_id, tree_name, tree_type, is_default, single_assoc, delete_flag)"
                + " VALUES (?, ?, '成员树', 'BUSINESS', false, false, 0)", TENANT, treeRoot);
        jdbcTemplate.update("UPDATE sys_org SET org_type=2, parent_id=? WHERE id=?", oldOrg, position);
        long subject = localProjectionDomainService.upsertAdminUser(TENANT, user, "member", true);
        localProjectionDomainService.upsertAdminOrg(TENANT, treeRoot, 1, "tree-root", null, null, 1);
        localProjectionDomainService.upsertAdminOrg(TENANT, oldOrg, 1, "old", treeRoot, 1, 1);
        localProjectionDomainService.upsertAdminOrg(TENANT, newOrg, 1, "new", treeRoot, 1, 1);
        localProjectionDomainService.upsertAdminOrg(TENANT, position, 2, "position", oldOrg, 1, 1);
        if (!assign) {
            insertUserOrg(user, position);
            localProjectionDomainService.bindUserOrg(TENANT, user, position, "POSITION", oldOrg);
        }
        var moveOnce = new java.util.concurrent.atomic.AtomicBoolean(true);
        org.mockito.Mockito.doAnswer(call -> {
            if (moveOnce.compareAndSet(true, false)) {
                java.util.concurrent.CompletableFuture.runAsync(() -> {
                    TenantContextHolder.setTenantId(TENANT);
                    try {
                        new org.springframework.transaction.support.TransactionTemplate(transactions)
                            .executeWithoutResult(status -> {
                                treeLocks.lockTreeWrites(TENANT,
                                    cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport.TreeLockTarget.SYS_ORG);
                                jdbcTemplate.update("UPDATE sys_org SET parent_id=? WHERE id=?", newOrg, position);
                                localProjectionDomainService.migratePositionRelation(TENANT, position, oldOrg, newOrg);
                            });
                    } finally {
                        TenantContextHolder.clear();
                    }
                }).get(20, java.util.concurrent.TimeUnit.SECONDS);
            }
            return call.callRealMethod();
        }).when(treeLocks).lockTreeWrites(anyLong(), any());

        if (assign) {
            userOrgWriteAppService.assignUserToOrgs(
                new cn.ac.fage.accessmesh.access.org.dto.req.UserOrgAssignReq(user, java.util.List.of(position), null));
            assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM user_role ur JOIN abstract_role relation ON relation.id=ur.relation_id
                WHERE ur.tenant_id=? AND ur.abstract_user_id=? AND ur.delete_flag=0 AND relation.external_id=?
                """, Integer.class, TENANT, subject, String.valueOf(newOrg))).isEqualTo(1);
        } else {
            userOrgWriteAppService.removeUserFromOrg(user, position);
            assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM user_role WHERE tenant_id=? AND abstract_user_id=? AND delete_flag=0",
                Integer.class, TENANT, subject)).isZero();
        }
    }


    @BeforeEach
    void setUp() {
        TenantContextHolder.setTenantId(TENANT);
        AccessRequestContext.bind(RequestContext.user(TENANT, OPERATOR));
        jdbcTemplate.execute("DELETE FROM user_role WHERE tenant_id = " + TENANT);
        jdbcTemplate.execute(
            "DELETE FROM resource_entity WHERE tenant_id = " + TENANT + " AND owner_service_code = 'access-service'");
        jdbcTemplate.execute(
            "DELETE FROM abstract_user WHERE tenant_id = " + TENANT + " AND owner_service_code = 'access-service'");
        jdbcTemplate.execute(
            "DELETE FROM abstract_role WHERE tenant_id = " + TENANT + " AND owner_service_code = 'access-service'");
        jdbcTemplate.execute("DELETE FROM sys_user_org WHERE tenant_id = " + TENANT);
        jdbcTemplate.execute("DELETE FROM sys_org WHERE tenant_id = " + TENANT);
        jdbcTemplate.execute("DELETE FROM sys_org_tree_config WHERE tenant_id = " + TENANT);
    }

    @AfterEach
    void tearDown() {
        AccessRequestContext.clear();
        TenantContextHolder.clear();
    }

    @Test
    @DisplayName("removeUserFromOrg：投影缺失抛错 → 管理事实 sys_user_org 回滚仍存在、不发布缓存失效")
    void unbindProjectionMissingRollsBackFactWithoutInvalidation() {
        long userId = 10001L;
        long orgId = 20001L;
        insertOrg(orgId, "code-20001");
        insertUserOrg(userId, orgId);

        // 投影层注入「用户/角色投影缺失」故障（与单测 fail-closed 语义一致，但经真实 Spring 事务路径）
        doThrow(new BizException(AccessErrorCode.USER_ROLE_RELATION_NOT_FOUND.getCode(),
            "local projection missing for user-org unbind"))
            .when(localProjectionDomainService)
            .unbindUserOrg(anyLong(), anyLong(), anyLong(), anyString(), any());

        assertThatThrownBy(() -> userOrgWriteAppService.removeUserFromOrg(userId, orgId))
            .isInstanceOf(BizException.class)
            .hasMessageContaining("local projection missing");

        // 管理事实删除被回滚：关系行与组织行均仍存在（delete_flag=0）
        assertThat(countRows("sys_user_org")).isEqualTo(1);
        assertThat(countRows("sys_org")).isEqualTo(1);
        assertThat(countRows("user_role")).isZero();
        // 回滚：afterCommit 不执行 → 缓存失效不发布
        verify(publisher, never()).publish(anyLong(), any(), any(), any());
    }

    @Test
    @DisplayName("deleteOrg：批量解绑投影缺失抛错 → 管理事实 sys_org/sys_user_org 回滚仍存在、不发布缓存失效")
    void orgDeleteUnbindProjectionMissingRollsBackFacts() {
        long userId = 10002L;
        long orgId = 20002L;
        insertOrg(orgId, "code-20002");
        insertUserOrg(userId, orgId);

        doThrow(new BizException(AccessErrorCode.USER_ROLE_RELATION_NOT_FOUND.getCode(),
            "local projection missing for user-org unbind"))
            .when(localProjectionDomainService)
            .batchUnbindUserOrg(anyLong(), any());

        assertThatThrownBy(() -> orgWriteAppService.deleteOrg(orgId))
            .isInstanceOf(BizException.class)
            .hasMessageContaining("local projection missing");

        // 管理事实删除被回滚：组织软删与成员关系批量删除均未生效
        assertThat(countRows("sys_org")).isEqualTo(1);
        assertThat(countRows("sys_user_org")).isEqualTo(1);
        assertThat(countRows("user_role")).isZero();
        verify(publisher, never()).publish(anyLong(), any(), any(), any());
    }

    @Test
    @DisplayName("成功路径对照：投影完整时解绑落库（事实删除 + 提交后发布缓存失效）")
    void successPathCommitsAndPublishesInvalidation() {
        long userId = 10003L;
        long orgId = 20003L;
        insertOrg(orgId, "code-20003");
        insertUserOrg(userId, orgId);
        // 准备完整投影（spy 默认走真实实现）：用户/组织角色投影齐全，解绑不会 fail-closed
        localProjectionDomainService.upsertAdminUser(TENANT, userId, "解绑用户", true);
        localProjectionDomainService.upsertAdminOrg(TENANT, orgId, 1, "解绑组织", null, null, 1);
        // 容器行/用户投影死字段停写（T-ACCESS-035）：sort_order/extra 落显式 NULL
        // （flex 全列插入，非列默认）——真实 PG 断言锁住「投影不再写死字段」
        orgProjectionDeadFieldAssertions(String.valueOf(orgId));
        userProjectionExtraAssertion(String.valueOf(userId));

        userOrgWriteAppService.removeUserFromOrg(userId, orgId);

        assertThat(countRows("sys_user_org")).isZero();
        // 提交后 @PermissionChange afterCommit flush → 广播失效
        verify(publisher, atLeastOnce()).publish(anyLong(), any(), any(), any());
    }

    /** T-ACCESS-035 回归锁：容器行（ORG/POSITION 投影）不写 sort_order/extra——flex 全列插入落显式 NULL（非列默认），无 orgType 键。 */
    private void orgProjectionDeadFieldAssertions(String orgExternalId) {
        Map<String, Object> roleRow = jdbcTemplate.queryForMap(
            "SELECT sort_order, extra FROM abstract_role"
                + " WHERE tenant_id = ? AND role_type = (SELECT type_value FROM type_definition"
                + " WHERE tenant_id = ? AND type_key = 'role_type' AND type_code = 'ORG')"
                + " AND external_id = ? AND delete_flag = 0",
            TENANT, TENANT, orgExternalId);
        assertThat(roleRow.get("sort_order")).isNull();
        assertThat(roleRow.get("extra")).isNull();
    }

    /** T-ACCESS-035 回归锁：abstract_user 投影行不写 extra（username 投影退役，落显式 NULL）。 */
    private void userProjectionExtraAssertion(String userExternalId) {
        Map<String, Object> userRow = jdbcTemplate.queryForMap(
            "SELECT extra FROM abstract_user"
                + " WHERE tenant_id = ? AND user_type = (SELECT type_value FROM type_definition"
                + " WHERE tenant_id = ? AND type_key = 'user_type' AND type_code = 'LOCAL_USER')"
                + " AND external_id = ? AND delete_flag = 0",
            TENANT, TENANT, userExternalId);
        assertThat(userRow.get("extra")).isNull();
    }

    /** 构造管理事实：sys_org 行（普通组织 orgType=1，顶级，游离——不属于任何已配置树）。 */
    private void insertOrg(long orgId, String code) {
        jdbcTemplate.update(
            "INSERT INTO sys_org (id, tenant_id, parent_id, org_type, code, name, level, sort_order, status, delete_flag)"
                + " VALUES (?, ?, NULL, 1, ?, ?, 1, 0, 1, 0)",
            orgId, TENANT, code, code + "-name");
    }

    /** 构造管理事实：sys_user_org 成员关系行；tree_config_id 沿父链取最近的已配置树根，游离组织落 0。 */
    private void insertUserOrg(long userId, long orgId) {
        jdbcTemplate.update(
            "INSERT INTO sys_user_org (tenant_id, user_id, org_id, tree_config_id, is_primary, delete_flag)"
                + " VALUES (?, ?, ?, ?, false, 0)",
            TENANT, userId, orgId, treeConfigIdOf(orgId));
    }

    private long treeConfigIdOf(long orgId) {
        return jdbcTemplate.query("""
                SELECT c.id FROM sys_org_tree_config c
                WHERE c.tenant_id = ? AND c.delete_flag = 0
                  AND c.root_org_id IN (
                      WITH RECURSIVE chain AS (
                          SELECT id, parent_id FROM sys_org WHERE tenant_id = ? AND id = ?
                          UNION ALL
                          SELECT o.id, o.parent_id FROM sys_org o
                          JOIN chain ON o.id = chain.parent_id WHERE o.tenant_id = ?)
                      SELECT id FROM chain)
                ORDER BY c.id LIMIT 1
                """, (rs, i) -> rs.getLong(1), TENANT, TENANT, orgId, TENANT)
            .stream().findFirst().orElse(0L);
    }

    private long countRows(String table) {
        Long count = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM " + table + " WHERE tenant_id = " + TENANT, Long.class);
        return count == null ? 0L : count;
    }
}
