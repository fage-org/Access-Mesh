package cn.ac.fage.accessmesh.access.bootstrap;

import cn.ac.fage.accessmesh.access.auth.dto.LoginReq;
import cn.ac.fage.accessmesh.access.auth.dto.LoginResp;
import cn.ac.fage.accessmesh.access.auth.service.AuthAppService;
import cn.ac.fage.accessmesh.access.bootstrap.AccessBootstrapInitializer;
import cn.ac.fage.accessmesh.access.bootstrap.BootstrapGraphDefinition;
import cn.ac.fage.accessmesh.access.it.ItInfra;
import cn.ac.fage.accessmesh.access.support.OperationFixtures;
import cn.ac.fage.accessmesh.access.bootstrap.BootstrapSeedWriter;
import cn.ac.fage.accessmesh.access.projection.LocalProjectionDomainService;
import cn.dev33.satoken.secure.BCrypt;
import cn.dev33.satoken.context.SaTokenContextForThreadLocalStaff;
import cn.dev33.satoken.servlet.model.SaRequestForServlet;
import cn.dev33.satoken.servlet.model.SaResponseForServlet;
import cn.dev33.satoken.servlet.model.SaStorageForServlet;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.stream.Stream;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

/**
 * 空库 bootstrap 幂等三状态验收（T-ACCESS-020，真实 PostgreSQL + Redis，Testcontainers；
 * architecture §14.2/§14.3）。
 * <p>
 * 固定顺序执行：状态①单事务创建固定图（前置：写入链中段与末段两点注入故障证明整体回滚）→ 首管理员
 * 真实登录（验证码经 Redis）→ 状态②整体 no-op（预改密码哈希后重跑，绝不重置）→ 状态③冲突
 * fail-fast（绑定缺失 / 授权缺失 / 映射 serviceCode / ROLE 投影 / 主体禁用 / 主体身份漂移 /
 * API·SERVICE 资源停用 / 固定业务键被其他角色类型占用）→ 授权缺行墓碑三分（T-ACCESS-029，
 * 2026-09-05 定案：缺行 + 同身份键软删墓碑 → WARN 列明授权键放行不补回 / 缺行 + 无任何历史
 * （硬删/残缺）→ 仍拒启）→ 类型种子缺失显式报错。Runner 装配与密码 fail-fast 由
 * {@code PlatformBootstrapTest} 单测覆盖；本 IT 以 enabled=false 上下文手动调
 * initializer（同一 Spring 代理，事务与 @PermissionChange 语义一致）。
 * </p>
 */
@Tag("testcontainers")
@SpringBootTest
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@TestPropertySource(properties = {
    "spring.config.import=optional:classpath:/test-nacos-dummy.yml",
    "spring.cloud.nacos.config.enabled=false",
    "spring.cloud.nacos.config.import-check.enabled=false",
    "spring.cloud.nacos.discovery.enabled=false",
    "accessmesh.sync.scheduler.enabled=false", "access.tenant.gate-repair.enabled=false",
    "access.platform.bootstrap.enabled=false",
    "mybatis-flex.configuration.map-underscore-to-camel-case=true",
    "logging.level.cn.ac.fage.accessmesh=WARN",
})
class AccessBootstrapPgIT {
    @org.junit.jupiter.api.BeforeEach
    void activeTenantFixture() {
        cn.ac.fage.accessmesh.access.it.TenantTestSupport.enableFixture(jdbc,stringRedisTemplate,1L);
    }

    @Autowired
    private cn.ac.fage.accessmesh.access.grant.mapper.RoleResourcePermissionMapper rolePermissionMapper;

    private static final Long TENANT = 1L;
    private static final String BOOTSTRAP_PASSWORD = "Bootstrap-IT-2026!";

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        ItInfra.register(registry, AccessBootstrapPgIT.class);
    }

    @Autowired
    private AccessBootstrapInitializer initializer;
    @Autowired
    private AuthAppService authService;
    @Autowired
    private StringRedisTemplate stringRedisTemplate;
    @Autowired
    private JdbcTemplate jdbc;

    /** 写入组件 spy：两个回滚用例分别在中段 insertGrants 与末段 bindUserOrg 注入故障，其余用例真实执行（用毕 reset）。 */
    @MockitoSpyBean
    private BootstrapSeedWriter seedWriter;

    @MockitoSpyBean
    private LocalProjectionDomainService localProjectionDomainService;

    @Test
    @Order(0)
    @DisplayName("事务性：创建链中段（insertGrants）注入故障 → 单事务整体回滚，全部固定图表无残留")
    void midCreationFailureRollsBackEntireGraph() {
        doThrow(new IllegalStateException("injected: insertGrants failure"))
            .when(seedWriter).insertGrants(anyLong(), anyLong(), any());
        try {
            assertThatThrownBy(() -> initializer.initialize(1L, BOOTSTRAP_PASSWORD))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("injected: insertGrants failure");

            snapshotRowCounts().forEach((table, count) -> assertThat(count)
                .as("回滚后 %s 应无残留行", table).isZero());
        } finally {
            reset(seedWriter);
        }
    }

    @Test
    @Order(0)
    @DisplayName("事务性：创建链末段（默认树 user_role 投影 bindUserOrg）注入故障 → 单事务整体回滚，全部固定图表无残留")
    void tailCreationFailureRollsBackEntireGraph() {
        // 尾链注入：bindUserOrg 前已写入菜单/根组织/ORG 投影/树配置/admin 直绑行——
        // 证明末段与 insertGrants 前段同处一个事务（尾段脱离事务时本用例才可能失败）
        doThrow(new IllegalStateException("injected: bindUserOrg failure"))
            .when(localProjectionDomainService).bindUserOrg(anyLong(), anyLong(), anyLong(), anyString(), any());
        try {
            assertThatThrownBy(() -> initializer.initialize(1L, BOOTSTRAP_PASSWORD))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("injected: bindUserOrg failure");

            snapshotRowCounts().forEach((table, count) -> assertThat(count)
                .as("回滚后 %s 应无残留行", table).isZero());
        } finally {
            reset(localProjectionDomainService);
        }
    }

    @Test
    @Order(1)
    @DisplayName("状态①：空库单事务创建完整固定图（主体链/角色/绑定/SERVICE+API 资源/映射/授权/菜单/默认组织树，总量以本测试计数断言为准）")
    void createsFullGraphOnEmptyDatabase() {
        initializer.initialize(1L, BOOTSTRAP_PASSWORD);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM role_resource_permission p JOIN type_definition t "
            + "ON t.tenant_id=p.tenant_id AND t.type_key='resource_type' AND t.type_code='API' "
            + "AND t.type_value=p.resource_type AND t.delete_flag=0 WHERE p.delete_flag=0", Long.class)).isZero();

        // T-ACCESS-059 无迁移期拍板：固定图服务行为 OPERATION_ADMISSION；全部启用映射绑定业务操作引用
        assertThat(jdbc.queryForObject("SELECT count(*) FROM resource_api_mapping WHERE tenant_id = ? "
            + "AND delete_flag = 0 AND enabled = true AND required_operation_id IS NULL", Long.class, TENANT)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM resource_api_mapping WHERE tenant_id = ? "
            + "AND maintain_source <> 'BOOTSTRAP' AND delete_flag = 0", Long.class, TENANT)).isZero();

        // 首管理员同 ID 主体链（sys_user.id = abstract_user.id，external_id/code = 主体 ID 字符串化）
        Long subjectId = jdbc.queryForObject(
            "SELECT id FROM sys_user WHERE tenant_id = ? AND username = ?",
            Long.class, TENANT, BootstrapGraphDefinition.ADMIN_USERNAME);
        assertThat(subjectId).isNotNull();
        assertThat(jdbc.queryForObject(
            "SELECT external_id FROM abstract_user WHERE tenant_id = ? AND id = ?",
            String.class, TENANT, subjectId)).isEqualTo(String.valueOf(subjectId));
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM resource_entity WHERE tenant_id = ? "
                + "AND resource_type = (SELECT type_value FROM type_definition WHERE tenant_id = 1 AND type_key = 'resource_type' AND type_code = 'USER') "
                + "AND code = ? AND delete_flag = 0",
            Long.class, TENANT, String.valueOf(subjectId))).isEqualTo(1L);

        // 密码 BCrypt 哈希可校验；租户首管理员首次使用必须改密。
        String passwordHash = jdbc.queryForObject(
            "SELECT password FROM sys_user WHERE id = ?", String.class, subjectId);
        assertThat(BCrypt.checkpw(BOOTSTRAP_PASSWORD, passwordHash)).isTrue();
        assertThat(jdbc.queryForObject(
            "SELECT force_reset_pwd FROM sys_user WHERE id = ?", Boolean.class, subjectId)).isTrue();

        // 管理角色（BASIC_ROLE、启用）+ 绑定
        Long roleId = jdbc.queryForObject(
            "SELECT id FROM abstract_role WHERE tenant_id = ? AND external_id = ? AND delete_flag = 0",
            Long.class, TENANT, BootstrapGraphDefinition.ADMIN_ROLE_EXTERNAL_ID);
        assertThat(roleId).isNotNull();
        assertThat(jdbc.queryForObject(
            "SELECT role_type FROM abstract_role WHERE id = ?", Integer.class, roleId))
            .isEqualTo(jdbc.queryForObject(
                "SELECT type_value FROM type_definition WHERE tenant_id = 1 AND type_key = 'role_type' AND type_code = 'BASIC_ROLE'",
                Integer.class));
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM user_role WHERE tenant_id = ? AND abstract_user_id = ? "
                + "AND target_type = 'ROLE' AND target_id = ? AND delete_flag = 0",
            Long.class, TENANT, subjectId, roleId)).isEqualTo(1L);

        // SERVICE 资源 + API 资源 + 映射（目标接口无映射；各联调任务按页消费端点
        // 在 BootstrapGraphDefinition.apiRoutes() 逐条精确注册——Gateway 未映射路径
        // fail-closed；原已在册的端点不重复注册。总量以本测试计数断言为准）
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM resource_entity WHERE tenant_id = ? "
                + "AND resource_type = (SELECT type_value FROM type_definition WHERE tenant_id = 1 AND type_key = 'resource_type' AND type_code = 'SERVICE') "
                + "AND code = 'access-service' AND delete_flag = 0", Long.class, TENANT)).isEqualTo(1L);

        List<String> expectedApiCodes = BootstrapGraphDefinition.apiRoutes().stream()
            .map(route -> BootstrapGraphDefinition.apiResourceCode(route.method(), route.path()))
            .toList();
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM resource_entity WHERE tenant_id = ? "
                + "AND resource_type = (SELECT type_value FROM type_definition WHERE tenant_id = 1 AND type_key = 'resource_type' AND type_code = 'API') "
                + "AND code IN ('" + String.join("','", expectedApiCodes) + "') AND delete_flag = 0",
            Long.class, TENANT)).isEqualTo(90L);
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM resource_api_mapping ram JOIN resource_entity re "
                + "ON ram.resource_entity_id = re.id AND re.tenant_id = ram.tenant_id "
                + "WHERE ram.tenant_id = ? AND ram.delete_flag = 0 "
                + "AND re.resource_type = (SELECT type_value FROM type_definition WHERE tenant_id = 1 AND type_key = 'resource_type' AND type_code = 'API') "
                + "AND re.code LIKE 'POST:%'",
            Long.class, TENANT)).isEqualTo(89L);
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM resource_api_mapping ram JOIN resource_entity re "
                + "ON ram.resource_entity_id = re.id AND re.tenant_id = ram.tenant_id "
                + "WHERE ram.tenant_id = ? AND ram.delete_flag = 0 AND re.code = 'POST:/api/access/role/my-info'",
            Long.class, TENANT)).isEqualTo(0L);

        // T-ACCESS-174：角色授权只读/分档端点网关映射绑定 ROLE:VIEW，写入口 apply-grant-plan 维持 ROLE:MANAGE
        for (String readPath : List.of(
            "/api/access/role-resource-permission/list",
            "/api/access/role-resource-permission/sub-perm-allowed-types",
            "/api/access/role-resource-permission/preview-grant-plan")) {
            assertThat(jdbc.queryForObject(
                "SELECT op.code FROM resource_api_mapping ram JOIN operation_permission op "
                    + "ON ram.required_operation_id = op.id AND op.tenant_id = ram.tenant_id "
                    + "WHERE ram.tenant_id = ? AND ram.service_code = ? AND ram.http_method = 'POST' "
                    + "AND ram.path_pattern = ? AND ram.delete_flag = 0 AND ram.enabled = true",
                String.class, TENANT, BootstrapGraphDefinition.API_SERVICE_CODE, readPath))
                .as("bootstrap 固定图读/分档端点 %s 必须绑定 ROLE:VIEW", readPath)
                .isEqualTo("VIEW");
        }
        assertThat(jdbc.queryForObject(
            "SELECT op.code FROM resource_api_mapping ram JOIN operation_permission op "
                + "ON ram.required_operation_id = op.id AND op.tenant_id = ram.tenant_id "
                + "WHERE ram.tenant_id = ? AND ram.service_code = ? AND ram.http_method = 'POST' "
                + "AND ram.path_pattern = '/api/access/role-resource-permission/apply-grant-plan' "
                + "AND ram.delete_flag = 0 AND ram.enabled = true",
            String.class, TENANT, BootstrapGraphDefinition.API_SERVICE_CODE))
            .as("bootstrap 固定图写入口 apply-grant-plan 必须维持 ROLE:MANAGE")
            .isEqualTo("MANAGE");

        // 授权构成（总量以本测试计数断言为准，不在此注释维护）：业务门禁 scopeAll——
        // 各联调页读写门禁档位（ORG/USER/SYSTEM_CONFIG/RESOURCE/OPERATION 等；菜单种子挂类型走派生
        // 同样要求先持有）；含 SERVICE 四操作类型级 VIEW/MANAGE/MANAGE_API_MAPPING/SYNC_INTERFACE
        // 与 API:ACCESS 类型级+canGrant、DOMAIN:VIEW、
        // CONFLICT_RULE 与 CONDITION 写各档、DEPENDENCY:VIEW（写档随 T-PERM-071 MANIFEST 独占写入退役）、
        // TYPE_DEFINITION 写两档、ADMIN_OAUTH2_CLIENT 四档类型级（2026-10-06 逐任务评审 P1-4：VIEW/CREATE/UPDATE/DELETE）
        // + 每条在册 API 路由派生一条 API:ACCESS 实例授权（各联调任务按页注册，见
        // BootstrapGraphDefinition.apiRoutes()）；canGrant=true=目标 API 实例、API:ACCESS 类型级
        // 与 T-ACCESS-052 最小集四条（SERVICE:MANAGE/MANAGE_API_MAPPING、ORG:MANAGE_MEMBER、
        // USER:VIEW——内置类型实例委派首授构造解锁，2026-09-23 拍板）
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM role_resource_permission WHERE tenant_id = ? AND abstract_role_id = ? "
                + "AND delete_flag = 0 AND grant_source = 'BOOTSTRAP_SEED'",
            Long.class, TENANT, roleId)).isEqualTo(48L);
        int serviceType = jdbc.queryForObject("SELECT type_value FROM type_definition WHERE tenant_id=? AND type_key='resource_type' AND type_code='SERVICE' AND delete_flag=0", Integer.class, TENANT);
        // bootstrap 固定图的 SERVICE:MANAGE 授权行被引用（操作以 operation_permission.id 引用，T-ACCESS-172）
        long serviceManage = OperationFixtures.operationId(jdbc, TENANT, serviceType, "MANAGE");
        assertThat(rolePermissionMapper.selectReferencedOperationIds(TENANT, java.util.Set.of(serviceManage)))
            .containsExactly(serviceManage);

        // 2026-10-06 逐任务评审 P1-4：ADMIN_OAUTH2_CLIENT 四行精确锁——CREATE/VIEW/UPDATE/DELETE
        // （CRUD 预置码组，以操作 ID 引用），scopeAll 类型级、不可转授；负向锁=无其他行
        // （客户端无资源投影，实例级授权不可构造，类型级即终态形态）
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM role_resource_permission WHERE tenant_id = ? AND abstract_role_id = ? "
                + "AND delete_flag = 0 AND scope_all = true AND can_grant = false "
                + "AND operation_permission_id IN (" + Stream.of("CREATE", "VIEW", "UPDATE", "DELETE")
                    .map(code -> OperationFixtures.operationIdByTypeCodeSql(TENANT, "ADMIN_OAUTH2_CLIENT", code))
                    .collect(java.util.stream.Collectors.joining(", ")) + ") "
                + "AND resource_type = (SELECT type_value FROM type_definition WHERE tenant_id = ? "
                + "AND type_key = 'resource_type' AND type_code = 'ADMIN_OAUTH2_CLIENT' AND delete_flag = 0)",
            Long.class, TENANT, roleId, TENANT)).isEqualTo(4L);
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM role_resource_permission WHERE tenant_id = ? AND abstract_role_id = ? "
                + "AND delete_flag = 0 AND scope_all = true "
                + "AND operation_permission_id NOT IN (" + Stream.of("CREATE", "VIEW", "UPDATE", "DELETE")
                    .map(code -> OperationFixtures.operationIdByTypeCodeSql(TENANT, "ADMIN_OAUTH2_CLIENT", code))
                    .collect(java.util.stream.Collectors.joining(", ")) + ") "
                + "AND resource_type = (SELECT type_value FROM type_definition WHERE tenant_id = ? "
                + "AND type_key = 'resource_type' AND type_code = 'ADMIN_OAUTH2_CLIENT' AND delete_flag = 0)",
            Long.class, TENANT, roleId, TENANT)).isZero();
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM role_resource_permission WHERE tenant_id = ? AND abstract_role_id = ? "
                + "AND delete_flag = 0 AND can_grant = true",
            Long.class, TENANT, roleId)).isEqualTo(4L);
        // 原四条转授例外保持。
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM role_resource_permission WHERE tenant_id = ? AND abstract_role_id = ? "
                + "AND delete_flag = 0 AND scope_all = true AND can_grant = true "
                + "AND resource_type = (SELECT type_value FROM type_definition WHERE tenant_id = ? "
                + "AND type_key = 'resource_type' AND type_code = 'SERVICE' AND delete_flag = 0) "
                // 可转授例外：SERVICE:MANAGE / SERVICE:MANAGE_API_MAPPING
                + "AND operation_permission_id IN (" + OperationFixtures.operationIdSql(TENANT, serviceType, "MANAGE")
                + ", " + OperationFixtures.operationIdSql(TENANT, serviceType, "MANAGE_API_MAPPING") + ")",
            Long.class, TENANT, roleId, TENANT)).isEqualTo(2L);
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM role_resource_permission WHERE tenant_id = ? AND abstract_role_id = ? "
                + "AND delete_flag = 0 AND scope_all = true AND can_grant = true "
                + "AND operation_permission_id = " + OperationFixtures.operationIdByTypeCodeSql(TENANT, "ORG", "MANAGE_MEMBER") + " "
                + "AND resource_type = (SELECT type_value FROM type_definition WHERE tenant_id = ? "
                + "AND type_key = 'resource_type' AND type_code = 'ORG' AND delete_flag = 0)",
            Long.class, TENANT, roleId, TENANT)).isEqualTo(1L);
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM role_resource_permission WHERE tenant_id = ? AND abstract_role_id = ? "
                + "AND delete_flag = 0 AND scope_all = true AND can_grant = true "
                + "AND operation_permission_id = " + OperationFixtures.operationIdByTypeCodeSql(TENANT, "USER", "VIEW") + " "
                + "AND resource_type = (SELECT type_value FROM type_definition WHERE tenant_id = ? "
                + "AND type_key = 'resource_type' AND type_code = 'USER' AND delete_flag = 0)",
            Long.class, TENANT, roleId, TENANT)).isEqualTo(1L);
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM role_resource_permission p JOIN resource_entity re "
                + "ON p.resource_entity_id = re.id AND re.tenant_id = p.tenant_id "
                + "WHERE p.tenant_id = ? AND p.abstract_role_id = ? AND p.delete_flag = 0 "
                + "AND p.can_grant = true AND re.code = 'POST:/api/access/role/my-info'",
            Long.class, TENANT, roleId)).isZero();

        // 重复执行不重复建号：admin 唯一、角色唯一
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM sys_user WHERE tenant_id = ? AND username = ? AND delete_flag = 0",
            Long.class, TENANT, BootstrapGraphDefinition.ADMIN_USERNAME)).isEqualTo(1L);

        // 菜单与资源挂接；下面的断言锁定当前固定图。
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM sys_menu WHERE tenant_id = ? AND delete_flag = 0",
            Long.class, TENANT)).isEqualTo(13L);
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM sys_menu WHERE tenant_id = ? AND delete_flag = 0 AND menu_type = 'DIR'",
            Long.class, TENANT)).isEqualTo(1L);
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM sys_menu WHERE tenant_id = ? AND delete_flag = 0 "
                + "AND resource_type IS NOT NULL", Long.class, TENANT)).isEqualTo(10L);
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM sys_menu WHERE tenant_id = ? AND delete_flag = 0 "
                + "AND resource_type IS NOT NULL AND resource_code IS NOT NULL",
            Long.class, TENANT)).isZero();
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM sys_menu WHERE tenant_id = ? AND delete_flag = 0 "
                + "AND parent_id = (SELECT id FROM sys_menu WHERE tenant_id = ? AND path = '/system' "
                + "AND delete_flag = 0)",
            Long.class, TENANT, TENANT)).isEqualTo(11L);
        // 菜单不做 resource_entity 投影（T-ACCESS-170）：访问控制统一走类型级 MENU:* 门禁，
        // 固定图自举后不得残留任何 MENU 资源行（含软删行）
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM resource_entity WHERE tenant_id = ? "
                + "AND resource_type = (SELECT type_value FROM type_definition "
                + "WHERE tenant_id = 1 AND type_key = 'resource_type' AND type_code = 'MENU')",
            Long.class, TENANT)).isZero();

        // 默认组织树种子（T-FE-015）：根组织（稳定业务键 root）+ 默认树配置 + admin 直绑根组织
        // （isPrimary）+ ORG 投影 + user_role 投影——/user/page 与 member-candidates 为默认树
        // 身份目录视图，无默认树配置则用户列表恒空（空库首用死锁，故入固定图）
        Long rootOrgId = jdbc.queryForObject(
            "SELECT id FROM sys_org WHERE tenant_id = ? AND code = 'root' AND delete_flag = 0",
            Long.class, TENANT);
        assertThat(rootOrgId).isNotNull();
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM sys_org_tree_config WHERE tenant_id = ? AND is_default = true "
                + "AND root_org_id = ? AND tree_type = 'ORG' AND delete_flag = 0",
            Long.class, TENANT, rootOrgId)).isEqualTo(1L);
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM sys_user_org WHERE tenant_id = ? AND user_id = ? AND org_id = ? "
                + "AND is_primary = true AND delete_flag = 0",
            Long.class, TENANT, subjectId, rootOrgId)).isEqualTo(1L);
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM resource_entity WHERE tenant_id = ? AND delete_flag = 0 "
                + "AND resource_type = (SELECT type_value FROM type_definition "
                + "WHERE tenant_id = 1 AND type_key = 'resource_type' AND type_code = 'ORG') "
                + "AND code = ?",
            Long.class, TENANT, String.valueOf(rootOrgId))).isEqualTo(1L);
        // 组织型 user_role 投影：admin 直绑根组织产生指向 ORG 投影角色的 user_role 行
        // （bindUserOrg 轨道；/user/page 身份目录视图的数据底座）
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM user_role ur JOIN abstract_role ar "
                + "ON ur.target_id = ar.id AND ar.tenant_id = ur.tenant_id "
                + "JOIN abstract_user au ON ur.abstract_user_id = au.id AND au.tenant_id = ur.tenant_id "
                + "WHERE ur.tenant_id = ? AND ur.delete_flag = 0 AND ur.target_type = 'ROLE' "
                + "AND au.external_id = ? AND ar.role_type = (SELECT type_value FROM type_definition "
                + "WHERE tenant_id = 1 AND type_key = 'role_type' AND type_code = 'ORG') "
                + "AND ar.external_id = ?",
            Long.class, TENANT, String.valueOf(subjectId), String.valueOf(rootOrgId))).isEqualTo(1L);
    }

    @Test
    @Order(2)
    @DisplayName("登录验证：开通租户的首管理员经真实验证码登录成功（clientId 不参与认证）")
    void bootstrapAdminCanLoginWithRealCaptcha() {
        var captcha = authService.generateCaptcha();
        String captchaCode = stringRedisTemplate.opsForValue().get("captcha:" + captcha.captchaId());
        assertThat(captchaCode).isNotBlank();

        // Direct service invocation has no servlet filter to establish Sa-Token's request context.
        var request = new MockHttpServletRequest();
        SaTokenContextForThreadLocalStaff.setModelBox(new SaRequestForServlet(request),
            new SaResponseForServlet(new MockHttpServletResponse()), new SaStorageForServlet(request));
        try {
            LoginResp resp = authService.login(new LoginReq(
                cn.ac.fage.accessmesh.access.it.TenantTestSupport.CODE, BootstrapGraphDefinition.ADMIN_USERNAME, BOOTSTRAP_PASSWORD,
                captcha.captchaId(), captchaCode, "admin-web"));
            assertThat(resp.accessToken()).isNotBlank();
            assertThat(resp.forceResetPwd()).isTrue();
        } finally {
            SaTokenContextForThreadLocalStaff.clearModelBox();
        }
    }

    @Test
    @Order(3)
    @DisplayName("状态②：固定图完整匹配 → 整体 no-op，绝不重置密码")
    void completeGraphIsNoOpAndNeverResetsPassword() {
        // 预改密码哈希为固定值：no-op 后必须原样保留（绝不重置）
        jdbc.update("UPDATE sys_user SET password = 'tampered-hash' WHERE username = 'admin'");
        Map<String, Long> before = snapshotRowCounts();

        initializer.initialize(1L, BOOTSTRAP_PASSWORD);

        assertThat(jdbc.queryForObject(
            "SELECT password FROM sys_user WHERE username = 'admin'", String.class))
            .isEqualTo("tampered-hash");
        assertThat(snapshotRowCounts()).isEqualTo(before);
    }

    @Test
    @Order(4)
    @DisplayName("状态②变体：授权属性漂移（离线维护产生的属性漂移）→ warn 放行不重种（2026-09-02 口径定案）")
    void grantAttributeDriftIsToleratedAndNotReseeded() {
        // 模拟授权页运营修改：DOMAIN:VIEW 类型级授权 canGrant=false → true（夹具取固定图单行类型；原夹具 OPERATION_LOG:VIEW 已随 T-ACCESS-164 退役）。
        // 旧实现（canGrant 参与完整匹配键）此处必抛「授权缺失或属性不匹配」fail-fast——本用例为其回归锁
        jdbc.update("UPDATE role_resource_permission SET can_grant = true, updated_at = now() "
                + "WHERE tenant_id = ? AND scope_all = true AND can_grant = false "
                + "AND abstract_role_id = (SELECT id FROM abstract_role WHERE tenant_id = ? AND external_id = ?) "
                + "AND resource_type = (SELECT type_value FROM type_definition WHERE tenant_id = ? "
                + "AND type_key = 'resource_type' AND type_code = 'DOMAIN')",
            TENANT, TENANT, BootstrapGraphDefinition.ADMIN_ROLE_EXTERNAL_ID, TENANT);

        initializer.initialize(1L, BOOTSTRAP_PASSWORD);

        // 放行且不重种：该身份行唯一、保持运营修改值（未被固定图覆盖回 false，也未补种新行）
        Integer totalCount = jdbc.queryForObject(
            "SELECT count(*) FROM role_resource_permission WHERE tenant_id = ? AND scope_all = true "
                + "AND delete_flag = 0 "
                + "AND abstract_role_id = (SELECT id FROM abstract_role WHERE tenant_id = ? AND external_id = ?) "
                + "AND resource_type = (SELECT type_value FROM type_definition WHERE tenant_id = ? "
                + "AND type_key = 'resource_type' AND type_code = 'DOMAIN')",
            Integer.class, TENANT, TENANT, BootstrapGraphDefinition.ADMIN_ROLE_EXTERNAL_ID, TENANT);
        assertThat(totalCount).isEqualTo(1);
        Integer falseCount = jdbc.queryForObject(
            "SELECT count(*) FROM role_resource_permission WHERE tenant_id = ? AND scope_all = true "
                + "AND can_grant = true AND delete_flag = 0 "
                + "AND abstract_role_id = (SELECT id FROM abstract_role WHERE tenant_id = ? AND external_id = ?) "
                + "AND resource_type = (SELECT type_value FROM type_definition WHERE tenant_id = ? "
                + "AND type_key = 'resource_type' AND type_code = 'DOMAIN')",
            Integer.class, TENANT, TENANT, BootstrapGraphDefinition.ADMIN_ROLE_EXTERNAL_ID, TENANT);
        assertThat(falseCount).isEqualTo(1);
    }

    @Test
    @Order(3)
    void shouldFailFast_whenOldDatabaseStillContainsApiSeedGrants() {
        Long id = jdbc.queryForObject("INSERT INTO role_resource_permission(tenant_id,abstract_role_id,"
            + "resource_type,operation_permission_id,scope_all,can_grant) SELECT ?,r.id,t.type_value,"
            + OperationFixtures.operationIdByTypeCodeSql(TENANT, "API", "ACCESS") + ",true,true "
            + "FROM abstract_role r JOIN type_definition t ON t.tenant_id=r.tenant_id "
            + "AND t.type_key='resource_type' AND t.type_code='API' AND t.delete_flag=0 "
            + "WHERE r.tenant_id=? AND r.external_id=? AND r.delete_flag=0 RETURNING role_resource_permission.id",
            Long.class, TENANT, TENANT, BootstrapGraphDefinition.ADMIN_ROLE_EXTERNAL_ID);
        try {
            assertThatThrownBy(() -> initializer.initialize(1L, BOOTSTRAP_PASSWORD))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("已退役的 API 授权");
        } finally {
            jdbc.update("DELETE FROM role_resource_permission WHERE id=?", id);
        }
    }

    @Test
    @Order(3)
    void shouldRejectUnmarkedLegacySeedsWithoutAutomaticallyChangingTheirSource() {
        jdbc.update("UPDATE role_resource_permission SET grant_source='MANUAL' WHERE tenant_id=? AND grant_source='BOOTSTRAP_SEED'", TENANT);
        try {
            assertThatThrownBy(() -> initializer.initialize(1L, BOOTSTRAP_PASSWORD))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("未标记 BOOTSTRAP_SEED").hasMessageContaining("先备份");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM role_resource_permission WHERE tenant_id=? AND grant_source='BOOTSTRAP_SEED'", Long.class, TENANT)).isZero();
        } finally {
            jdbc.update("UPDATE role_resource_permission SET grant_source='BOOTSTRAP_SEED' WHERE tenant_id=? AND abstract_role_id=(SELECT id FROM abstract_role WHERE tenant_id=? AND external_id=?) AND grant_source='MANUAL'",
                TENANT, TENANT, BootstrapGraphDefinition.ADMIN_ROLE_EXTERNAL_ID);
        }
    }

    @Test
    @Order(4)
    @DisplayName("GrantIdentity 含操作维度（T-ACCESS-172）：硬删多操作类型中的单个操作行（USER:DELETE）须 fail-fast，不被同类型其余操作掩盖")
    void hardDeletingSingleOperationGrantOfMultiOpTypeFailsFast() {
        Map<String, Object> deleted = jdbc.queryForMap(
            "DELETE FROM role_resource_permission WHERE tenant_id = ? "
                + "AND abstract_role_id = (SELECT id FROM abstract_role WHERE tenant_id = ? AND external_id = ?) "
                + "AND delete_flag = 0 AND scope_all = true AND grant_source = 'BOOTSTRAP_SEED' "
                + "AND resource_type = (SELECT type_value FROM type_definition WHERE tenant_id = ? "
                + "  AND type_key = 'resource_type' AND type_code = 'USER') "
                + "AND operation_permission_id = " + OperationFixtures.operationIdByTypeCodeSql(TENANT, "USER", "DELETE")
                + " RETURNING abstract_role_id, resource_type, operation_permission_id, scope_all, can_grant, grant_source",
            TENANT, TENANT, BootstrapGraphDefinition.ADMIN_ROLE_EXTERNAL_ID, TENANT);
        try {
            // 同类型 USER 仍有 VIEW/CREATE/UPDATE/ENABLE/RESET_PASSWORD 五行有效种子：
            // 旧 3 字段 GrantIdentity 会误当成属性漂移放行，补齐 operationPermissionId 后必报授权缺失
            assertThatThrownBy(() -> initializer.initialize(1L, BOOTSTRAP_PASSWORD))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("授权缺失");
        } finally {
            jdbc.update("INSERT INTO role_resource_permission("
                    + "tenant_id, abstract_role_id, resource_type, operation_permission_id, scope_all, can_grant, grant_source) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                TENANT, deleted.get("abstract_role_id"), deleted.get("resource_type"),
                deleted.get("operation_permission_id"), deleted.get("scope_all"),
                deleted.get("can_grant"), deleted.get("grant_source"));
        }
    }

    @Test
    @Order(4)
    @DisplayName("并存态分流（2026-10-06 bootstrap 校验方案 A 拍板）：墓碑+同键 MANUAL 孪生行 → WARN 放行不补回（旧实现拒启，本用例必红）")
    void tombstoneWithManualTwinWarnsAndPassesWithoutReseeding() {
        // 离线软删 DOMAIN:VIEW 种子行（墓碑）+ 授权页重授同身份 MANUAL 孪生行
        jdbc.update("UPDATE role_resource_permission SET delete_flag = id, deleted_at = now() WHERE tenant_id = ? "
                + "AND abstract_role_id = (SELECT id FROM abstract_role WHERE tenant_id = ? AND external_id = ?) "
                + "AND delete_flag = 0 AND scope_all = true "
                + "AND resource_type = (SELECT type_value FROM type_definition "
                + "WHERE tenant_id = 1 AND type_key = 'resource_type' AND type_code = 'DOMAIN')",
            TENANT, TENANT, BootstrapGraphDefinition.ADMIN_ROLE_EXTERNAL_ID);
        Long twinId = jdbc.queryForObject("INSERT INTO role_resource_permission("
                + "tenant_id, abstract_role_id, resource_type, operation_permission_id, scope_all, can_grant, grant_source) "
                + "SELECT ?, r.id, t.type_value, " + OperationFixtures.operationIdByTypeCodeSql(TENANT, "DOMAIN", "VIEW")
                + ", true, false, 'MANUAL' "
                + "FROM abstract_role r JOIN type_definition t ON t.tenant_id = r.tenant_id "
                + "AND t.type_key = 'resource_type' AND t.type_code = 'DOMAIN' AND t.delete_flag = 0 "
                + "WHERE r.tenant_id = ? AND r.external_id = ? AND r.delete_flag = 0 "
                + "RETURNING role_resource_permission.id",
            Long.class, TENANT, TENANT, BootstrapGraphDefinition.ADMIN_ROLE_EXTERNAL_ID);
        try {
            org.assertj.core.api.Assertions.assertThatCode(() -> initializer.initialize(1L, BOOTSTRAP_PASSWORD))
                .as("并存态（墓碑+孪生）应 WARN 放行，不再拒启").doesNotThrowAnyException();
            // 放行不补回：该身份不得出现新的 BOOTSTRAP_SEED 行，孪生行保持 MANUAL
            assertThat(jdbc.queryForObject("SELECT count(*) FROM role_resource_permission WHERE tenant_id = ? "
                    + "AND abstract_role_id = (SELECT id FROM abstract_role WHERE tenant_id = ? AND external_id = ?) "
                    + "AND delete_flag = 0 AND scope_all = true AND grant_source = 'BOOTSTRAP_SEED' "
                    + "AND resource_type = (SELECT type_value FROM type_definition "
                    + "WHERE tenant_id = 1 AND type_key = 'resource_type' AND type_code = 'DOMAIN')",
                Long.class, TENANT, TENANT, BootstrapGraphDefinition.ADMIN_ROLE_EXTERNAL_ID))
                .as("不补回种子行").isZero();
            assertThat(jdbc.queryForObject(
                "SELECT grant_source FROM role_resource_permission WHERE id = ?", String.class, twinId))
                .isEqualTo("MANUAL");
        } finally {
            jdbc.update("DELETE FROM role_resource_permission WHERE id = ?", twinId);
            jdbc.update("UPDATE role_resource_permission SET delete_flag = 0, deleted_at = NULL WHERE tenant_id = ? "
                    + "AND abstract_role_id = (SELECT id FROM abstract_role WHERE tenant_id = ? AND external_id = ?) "
                    + "AND delete_flag = id AND scope_all = true AND grant_source = 'BOOTSTRAP_SEED' "
                    + "AND resource_type = (SELECT type_value FROM type_definition "
                    + "WHERE tenant_id = 1 AND type_key = 'resource_type' AND type_code = 'DOMAIN')",
                TENANT, TENANT, BootstrapGraphDefinition.ADMIN_ROLE_EXTERNAL_ID);
        }
    }

    @Test
    @Order(5)
    @DisplayName("状态③例外（T-ACCESS-029 三分）：缺行 + 同身份键软删墓碑 → WARN 列明授权键放行不补回（旧实现 fail-fast，本用例为其回归锁）")
    void missingGrantWithSoftDeletedTombstoneWarnsAndPasses() {
        // 模拟离线整行撤销固定图授权，软删形态与 softDeleteBatch 一致（delete_flag=id + deleted_at）：
        // ① DOMAIN:VIEW 类型级 scopeAll——身份键 resource_entity_id=NULL（复评审补的 NULL
        //    语义回归锚：SQL = NULL 恒不命中，墓碑匹配若下推 SQL 等值条件本用例必红）；
        // ② POST:/api/access/user/create 的 API 实例 ACCESS——身份键带 resource_entity_id
        jdbc.update("UPDATE role_resource_permission SET delete_flag = id, deleted_at = now() WHERE tenant_id = ? "
                + "AND abstract_role_id = (SELECT id FROM abstract_role WHERE tenant_id = ? AND external_id = ?) "
                + "AND delete_flag = 0 "
                + "AND ("
                + "  (scope_all = true AND resource_type = (SELECT type_value FROM type_definition "
                + "    WHERE tenant_id = 1 AND type_key = 'resource_type' AND type_code = 'DOMAIN')) "
                + "  OR (scope_all = false AND resource_entity_id = (SELECT re.id FROM resource_entity re "
                + "    WHERE re.tenant_id = ? AND re.code = 'POST:/api/access/user/create' "
                + "    AND re.resource_type = (SELECT type_value FROM type_definition "
                + "    WHERE tenant_id = 1 AND type_key = 'resource_type' AND type_code = 'API')))"
                + ")",
            TENANT, TENANT, BootstrapGraphDefinition.ADMIN_ROLE_EXTERNAL_ID, TENANT);

        // 期望告警键：与 initializer grantIdentityDesc 同构（type#op=操作ID@范围[实体id]），从墓碑行取实际值
        Map<String, Object> scopeAllTombstone = jdbc.queryForMap(
            "SELECT resource_type, operation_permission_id FROM role_resource_permission WHERE tenant_id = ? "
                + "AND abstract_role_id = (SELECT id FROM abstract_role WHERE tenant_id = ? AND external_id = ?) "
                + "AND scope_all = true AND delete_flag != 0",
            TENANT, TENANT, BootstrapGraphDefinition.ADMIN_ROLE_EXTERNAL_ID);
        String scopeAllKey = scopeAllTombstone.get("resource_type") + "#op="
            + scopeAllTombstone.get("operation_permission_id") + "@ALL";
        LoggerContext logCtx = (LoggerContext) LogManager.getContext(false);
        CapturingAppender appender = new CapturingAppender();
        appender.start();
        org.apache.logging.log4j.core.Logger bootstrapLogger =
            logCtx.getLogger(AccessBootstrapInitializer.class.getName());
        bootstrapLogger.addAppender(appender);
        try {
            // 旧实现（缺行一律 fail-fast）在 doesNotThrowAnyException 处失败——回归锁方向
            assertThatCode(() -> initializer.initialize(1L, BOOTSTRAP_PASSWORD))
                .doesNotThrowAnyException();

            // WARN 内容列明具体授权键（scopeAll NULL 身份键）
            assertThat(appender.warnMessages()).anySatisfy(message ->
                assertThat(message).contains("软删墓碑").contains(scopeAllKey));
        } finally {
            bootstrapLogger.removeAppender(appender);
            appender.stop();
        }

        // 放行且不补回：被撤销授权的有效行数仍为 0（未被重种覆盖管理端撤销）
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM role_resource_permission WHERE tenant_id = ? "
                + "AND abstract_role_id = (SELECT id FROM abstract_role WHERE tenant_id = ? AND external_id = ?) "
                + "AND delete_flag = 0 AND scope_all = true "
                + "AND resource_type = (SELECT type_value FROM type_definition WHERE tenant_id = 1 "
                + "AND type_key = 'resource_type' AND type_code = 'DOMAIN')",
            Long.class, TENANT, TENANT, BootstrapGraphDefinition.ADMIN_ROLE_EXTERNAL_ID)).isZero();
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM role_resource_permission WHERE tenant_id = ? "
                + "AND abstract_role_id = (SELECT id FROM abstract_role WHERE tenant_id = ? AND external_id = ?) "
                + "AND delete_flag = 0 AND scope_all = false "
                + "AND resource_entity_id = (SELECT re.id FROM resource_entity re WHERE re.tenant_id = ? "
                + "AND re.code = 'POST:/api/access/user/create' "
                + "AND re.resource_type = (SELECT type_value FROM type_definition WHERE tenant_id = 1 "
                + "AND type_key = 'resource_type' AND type_code = 'API'))",
            Long.class, TENANT, TENANT, BootstrapGraphDefinition.ADMIN_ROLE_EXTERNAL_ID, TENANT)).isZero();
    }

    @Test
    @Order(6)
    @DisplayName("状态③：绑定缺失 → fail-fast 并报告关联缺失")
    void missingBindingFailsFast() {
        jdbc.update("UPDATE user_role SET delete_flag = id, deleted_at = now() WHERE tenant_id = ? "
                + "AND target_type = 'ROLE' "
                + "AND target_id = (SELECT id FROM abstract_role WHERE tenant_id = ? AND external_id = ?)",
            TENANT, TENANT, BootstrapGraphDefinition.ADMIN_ROLE_EXTERNAL_ID);

        assertThatThrownBy(() -> initializer.initialize(1L, BOOTSTRAP_PASSWORD))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("缺少启用且永久有效的保底管理员成员");
    }

    @Test
    @Order(7)
    @DisplayName("状态③：缺行且无任何历史（硬删/残缺）→ fail-fast 报告授权缺失（墓碑三分的拒启分支）")
    void missingGrantWithoutHistoryFailsFast() {
        // 硬删（DELETE 而非软删）：无墓碑可查，三分判定维持 fail-fast；软删缺行走 Order(5) WARN 放行
        jdbc.update("DELETE FROM role_resource_permission WHERE tenant_id = ? "
                + "AND abstract_role_id = (SELECT id FROM abstract_role WHERE tenant_id = ? AND external_id = ?) "
                + "AND delete_flag = 0 AND scope_all = true",
            TENANT, TENANT, BootstrapGraphDefinition.ADMIN_ROLE_EXTERNAL_ID);

        assertThatThrownBy(() -> initializer.initialize(1L, BOOTSTRAP_PASSWORD))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("授权缺失");
    }

    @Test
    @Order(8)
    @DisplayName("状态③：映射 serviceCode 不匹配（其他服务的同路径映射不能冒充）→ fail-fast 报映射缺失")
    void wrongServiceCodeMappingFailsFast() {
        jdbc.update("UPDATE resource_api_mapping SET service_code = 'example-service' WHERE tenant_id = ? "
            + "AND service_code = 'access-service'", TENANT);

        assertThatThrownBy(() -> initializer.initialize(1L, BOOTSTRAP_PASSWORD))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("API 映射缺失或未启用");
    }

    @Test
    @Order(9)
    @DisplayName("状态③：管理角色 ROLE 资源投影缺失 → fail-fast 报投影缺失")
    void missingRoleProjectionFailsFast() {
        jdbc.update("UPDATE resource_entity SET delete_flag = id, deleted_at = now() WHERE tenant_id = ? "
                + "AND resource_type = (SELECT type_value FROM type_definition WHERE tenant_id = 1 AND type_key = 'resource_type' AND type_code = 'ROLE') "
                + "AND code = (SELECT id::text FROM abstract_role WHERE tenant_id = ? AND external_id = ?)",
            TENANT, TENANT, BootstrapGraphDefinition.ADMIN_ROLE_EXTERNAL_ID);

        assertThatThrownBy(() -> initializer.initialize(1L, BOOTSTRAP_PASSWORD))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("resource_entity(ROLE) 投影缺失");
    }

    @Test
    @Order(10)
    @DisplayName("状态③：admin 主体被禁用（引擎有效角色置空）→ fail-fast 报主体禁用")
    void disabledAdminSubjectFailsFast() {
        jdbc.update("UPDATE abstract_user SET enabled = false WHERE tenant_id = ? "
                + "AND id = (SELECT id FROM sys_user WHERE tenant_id = ? AND username = ?)",
            TENANT, TENANT, BootstrapGraphDefinition.ADMIN_USERNAME);

        assertThatThrownBy(() -> initializer.initialize(1L, BOOTSTRAP_PASSWORD))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("已禁用");
    }

    @Test
    @Order(11)
    @DisplayName("状态③：admin 主体身份漂移（user_type / external_id 背离固定图身份键）→ fail-fast")
    void subjectIdentityDriftFailsFast() {
        jdbc.update("UPDATE abstract_user SET user_type = user_type + 1 WHERE tenant_id = ? "
                + "AND id = (SELECT id FROM sys_user WHERE tenant_id = ? AND username = ?)",
            TENANT, TENANT, BootstrapGraphDefinition.ADMIN_USERNAME);
        assertThatThrownBy(() -> initializer.initialize(1L, BOOTSTRAP_PASSWORD))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("abstract_user.user_type");

        // 还原 user_type、漂移 external_id：两条身份键独立报告
        jdbc.update("UPDATE abstract_user SET user_type = user_type - 1, external_id = 'drifted' "
                + "WHERE tenant_id = ? AND id = (SELECT id FROM sys_user WHERE tenant_id = ? AND username = ?)",
            TENANT, TENANT, BootstrapGraphDefinition.ADMIN_USERNAME);
        assertThatThrownBy(() -> initializer.initialize(1L, BOOTSTRAP_PASSWORD))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("abstract_user.external_id");
    }

    @Test
    @Order(12)
    @DisplayName("状态③：API / SERVICE 资源停用（status=0）→ fail-fast 报资源停用")
    void disabledApiOrServiceResourceFailsFast() {
        jdbc.update("UPDATE resource_entity SET status = 0 WHERE tenant_id = ? "
                + "AND resource_type = (SELECT type_value FROM type_definition WHERE tenant_id = 1 AND type_key = 'resource_type' AND type_code = 'API') "
                + "AND code = 'POST:/api/access/user/create'",
            TENANT);
        assertThatThrownBy(() -> initializer.initialize(1L, BOOTSTRAP_PASSWORD))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("API 登记资源已停用");

        jdbc.update("UPDATE resource_entity SET status = 0 WHERE tenant_id = ? "
                + "AND resource_type = (SELECT type_value FROM type_definition WHERE tenant_id = 1 AND type_key = 'resource_type' AND type_code = 'SERVICE') "
                + "AND code = 'access-service'",
            TENANT);
        assertThatThrownBy(() -> initializer.initialize(1L, BOOTSTRAP_PASSWORD))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("SERVICE 资源 'access-service' 已停用");
    }

    @Test
    @Order(13)
    @DisplayName("状态③：固定业务键被其他角色类型占用 → fail-fast 报告占用")
    void occupiedBusinessKeyFailsFast() {
        jdbc.update("UPDATE abstract_role SET role_type = 1 WHERE tenant_id = ? AND external_id = ?",
            TENANT, BootstrapGraphDefinition.ADMIN_ROLE_EXTERNAL_ID);

        assertThatThrownBy(() -> initializer.initialize(1L, BOOTSTRAP_PASSWORD))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("被其他角色类型占用");
    }

    @Test
    @Order(14)
    @DisplayName("状态③：仅 SERVICE 资源残留（其余固定图清空）→ 报\"固定图部分存在\"而非撞唯一约束")
    void partialGraphReportsConflictInsteadOfConstraintViolation() {
        Long adminSubjectId = jdbc.queryForObject(
            "SELECT id FROM sys_user WHERE tenant_id = ? AND username = ?",
            Long.class, TENANT, BootstrapGraphDefinition.ADMIN_USERNAME);

        // 软删固定图全部对象，仅保留 SERVICE 资源
        jdbc.update("UPDATE role_resource_permission SET delete_flag = id, deleted_at = now() WHERE tenant_id = ? "
            + "AND abstract_role_id = (SELECT id FROM abstract_role WHERE tenant_id = ? AND external_id = ?)",
            TENANT, TENANT, BootstrapGraphDefinition.ADMIN_ROLE_EXTERNAL_ID);
        jdbc.update("UPDATE resource_api_mapping SET delete_flag = id, deleted_at = now() WHERE tenant_id = ?", TENANT);
        jdbc.update("UPDATE resource_entity SET delete_flag = id, deleted_at = now() WHERE tenant_id = ? "
                + "AND resource_type = (SELECT type_value FROM type_definition WHERE tenant_id = 1 AND type_key = 'resource_type' AND type_code = 'API')",
            TENANT);
        jdbc.update("UPDATE resource_entity SET delete_flag = id, deleted_at = now() WHERE tenant_id = ? "
                + "AND resource_type = (SELECT type_value FROM type_definition WHERE tenant_id = 1 AND type_key = 'resource_type' AND type_code = 'USER') "
                + "AND code = ?",
            TENANT, String.valueOf(adminSubjectId));
        jdbc.update("UPDATE abstract_role SET delete_flag = id, deleted_at = now() WHERE tenant_id = ? AND external_id = ?",
            TENANT, BootstrapGraphDefinition.ADMIN_ROLE_EXTERNAL_ID);
        jdbc.update("UPDATE abstract_user SET delete_flag = id, deleted_at = now() WHERE tenant_id = ? AND id = ?",
            TENANT, adminSubjectId);
        jdbc.update("UPDATE sys_user SET delete_flag = id, deleted_at = now() WHERE tenant_id = ? AND username = ?",
            TENANT, BootstrapGraphDefinition.ADMIN_USERNAME);

        assertThatThrownBy(() -> initializer.initialize(1L, BOOTSTRAP_PASSWORD))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("固定图部分存在")
            .hasMessageContaining("SERVICE资源=true");
    }

    @Test
    @Order(15)
    @DisplayName("类型种子缺失 → 显式 fail-fast 指向 Flyway 迁移与租户基线")
    void missingTypeSeedFailsFastWithDdlHint() {
        jdbc.update("DELETE FROM type_definition WHERE tenant_id = 1 AND type_key = 'resource_type' "
            + "AND type_code = 'API'");

        assertThatThrownBy(() -> initializer.initialize(1L, BOOTSTRAP_PASSWORD))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("type_definition 种子缺失")
            .hasMessageContaining("Flyway 迁移已完整执行")
            .hasMessageContaining("V1__init_schema.sql")
            .hasMessageContaining("租户基线已初始化");
    }

    /** 固定图相关表的行数快照（no-op 前后对比；user_role 已在 Order(4) 破坏，快照自洽即可）。 */
    private Map<String, Long> snapshotRowCounts() {
        Map<String, Long> counts = new java.util.HashMap<>();
        counts.put("service_config", jdbc.queryForObject(
            "SELECT count(*) FROM service_config WHERE tenant_id = ? AND delete_flag = 0", Long.class, TENANT));
        counts.put("sys_user", jdbc.queryForObject(
            "SELECT count(*) FROM sys_user WHERE tenant_id = ? AND delete_flag = 0", Long.class, TENANT));
        counts.put("abstract_user", jdbc.queryForObject(
            "SELECT count(*) FROM abstract_user WHERE tenant_id = ? AND delete_flag = 0", Long.class, TENANT));
        counts.put("abstract_role", jdbc.queryForObject(
            "SELECT count(*) FROM abstract_role WHERE tenant_id = ? AND delete_flag = 0", Long.class, TENANT));
        counts.put("user_role", jdbc.queryForObject(
            "SELECT count(*) FROM user_role WHERE tenant_id = ? AND delete_flag = 0", Long.class, TENANT));
        counts.put("resource_entity", jdbc.queryForObject(
            "SELECT count(*) FROM resource_entity WHERE tenant_id = ? AND delete_flag = 0", Long.class, TENANT));
        counts.put("resource_api_mapping", jdbc.queryForObject(
            "SELECT count(*) FROM resource_api_mapping WHERE tenant_id = ? AND delete_flag = 0", Long.class, TENANT));
        counts.put("role_resource_permission", jdbc.queryForObject(
            "SELECT count(*) FROM role_resource_permission WHERE tenant_id = ? AND delete_flag = 0", Long.class, TENANT));
        counts.put("sys_menu", jdbc.queryForObject(
            "SELECT count(*) FROM sys_menu WHERE tenant_id = ? AND delete_flag = 0", Long.class, TENANT));
        counts.put("sys_org", jdbc.queryForObject(
            "SELECT count(*) FROM sys_org WHERE tenant_id = ? AND delete_flag = 0", Long.class, TENANT));
        counts.put("sys_org_tree_config", jdbc.queryForObject(
            "SELECT count(*) FROM sys_org_tree_config WHERE tenant_id = ? AND delete_flag = 0", Long.class, TENANT));
        counts.put("sys_user_org", jdbc.queryForObject(
            "SELECT count(*) FROM sys_user_org WHERE tenant_id = ? AND delete_flag = 0", Long.class, TENANT));
        return counts;
    }

    /** 最小 WARN 捕获 appender：log4j-core 主 jar 无 ListAppender（在 test-jar），测试内自实现（append 在记录线程同步调用，无需并发容器）。 */
    private static final class CapturingAppender extends AbstractAppender {
        private final List<String> warnMessages = new java.util.ArrayList<>();

        CapturingAppender() {
            super("tombstone-warn-capture", null, null, true, Property.EMPTY_ARRAY);
        }

        List<String> warnMessages() {
            return warnMessages;
        }

        @Override
        public void append(LogEvent event) {
            if (event.getLevel() == Level.WARN) {
                warnMessages.add(event.getMessage().getFormattedMessage());
            }
        }
    }
}
