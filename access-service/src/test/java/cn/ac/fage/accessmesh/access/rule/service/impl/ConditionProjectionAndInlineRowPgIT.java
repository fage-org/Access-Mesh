package cn.ac.fage.accessmesh.access.rule.service.impl;

import cn.ac.fage.accessmesh.access.support.OperationFixtures;
import cn.ac.fage.accessmesh.access.infrastructure.AccessRequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.RequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.TenantContextHolder;
import cn.ac.fage.accessmesh.access.it.ItInfra;
import cn.ac.fage.accessmesh.access.grant.dto.req.ApplyGrantPlanReq;
import cn.ac.fage.accessmesh.access.rule.dto.req.ConditionCreateReq;
import cn.ac.fage.accessmesh.access.rule.dto.req.ConditionUpdateReq;
import cn.ac.fage.accessmesh.access.rule.dto.resp.ConditionResp;
import cn.ac.fage.accessmesh.access.rule.service.ConditionAppService;
import cn.ac.fage.accessmesh.access.grant.service.PermissionGrantAppService;
import cn.ac.fage.accessmesh.access.projection.LocalProjectionDomainService;
import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.ac.fage.accessmesh.perm.common.enums.ScopeMode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;

/**
 * T-ACCESS-175 验收（承接 T-PERM-048 投影与引用守卫）：公共条件模板投影 + 授权行内联条件
 * （真实 PostgreSQL + Redis，Testcontainers）。覆盖：
 * <ol>
 *   <li>bootstrap 自愈补种：存量公共条件幂等补投影（code=条件 code）；野行（CONDITION 类型下无对应
 *       条件的手工资源行）不自动清理；</li>
 *   <li>写路径投影生灭：create 落规范化 CEL 表达式（可下发属性由服务端静态分析得出）并落投影
 *       status 镜像 enabled；update 改表达式重算可下发属性、翻转镜像；remove（条件行+投影行同事务软删）；
 *       投影失败整体回滚；</li>
 *   <li>实例门禁：scope_all 存量授权零破坏放行；实例级 CONDITION:UPDATE@code 命中/拒绝；零授权拒绝；</li>
 *   <li>删除引用守卫（20059）：condition_id 挂靠引用 / 投影行下实例授权两类任一命中整批拒绝，零引用放行；</li>
 *   <li>内联条件随授权行：apply-grant-plan 把规范化表达式/哈希/可下发位写进授权行，不落 permission_condition、
 *       不建投影行；改表达式/换公共条件/清条件/删授权行都只动授权行；无效表达式整批回滚零残留。</li>
 * </ol>
 * 装配策略对齐 {@code TypeDefinitionProjectionPgIT}（T-PERM-051）：事实/授权行经 jdbc 直插；
 * Docker 不可用时由 Testcontainers 自动跳过。
 */
@Tag("testcontainers")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
@TestPropertySource(properties = {
    "spring.config.import=optional:classpath:/test-nacos-dummy.yml",
    "spring.cloud.nacos.config.enabled=false",
    "spring.cloud.nacos.config.import-check.enabled=false",
    "spring.cloud.nacos.discovery.enabled=false",
    "accessmesh.sync.scheduler.enabled=false", "access.tenant.gate-repair.enabled=false",
    "mybatis-flex.configuration.map-underscore-to-camel-case=true",
    "logging.level.cn.ac.fage.accessmesh=WARN",
})
class ConditionProjectionAndInlineRowPgIT {

    private static final Long TENANT = 1L;

    /** resource_type 种子：CONDITION=13（操作 CRUD 预置）；ROLE=5（扩展操作 MANAGE） */
    private static final int RESOURCE_TYPE_CONDITION = 13;
    private static final int RESOURCE_TYPE_ROLE = 5;

    private static final String IP_WHITELIST_RAW = "cidrMatch( request.ip , ['10.0.0.0/8'] )";
    private static final String IP_WHITELIST = "cidrMatch(request.ip, [\"10.0.0.0/8\"])";

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        ItInfra.register(registry, ConditionProjectionAndInlineRowPgIT.class);
    }

    @Autowired
    private ConditionAppService conditionAppService;
    @Autowired
    private PermissionGrantAppService permissionGrantAppService;
    @Autowired
    private LocalProjectionDomainService localProjectionDomainService;
    @Autowired
    private JdbcTemplate jdbc;

    /** 投影层 spy：回滚用例仅指定方法注入故障，其余真实（成功场景全链路落库）。 */
    @MockitoSpyBean
    private LocalProjectionDomainService localProjectionSpy;

    @org.springframework.beans.factory.annotation.Autowired
    private cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService grantVersionTypeResolution;

    @org.springframework.beans.factory.annotation.Autowired
    private cn.ac.fage.accessmesh.access.grant.service.domain.RoleGrantVersionDomainService roleGrantVersionDomainService;

    @AfterEach
    void tearDown() {
        AccessRequestContext.clear();
        TenantContextHolder.clear();
    }

    @Test
    @DisplayName("bootstrap 自愈补种：存量公共条件幂等补投影（code=条件 code）；野行不清理")
    void backfillShouldSeedTemplatesAndSkipWildRows() {
        // 造存量：一个缺投影的公共条件（jdbc 直插，模拟库先于特性存在）+ 一个野资源行
        jdbc.update("INSERT INTO permission_condition (tenant_id, code, name, expression, enabled, gateway_evaluable) "
            + "VALUES (?, 't175-backfill-m', '存量公共条件', ?, true, true)", TENANT, IP_WHITELIST);
        jdbc.update("INSERT INTO resource_entity (tenant_id, resource_type, code, code_type, name, status, owner_service_code, maintain_source) "
            + "VALUES (?, 13, 't175-wild-orphan', 'default', '野行', 1, 'access-service', 'MANUAL')", TENANT);

        int inserted = localProjectionDomainService.backfillConditionProjections(TENANT);

        // 至少补了本用例的存量条件（其余为库中其他缺投影行，断言聚焦本例）
        assertThat(inserted).isPositive();
        assertThat(countConditionProjection("t175-backfill-m")).isEqualTo(1);
        // 野行不自动清理（软删行可能是有效授权目标，runbook FAQ 兜底）
        assertThat(countConditionProjection("t175-wild-orphan")).isEqualTo(1);
        // 幂等重跑：已齐备
        assertThat(localProjectionDomainService.backfillConditionProjections(TENANT)).isZero();
    }

    @Test
    @DisplayName("写路径投影生灭：create 落规范化表达式与投影；update 改表达式重算可下发属性/翻转镜像；remove 同事务软删；投影失败整体回滚")
    void writePathShouldProjectCreateUpdateRemoveAtomically() {
        Long creator = insertSubject("t175-op-proj", "投影操作者");
        Long creatorRole = insertBasicRole("t175-role-proj", "投影角色");
        insertUserRole(creator, creatorRole);
        insertScopeAllRolePerm(creatorRole, RESOURCE_TYPE_CONDITION, "CREATE"); // CONDITION:CREATE 类型级
        insertScopeAllRolePerm(creatorRole, RESOURCE_TYPE_CONDITION, "UPDATE");
        insertScopeAllRolePerm(creatorRole, RESOURCE_TYPE_CONDITION, "DELETE"); // DELETE（remove 用）
        bindOperator(creator);

        // 请求没有可下发属性字段：由服务端按表达式引用的变量静态分析得出
        ConditionResp created = conditionAppService.createCondition(TENANT,
            new ConditionCreateReq("t175-cond-a", "条件A", IP_WHITELIST_RAW, true, null), creator);
        assertThat(created.expression()).isEqualTo(IP_WHITELIST);
        assertThat(created.gatewayEvaluable()).isTrue();
        Map<String, Object> projection = conditionProjectionRow("t175-cond-a");
        assertThat(((Number) projection.get("resource_type")).intValue()).isEqualTo(RESOURCE_TYPE_CONDITION);
        assertThat(projection.get("name")).isEqualTo("条件A");
        assertThat(projection.get("status")).isEqualTo(1);
        assertThat(projection.get("owner_service_code")).isEqualTo("access-service");

        // 改成引用 subject 的表达式：可下发属性随之变为 false
        conditionAppService.updateCondition(TENANT,
            new ConditionUpdateReq("t175-cond-a", null, "subject.typeCode == 'VIP'", null, null, null), creator);
        assertThat(jdbc.queryForMap("SELECT expression, gateway_evaluable FROM permission_condition "
            + "WHERE tenant_id = ? AND code = 't175-cond-a' AND delete_flag = 0", TENANT))
            .containsEntry("expression", "subject.typeCode == \"VIP\"")
            .containsEntry("gateway_evaluable", Boolean.FALSE);

        // enabled 翻转 → 投影 status 镜像（停用条件自动隐出授权资源树）
        conditionAppService.updateCondition(TENANT,
            new ConditionUpdateReq("t175-cond-a", null, null, false, null, null), creator);
        assertThat(conditionProjectionRow("t175-cond-a").get("status")).isEqualTo(0);
        conditionAppService.updateCondition(TENANT,
            new ConditionUpdateReq("t175-cond-a", null, null, true, null, null), creator);
        assertThat(conditionProjectionRow("t175-cond-a").get("status")).isEqualTo(1);

        // 无效表达式：20031 拒绝，表达式与投影都不变
        assertThatThrownBy(() -> conditionAppService.updateCondition(TENANT,
            new ConditionUpdateReq("t175-cond-a", null, "request.hour ==", null, null, null), creator))
            .isInstanceOf(BizException.class)
            .satisfies(error -> assertThat(((BizException) error).getErrorCode()).isEqualTo(20031));
        assertThat(conditionProjectionRow("t175-cond-a").get("status")).isEqualTo(1);

        // 零引用删除：条件行 + 投影行同事务软删
        conditionAppService.deleteConditionsByCodes(TENANT, List.of("t175-cond-a"), creator);
        assertThat(countValidRows("permission_condition", "code = 't175-cond-a'")).isZero();
        assertThat(countConditionProjection("t175-cond-a")).isZero();

        // 投影写入失败：条件行同事务回滚（强事务投影 fail-closed）
        doThrow(new RuntimeException("projection boom"))
            .when(localProjectionSpy).upsertConditionResource(anyLong(), anyString(), anyString(), anyBoolean());
        assertThatThrownBy(() -> conditionAppService.createCondition(TENANT,
            new ConditionCreateReq("t175-cond-rb", "回滚条件", IP_WHITELIST_RAW, true, null), creator))
            .hasMessageContaining("projection boom");
        assertThat(countValidRows("permission_condition", "code = 't175-cond-rb'")).isZero();
    }

    @Test
    @DisplayName("实例门禁：scope_all 存量授权零破坏；实例级@code 命中放行/未命中拒绝；零授权拒绝")
    void instanceLevelGatesShouldWorkOnProjectionResolution() {
        // 管理员A：CONDITION:UPDATE scope_all（存量形态）——天然覆盖全部实例（零破坏）
        Long admin = insertSubject("t175-op-scope", "scope管理员");
        Long adminRole = insertBasicRole("t175-role-scope", "scope角色");
        insertUserRole(admin, adminRole);
        insertScopeAllRolePerm(adminRole, RESOURCE_TYPE_CONDITION, "UPDATE");
        insertScopeAllRolePerm(adminRole, RESOURCE_TYPE_CONDITION, "CREATE"); // CREATE（建条件用）
        bindOperator(admin);
        conditionAppService.createCondition(TENANT,
            new ConditionCreateReq("t175-gate-a", "门禁A", IP_WHITELIST_RAW, true, null), admin);
        conditionAppService.createCondition(TENANT,
            new ConditionCreateReq("t175-gate-b", "门禁B", IP_WHITELIST_RAW, true, null), admin);

        conditionAppService.updateCondition(TENANT,
            new ConditionUpdateReq("t175-gate-a", "scope改名", null, null, null, null), admin);
        assertThat(conditionProjectionRow("t175-gate-a").get("name")).isEqualTo("scope改名");

        // 管理员B：仅实例级 CONDITION:UPDATE@t175-gate-a
        Long scoped = insertSubject("t175-op-inst", "实例管理员");
        Long scopedRole = insertBasicRole("t175-role-inst", "实例角色");
        insertUserRole(scoped, scopedRole);
        long gateAProjectionId = conditionProjectionId("t175-gate-a");
        insertInstanceRolePerm(scopedRole, RESOURCE_TYPE_CONDITION, "UPDATE", gateAProjectionId);
        bindOperator(scoped);
        conditionAppService.updateCondition(TENANT,
            new ConditionUpdateReq("t175-gate-a", "实例改名", null, null, null, null), scoped);
        assertThat(conditionProjectionRow("t175-gate-a").get("name")).isEqualTo("实例改名");
        // 未授权实例拒绝（投影解析 fail-closed）
        assertThatThrownBy(() -> conditionAppService.updateCondition(TENANT,
            new ConditionUpdateReq("t175-gate-b", "越权改名", null, null, null, null), scoped))
            .isInstanceOf(SecurityException.class);

        // 零授权账号：全拒 fail-closed
        Long bare = insertSubject("t175-op-bare", "零授权用户");
        bindOperator(bare);
        assertThatThrownBy(() -> conditionAppService.updateCondition(TENANT,
            new ConditionUpdateReq("t175-gate-a", "裸改", null, null, null, null), bare))
            .isInstanceOf(SecurityException.class);
    }

    @Test
    @DisplayName("删除引用守卫（20059）：挂靠引用/投影行下实例授权任一命中整批拒绝；零引用放行")
    void removeShouldRejectWhenReferencedByGrants() {
        Long manager = insertSubject("t175-op-del", "删除操作者");
        Long managerRole = insertBasicRole("t175-role-del", "删除角色");
        insertUserRole(manager, managerRole);
        insertScopeAllRolePerm(managerRole, RESOURCE_TYPE_CONDITION, "DELETE"); // CONDITION:DELETE 类型级
        insertScopeAllRolePerm(managerRole, RESOURCE_TYPE_CONDITION, "CREATE"); // CREATE（建条件用）
        bindOperator(manager);
        conditionAppService.createCondition(TENANT,
            new ConditionCreateReq("t175-guard-1", "守卫一", IP_WHITELIST_RAW, true, null), manager);
        conditionAppService.createCondition(TENANT,
            new ConditionCreateReq("t175-guard-2", "守卫二", IP_WHITELIST_RAW, true, null), manager);
        Long guard1Id = conditionId("t175-guard-1");
        Long guard2ProjectionId = conditionProjectionId("t175-guard-2");

        // 守卫①：condition_id 挂靠引用（挂该条件的授权行评估 fail-close——静默删除=授权静默失效）
        Long holderRole = insertBasicRole("t175-role-holder", "挂靠角色");
        jdbc.update("INSERT INTO role_resource_permission "
            + "(tenant_id, abstract_role_id, resource_entity_id, operation_permission_id, resource_type, scope_all, grant_source, condition_id) "
            + "VALUES (?, ?, NULL, ?, ?, true, 'MANUAL', ?)", TENANT, holderRole,
                operationId(RESOURCE_TYPE_CONDITION, "VIEW"),
            RESOURCE_TYPE_CONDITION, guard1Id);
        assertThatThrownBy(() -> conditionAppService.deleteConditionsByCodes(TENANT, List.of("t175-guard-1"), manager))
            .isInstanceOf(BizException.class)
            .hasMessageContaining("t175-guard-1");
        assertThat(countValidRows("permission_condition", "code = 't175-guard-1'")).isEqualTo(1);

        // 守卫②：投影行下实例授权引用（CONDITION:VIEW@guard-2 实例级授权行悬空防护）
        Long instanceViewerRole = insertBasicRole("t175-role-instview", "实例查看角色");
        insertInstanceRolePerm(instanceViewerRole, RESOURCE_TYPE_CONDITION, "VIEW", guard2ProjectionId);
        assertThatThrownBy(() -> conditionAppService.deleteConditionsByCodes(TENANT, List.of("t175-guard-2"), manager))
            .isInstanceOf(BizException.class)
            .hasMessageContaining("t175-guard-2");
        assertThat(countValidRows("permission_condition", "code = 't175-guard-2'")).isEqualTo(1);

        // 零引用：放行（条件行 + 投影行同删）——清走挂靠引用后删 guard-1
        jdbc.update("UPDATE role_resource_permission SET delete_flag = id WHERE tenant_id = ? "
            + "AND condition_id = ?", TENANT, guard1Id);
        conditionAppService.deleteConditionsByCodes(TENANT, List.of("t175-guard-1"), manager);
        assertThat(countValidRows("permission_condition", "code = 't175-guard-1'")).isZero();
        assertThat(countConditionProjection("t175-guard-1")).isZero();
    }

    @Test
    @DisplayName("内联条件随授权行：plan 写入规范化表达式/哈希/可下发位，不落条件表不建投影；改/换/清/删只动授权行；无效表达式零残留")
    void inlineConditionShouldLiveOnGrantRowAtomically() {
        GrantContext ctx = prepareGrantContext("t175-inline");
        long conditionsBefore = countValidRows("permission_condition", "1 = 1");
        long projectionsBefore = countValidRows("resource_entity", "resource_type = 13");

        // 创建：CONDITION:VIEW ALL + 内联表达式 → 表达式三列写进授权行
        applyPlan(ctx, new ApplyGrantPlanReq.GrantPlan(List.of(new ApplyGrantPlanReq.CreateItem(
            new ApplyGrantPlanReq.GrantRecordKey("CONDITION", null, null, "VIEW",
                ScopeMode.ALL, null, new ApplyGrantPlanReq.InlineConditionDef(IP_WHITELIST_RAW), null), null, List.of())),
            List.of(), List.of()));
        long permissionId = ((Number) grantRow(ctx).get("id")).longValue();
        assertThat(grantRow(ctx))
            .containsEntry("condition_id", null)
            .containsEntry("inline_condition", IP_WHITELIST)
            .containsEntry("inline_condition_hash", sha256(IP_WHITELIST))
            .containsEntry("inline_gateway_evaluable", Boolean.TRUE);
        // 不落 permission_condition、不建 CONDITION 投影行
        assertThat(countValidRows("permission_condition", "1 = 1")).isEqualTo(conditionsBefore);
        assertThat(countValidRows("resource_entity", "resource_type = 13")).isEqualTo(projectionsBefore);
        // 条件管理页列表只含公共条件模板，不因授权页内联条件多出条目
        assertThat(conditionAppService.listConditions(TENANT)).hasSize((int) conditionsBefore);

        // 改表达式：同一授权行就地替换三列（引用 subject → 不可下发）
        applyPlan(ctx, new ApplyGrantPlanReq.GrantPlan(List.of(),
            List.of(new ApplyGrantPlanReq.UpdateItem(permissionId, null, null,
                new ApplyGrantPlanReq.InlineConditionDef("subject.typeCode == 'VIP'"))), List.of()));
        assertThat(grantRow(ctx))
            .containsEntry("condition_id", null)
            .containsEntry("inline_condition", "subject.typeCode == \"VIP\"")
            .containsEntry("inline_condition_hash", sha256("subject.typeCode == \"VIP\""))
            .containsEntry("inline_gateway_evaluable", Boolean.FALSE);

        // 换成公共条件：condition_id 写入，内联三列同步清空
        jdbc.update("INSERT INTO permission_condition (tenant_id, code, name, expression, enabled, gateway_evaluable) "
            + "VALUES (?, 't175-public', '公共条件', ?, true, true)", TENANT, IP_WHITELIST);
        applyPlan(ctx, new ApplyGrantPlanReq.GrantPlan(List.of(),
            List.of(new ApplyGrantPlanReq.UpdateItem(permissionId, null, "t175-public", null)), List.of()));
        assertThat(grantRow(ctx))
            .containsEntry("condition_id", conditionId("t175-public"))
            .containsEntry("inline_condition", null)
            .containsEntry("inline_condition_hash", null)
            .containsEntry("inline_gateway_evaluable", null);

        // 清除条件（精确空串）：全部置空
        applyPlan(ctx, new ApplyGrantPlanReq.GrantPlan(List.of(),
            List.of(new ApplyGrantPlanReq.UpdateItem(permissionId, null, "", null)), List.of()));
        assertThat(grantRow(ctx)).containsEntry("condition_id", null).containsEntry("inline_condition", null);

        // 无效表达式：20031 整批拒绝，授权行保持清除后的形态
        assertThatThrownBy(() -> applyPlan(ctx, new ApplyGrantPlanReq.GrantPlan(List.of(),
            List.of(new ApplyGrantPlanReq.UpdateItem(permissionId, null, null,
                new ApplyGrantPlanReq.InlineConditionDef("request.hour =="))), List.of())))
            .isInstanceOf(BizException.class)
            .satisfies(error -> assertThat(((BizException) error).getErrorCode()).isEqualTo(20031));
        assertThat(grantRow(ctx)).containsEntry("inline_condition", null);

        // 删授权行：行软删即消亡，条件表没有任何需要回收的行
        applyPlan(ctx, new ApplyGrantPlanReq.GrantPlan(List.of(), List.of(), List.of(permissionId)));
        assertThat(countValidRows("role_resource_permission",
            "abstract_role_id = " + ctx.targetRoleId() + " AND resource_type = 13")).isZero();
        assertThat(countValidRows("permission_condition", "1 = 1")).isEqualTo(conditionsBefore + 1);

        // 无效表达式的新建：授权行不落库（失败零残留）
        assertThatThrownBy(() -> applyPlan(ctx, new ApplyGrantPlanReq.GrantPlan(List.of(new ApplyGrantPlanReq.CreateItem(
            new ApplyGrantPlanReq.GrantRecordKey("CONDITION", null, null, "VIEW",
                ScopeMode.ALL, null, new ApplyGrantPlanReq.InlineConditionDef("request.nope == 1"), null), null, List.of())),
            List.of(), List.of())))
            .isInstanceOf(BizException.class)
            .satisfies(error -> assertThat(((BizException) error).getErrorCode()).isEqualTo(20031));
        assertThat(countValidRows("role_resource_permission",
            "abstract_role_id = " + ctx.targetRoleId() + " AND resource_type = 13")).isZero();
    }

    // ===== 数据装配（jdbc 直插事实/授权，先于相关主体首次引擎调用） =====

    private record GrantContext(Long targetRoleId, String targetRoleExternalId) {}

    /** 授权计划上下文：操作者持 ROLE:MANAGE 可转授 + CONDITION:VIEW 可转授（转授检查需要），目标 BASIC_ROLE */
    private GrantContext prepareGrantContext(String tag) {
        Long operator = insertSubject(tag + "-op", tag + "操作者");
        Long operatorRole = insertBasicRole(tag + "-oprole", tag + "操作者角色");
        insertUserRole(operator, operatorRole);
        enableCanGrant(insertScopeAllRolePerm(operatorRole, RESOURCE_TYPE_ROLE, "MANAGE"));
        enableCanGrant(insertScopeAllRolePerm(operatorRole, RESOURCE_TYPE_CONDITION, "VIEW"));

        String targetExternal = tag + "-target";
        Long targetRole = insertBasicRole(targetExternal, tag + "目标角色");
        bindOperator(operator);
        return new GrantContext(targetRole, targetExternal);
    }

    /** 以目标角色的当前授权版本为期望版本提交计划（T-ACCESS-171）。 */
    private void applyPlan(GrantContext ctx, ApplyGrantPlanReq.GrantPlan plan) {
        permissionGrantAppService.applyGrantPlan(TENANT, new ApplyGrantPlanReq(
            null, "BASIC_ROLE", ctx.targetRoleExternalId(),
            grantVersion("BASIC_ROLE", ctx.targetRoleExternalId()), plan));
    }

    /** 目标角色在 CONDITION 类型上的唯一有效授权行（用例夹具每次只保留一行）。 */
    private Map<String, Object> grantRow(GrantContext ctx) {
        return jdbc.queryForMap(
            "SELECT id, condition_id, inline_condition, inline_condition_hash, inline_gateway_evaluable "
                + "FROM role_resource_permission WHERE tenant_id = ? AND abstract_role_id = ? "
                + "AND resource_type = 13 AND scope_all = true AND delete_flag = 0",
            TENANT, ctx.targetRoleId());
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private void enableCanGrant(long permissionId) {
        jdbc.update("UPDATE role_resource_permission SET can_grant = true WHERE id = ?", permissionId);
    }

    private void bindOperator(Long operatorId) {
        TenantContextHolder.setTenantId(TENANT);
        AccessRequestContext.bind(RequestContext.user(TENANT, operatorId));
    }

    private Long insertSubject(String externalId, String name) {
        // user_type 种子：LOCAL_USER=3
        return jdbc.queryForObject(
            "INSERT INTO abstract_user (tenant_id, user_type, external_id, name, enabled, extra, owner_service_code) "
                + "VALUES (?, 3, ?, ?, true, '{}', NULL) RETURNING id",
            Long.class, TENANT, externalId, name);
    }

    private Long insertBasicRole(String externalId, String name) {
        // role_type 种子：BASIC_ROLE=6
        return jdbc.queryForObject(
            "INSERT INTO abstract_role (tenant_id, role_type, external_id, name, status, parent_id, extra) "
                + "VALUES (?, 6, ?, ?, 1, NULL, '{}') RETURNING id",
            Long.class, TENANT, externalId, name);
    }

    private void insertUserRole(Long abstractUserId, Long targetRoleId) {
        jdbc.update(
            "INSERT INTO user_role (tenant_id, abstract_user_id, target_type, target_id) VALUES (?, ?, 'ROLE', ?)",
            TENANT, abstractUserId, targetRoleId);
    }

    private long insertScopeAllRolePerm(Long roleId, int resourceType, String operationCode) {
        return jdbc.queryForObject(
            "INSERT INTO role_resource_permission "
                + "(tenant_id, abstract_role_id, resource_entity_id, operation_permission_id, resource_type, scope_all, grant_source) "
                + "VALUES (?, ?, NULL, ?, ?, true, 'MANUAL') RETURNING id",
            Long.class, TENANT, roleId, operationId(resourceType, operationCode), resourceType);
    }

    private void insertInstanceRolePerm(Long roleId, int resourceType, String operationCode, long resourceEntityId) {
        jdbc.update(
            "INSERT INTO role_resource_permission "
                + "(tenant_id, abstract_role_id, resource_entity_id, operation_permission_id, resource_type, scope_all, grant_source) "
                + "VALUES (?, ?, ?, ?, ?, false, 'MANUAL')",
            TENANT, roleId, resourceEntityId, operationId(resourceType, operationCode), resourceType);
    }

    private Map<String, Object> conditionProjectionRow(String conditionCode) {
        return jdbc.queryForMap(
            "SELECT id, name, status, parent_id, resource_type, owner_service_code, delete_flag FROM resource_entity "
                + "WHERE tenant_id = ? AND resource_type = ? AND code = ? AND code_type = 'default' AND delete_flag = 0",
            TENANT, RESOURCE_TYPE_CONDITION, conditionCode);
    }

    private long conditionProjectionId(String conditionCode) {
        return ((Number) conditionProjectionRow(conditionCode).get("id")).longValue();
    }

    private long countConditionProjection(String conditionCode) {
        return countValidRows("resource_entity",
            "resource_type = " + RESOURCE_TYPE_CONDITION + " AND code = '" + conditionCode
                + "' AND code_type = 'default'");
    }

    private Long conditionId(String conditionCode) {
        return jdbc.queryForObject(
            "SELECT id FROM permission_condition WHERE tenant_id = ? AND code = ? AND delete_flag = 0",
            Long.class, TENANT, conditionCode);
    }

    private long countValidRows(String table, String condition) {
        Long count = jdbc.queryForObject(
            "SELECT COUNT(*) FROM " + table + " WHERE tenant_id = ? AND delete_flag = 0 AND " + condition,
            Long.class, TENANT);
        return count == null ? 0 : count;
    }

    /** 目标角色的当前授权版本：提交授权计划时作为期望版本携带（T-ACCESS-171）。 */
    private long grantVersion(String roleTypeCode, String roleExternalId) {
        return roleGrantVersionDomainService.currentVersion(TENANT,
            grantVersionTypeResolution.resolveRoleId(TENANT, roleTypeCode, roleExternalId, null));
    }

    /** 操作 ID（T-ACCESS-172：授权行引用 operation_permission.id，按业务键解析）。 */
    private long operationId(int resourceType, String operationCode) {
        return OperationFixtures.operationId(jdbc, TENANT, resourceType, operationCode);
    }
}
