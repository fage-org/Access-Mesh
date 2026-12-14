package cn.ac.fage.accessmesh.access.engine;

import cn.ac.fage.accessmesh.access.engine.service.PermissionAdmissionAppService;
import cn.ac.fage.accessmesh.access.engine.util.InterfaceAdmissionSnapshotAssembler;
import cn.ac.fage.accessmesh.access.infrastructure.AccessRequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.RequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.cache.PermInvalidationPublisher;
import cn.ac.fage.accessmesh.access.it.ItInfra;
import cn.ac.fage.accessmesh.access.support.OperationFixtures;
import cn.ac.fage.accessmesh.access.resource.dto.RequiredPermission;
import cn.ac.fage.accessmesh.access.resource.dto.req.ApiMappingAddReq;
import cn.ac.fage.accessmesh.access.resource.dto.req.ServiceConfigReq;
import cn.ac.fage.accessmesh.access.resource.entity.ServiceConfig;
import cn.ac.fage.accessmesh.access.resource.mapper.ServiceConfigMapper;
import cn.ac.fage.accessmesh.access.resource.service.ResourceManageAppService;
import cn.ac.fage.accessmesh.access.resource.service.ServiceConfigAppService;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceApiMappingDomainService;
import cn.ac.fage.accessmesh.access.rule.dto.req.ConditionUpdateReq;
import cn.ac.fage.accessmesh.access.rule.service.ConditionAppService;
import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.ac.fage.accessmesh.perm.common.cel.CelConditionRuntime;
import cn.ac.fage.accessmesh.perm.common.cel.CompiledCelCondition;
import cn.ac.fage.accessmesh.perm.common.dto.req.InterfaceAdmissionCandidatesReq;
import cn.ac.fage.accessmesh.perm.common.dto.req.InterfaceAdmissionRoutesReq;
import cn.ac.fage.accessmesh.perm.common.dto.resp.AdmissionRequirement;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp.OperationCandidateEntry;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionRoutesResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionRoutesResp.RouteEntry;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.hamcrest.Matchers.matchesPattern;
import static org.mockito.Mockito.when;
import static cn.ac.fage.accessmesh.access.it.GatewayTestSignatures.signedByGateway;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 操作准入端点与快照构建的真实数据库验收（T-ACCESS-059，契约总册 §25.2）。
 * <p>
 * 覆盖：两层快照（服务路由表与用户准入候选，T-ACCESS-181）、候选投影（ALL/条件内联/CONTEXT_DEFERRED）、在线判定四态与
 * reason 词表、20070 路由歧义 / 20071 配置故障（引用悬空/LEGACY 模式）、配置代次
 * 逐写入口递增回归锁、N21 构建期自一致（真库并发写路径——代次复读经 flushCache 落库，
 * 非 MockitoSpyBean 喂数列）、停用/未登记空路由快照（外评拍板：网关 DENY 语义对称）、
 * 保存不回写代次（整实体回写倒退锁）、凭证服务归属约束、HTTP 契约冒烟、
 * T-ACCESS-060 N19 条件/操作类型超集反查广播与 N23 模式切换演练。
 * </p>
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Tag("testcontainers")
@Testcontainers(disabledWithoutDocker = true)
@TestPropertySource(properties = {
    "spring.config.import=optional:classpath:/test-nacos-dummy.yml",
    "spring.cloud.nacos.config.enabled=false", "spring.cloud.nacos.config.import-check.enabled=false",
    "spring.cloud.nacos.discovery.enabled=false", "accessmesh.sync.scheduler.enabled=false", "access.tenant.gate-repair.enabled=false",
    "access.platform.bootstrap.enabled=false", "mybatis-flex.configuration.map-underscore-to-camel-case=true",
    "logging.level.cn.ac.fage.accessmesh=WARN"
})
class InterfaceAdmissionPgIT {
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.data.redis.core.StringRedisTemplate tenantFixtureRedis;
    @org.junit.jupiter.api.BeforeEach
    void enableTenantFixture() {
        cn.ac.fage.accessmesh.access.it.TenantTestSupport.enableFixture(jdbc,tenantFixtureRedis,1L);
    }


    /** 本地时间线格式（ISO-8601，不带偏移）：两层快照的 generatedAt/expiresAt 在 HTTP 契约上的形态。 */
    private static final String LOCAL_DATE_TIME = "^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}([.][0-9]+)?$";
    private static final Long TENANT = 1L;
    private static final String SERVICE = "admission-it";
    /** N19 负向服务：只映射另一类型（ADMIT3）的操作，不受 ADMIT2 条件/操作变更影响。 */
    private static final String SERVICE_OTHER = "admission-it-other";
    private static final String TYPE = "ADMIT2";
    private static final int TYPE_VALUE = 961;
    private static final String TYPE2 = "ADMIT3";
    private static final int TYPE_VALUE2 = 962;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        ItInfra.register(registry, InterfaceAdmissionPgIT.class);
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired PermissionAdmissionAppService admission;
    @Autowired ResourceManageAppService resources;
    @Autowired ServiceConfigAppService serviceConfigs;
    @Autowired ConditionAppService conditions;
    @Autowired ResourceApiMappingDomainService apiMappingReads;
    @Autowired cn.ac.fage.accessmesh.access.resource.service.domain.ResourceDeletionDomainService resourceDeletion;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactionManager;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired CelConditionRuntime cel;
    @MockitoBean cn.ac.fage.accessmesh.access.engine.query.QueryGate gate;
    @MockitoSpyBean ServiceConfigMapper serviceConfigMapper;
    @MockitoSpyBean InterfaceAdmissionSnapshotAssembler snapshotAssembler;
    @MockitoSpyBean PermInvalidationPublisher invalidationPublisher;

    /** 用例序号（每用例唯一 subject/role ID 段内递增）。 */
    private static final java.util.concurrent.atomic.AtomicLong SEQ = new java.util.concurrent.atomic.AtomicLong();

    private Long viewOpId;
    private Long exportOpId;
    private Long roleId;
    private Long subjectId;
    private Long conditionId;

    @BeforeEach
    void setup() {
        // 本类独占 ItInfra 数据库；每用例重建自身事实（固定私有 ID 段，防跨类冲突）
        jdbc.update("DELETE FROM resource_api_mapping WHERE service_code IN (?, ?)", SERVICE, SERVICE_OTHER);
        jdbc.update("DELETE FROM service_config WHERE service_code IN (?, ?)", SERVICE, SERVICE_OTHER);
        jdbc.update("DELETE FROM role_resource_permission WHERE resource_type IN (?, ?)", TYPE_VALUE, TYPE_VALUE2);
        jdbc.update("DELETE FROM permission_condition WHERE code LIKE 'admit-it:%'");
        jdbc.update("DELETE FROM operation_implication WHERE resource_type IN (?, ?)", TYPE_VALUE, TYPE_VALUE2);
        jdbc.update("DELETE FROM operation_permission WHERE resource_type IN (?, ?)", TYPE_VALUE, TYPE_VALUE2);
        jdbc.update("DELETE FROM resource_entity WHERE resource_type IN (?, ?)", TYPE_VALUE, TYPE_VALUE2);
        jdbc.update("DELETE FROM resource_entity WHERE code LIKE 'admit-it:%'");
        jdbc.update("DELETE FROM user_role WHERE target_type = 'ROLE' AND target_id BETWEEN 9662001 AND 9662999");
        jdbc.update("DELETE FROM abstract_role WHERE id BETWEEN 9662001 AND 9662999");
        jdbc.update("DELETE FROM abstract_user WHERE id BETWEEN 9661001 AND 9661999");

        jdbc.update("INSERT INTO type_definition (tenant_id, type_key, type_code, type_value, name, is_system) "
            + "VALUES (1, 'resource_type', ?, ?, '准入验收', false) ON CONFLICT DO NOTHING", TYPE, TYPE_VALUE);
        jdbc.update("INSERT INTO type_definition (tenant_id, type_key, type_code, type_value, name, is_system) "
            + "VALUES (1, 'resource_type', ?, ?, '准入负向类型', false) ON CONFLICT DO NOTHING", TYPE2, TYPE_VALUE2);
        viewOpId = OperationFixtures.insertOperation(jdbc, 1L, TYPE_VALUE, "VIEW");
        exportOpId = OperationFixtures.insertOperation(jdbc, 1L, TYPE_VALUE, "EXPORT", "VIEW");
        jdbc.update("INSERT INTO service_config (tenant_id, service_code, name, status) "
            + "VALUES (1, ?, '准入验收服务', 1)", SERVICE);
        // 每用例唯一 subject/role ID：引擎 EFFECTIVE_ROLES/ROLE_PERM_SNAPSHOT 为 L2 缓存，
        // 复用同 ID 会读到前序用例缓存的角色集（空/旧），无法用缓存失效验证判定语义
        long seq = SEQ.incrementAndGet();
        roleId = jdbc.queryForObject("INSERT INTO abstract_role (id, tenant_id, role_type, external_id, name, status, extra) "
            + "VALUES (?, 1, 6, 'admit-it-role-" + seq + "', 'admit-it', 1, '{}') RETURNING id", Long.class, 9_662_000L + seq);
        subjectId = jdbc.queryForObject("INSERT INTO abstract_user (id, tenant_id, user_type, external_id, name, enabled, extra) "
            + "VALUES (?, 1, 1, ?, 'admit-it-user', true, '{}') RETURNING id", Long.class,
            9_661_000L + seq, String.valueOf(9_661_000L + seq));

        when(gate.hasPermissionByCode(any(), any(), any(), any(), any())).thenReturn(true);
        AccessRequestContext.bind(RequestContext.user(TENANT, 100L));
    }

    @AfterEach
    void teardown() {
        AccessRequestContext.clear();
    }

    // ─── 夹具 ───

    private void bindRole() {
        jdbc.update("INSERT INTO user_role (tenant_id, abstract_user_id, target_type, target_id) "
            + "VALUES (1, ?, 'ROLE', ?)", subjectId, roleId);
    }

    private Long grant(Long entityId, String operationCode, boolean scopeAll, Long conditionId, Long dependOn) {
        return jdbc.queryForObject("INSERT INTO role_resource_permission "
            + "(tenant_id, abstract_role_id, resource_entity_id, operation_permission_id, resource_type, scope_all, condition_id, depend_on, grant_source) "
            + "VALUES (1, ?, ?, ?, ?, ?, ?, ?, 'MANUAL') RETURNING id",
            Long.class, roleId, entityId, OperationFixtures.operationId(jdbc, 1L, TYPE_VALUE, operationCode),
            TYPE_VALUE, scopeAll, conditionId, dependOn);
    }

    private Long registerApi(String routeKey) {
        return jdbc.queryForObject("INSERT INTO resource_entity (tenant_id, resource_type, code, code_type, name, status) "
            + "SELECT 1, type_value, ?, 'default', ?, 1 FROM type_definition "
            + "WHERE tenant_id = 1 AND type_key = 'resource_type' AND type_code = 'API' AND delete_flag = 0 RETURNING id",
            Long.class, "admit-it:" + routeKey, routeKey);
    }

    private void insertMapping(Long apiId, String method, String path, Long operationId) {
        insertMapping(SERVICE, apiId, method, path, operationId);
    }

    private void insertMapping(String serviceCode, Long apiId, String method, String path, Long operationId) {
        jdbc.update("INSERT INTO resource_api_mapping "
            + "(tenant_id, resource_entity_id, service_code, http_method, path_pattern, required_operation_id, maintain_source, enabled, match_order) "
            + "VALUES (1, ?, ?, ?, ?, ?, 'BOOTSTRAP', true, 0)", apiId, serviceCode, method, path, operationId);
    }

    /** 建负向类型（ADMIT3）的 VIEW 操作并返回操作 ID（N19 负向服务映射消费）。 */
    private Long otherTypeViewOp() {
        return OperationFixtures.insertOperation(jdbc, 1L, TYPE_VALUE2, "VIEW");
    }

    /** 捕获最近一次失效广播的 serviceCodes（调用前先 clearInvocations 隔离前序发布）。 */
    @SuppressWarnings("unchecked")
    private Set<String> captureBroadcastServiceCodes() {
        org.mockito.ArgumentCaptor<Set<String>> captor = org.mockito.ArgumentCaptor.forClass(Set.class);
        verify(invalidationPublisher).publish(any(), any(), any(), captor.capture());
        return captor.getValue();
    }

    /** 公共条件（仅引用 request.*，可下发）：存规范化 CEL 表达式。 */
    private Long insertIpWhitelistCondition(String cidr) {
        return insertCondition("admit-it 条件", "cidrMatch(request.ip, [\"" + cidr + "\"])");
    }

    private Long insertCondition(String name, String expression) {
        return jdbc.queryForObject("INSERT INTO permission_condition (tenant_id, code, name, expression, enabled, gateway_evaluable) "
            + "VALUES (1, ?, ?, ?, true, true) RETURNING id", Long.class,
            "admit-it:cond-" + System.nanoTime(), name, expression);
    }

    private InterfaceAdmissionCandidatesReq candidatesReq() {
        return new InterfaceAdmissionCandidatesReq("USER", String.valueOf(subjectId), SERVICE);
    }

    private InterfaceAdmissionRoutesReq routesReq() {
        return new InterfaceAdmissionRoutesReq(SERVICE);
    }

    /** 用户准入候选快照（夹具主体；T-ACCESS-181 两层之一）。 */
    private InterfaceAdmissionCandidatesResp candidates() {
        return admission.interfaceAdmissionCandidates(TENANT, candidatesReq());
    }

    /** 服务路由表快照（与主体无关；T-ACCESS-181 两层之一）。 */
    private InterfaceAdmissionRoutesResp routes() {
        return admission.interfaceAdmissionRoutes(TENANT, routesReq());
    }

    private cn.ac.fage.accessmesh.perm.common.dto.req.InterfaceAdmissionReq admissionReq(
            String method, String path, String clientIp) {
        return new cn.ac.fage.accessmesh.perm.common.dto.req.InterfaceAdmissionReq(
            "USER", String.valueOf(subjectId), SERVICE, method, path,
            clientIp == null ? null : Map.of("clientIp", clientIp));
    }

    private long generation() {
        return jdbc.queryForObject("SELECT config_generation FROM service_config WHERE service_code = ?",
            Long.class, SERVICE);
    }

    // ─── 快照构建 ───

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder operationRequest(
            String action, Map<String, String> body) throws Exception {
        return post("/api/access/operation-permission/" + action)
            .contentType(MediaType.APPLICATION_JSON)
            .header("X-Internal-Secret", "test-internal-secret-for-access-service")
            .header("X-User-Id", subjectId)
            .with(signedByGateway(String.valueOf(subjectId), "1"))
            .content(json.writeValueAsString(body));
    }

    @Test
    void should_keepSnapshotBuildable_whenOperationIsWrittenThroughInternalApi() throws Exception {
        bindRole();
        grant(null, "VIEW", true, null, null);
        insertMapping(registerApi("api-write"), "POST", "/api/demo/view", viewOpId);
        // 模拟内置类型：跳过自定义类型的 AUTHORITY_ROOT 补种 CHECK，覆盖原缺口。
        jdbc.update("UPDATE type_definition SET is_system = true WHERE tenant_id = 1 "
            + "AND type_key = 'resource_type' AND type_code = ?", TYPE);
        try {
            // T-ACCESS-172：操作以 ID 为身份，不再有「新操作位碰撞破坏既有覆盖关系」的面
            //（原位模型下位 3 覆盖 VIEW=2，写入口 20044 拒绝才能保住快照）；经内部密钥形态
            // 写入口新增/改名后，快照照常构建、判定不受影响
            var createResult = mvc.perform(operationRequest("create", Map.of("resourceTypeCode", TYPE,
                    "code", "ADDITIONAL", "name", "新增操作")))
                .andExpect(status().isOk()).andReturn();
            assertThat(candidates().operationCandidates()).isNotEmpty();
            assertThat(json.readTree(createResult.getResponse().getContentAsString()).path("code").asInt())
                .isEqualTo(200);
            mvc.perform(operationRequest("update", Map.of("resourceTypeCode", TYPE, "code", "EXPORT", "name", "导出改名")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200));
            assertThat(jdbc.queryForObject("SELECT count(*) FROM operation_permission WHERE resource_type = ? "
                + "AND code = 'ADDITIONAL' AND delete_flag = 0", Integer.class, TYPE_VALUE)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT name FROM operation_permission WHERE id = ?",
                String.class, exportOpId)).isEqualTo("导出改名");
            assertThat(candidates().operationCandidates()).isNotEmpty();
            assertThat(admission.interfaceAdmission(TENANT, admissionReq("POST", "/api/demo/view", null)).decision())
                .isEqualTo("MAY_ENTER");
        } finally {
            jdbc.update("UPDATE type_definition SET is_system = false WHERE tenant_id = 1 "
                + "AND type_key = 'resource_type' AND type_code = ?", TYPE);
        }
    }

    @Test
    void should_report20071OnlyWhenRouteRequiredOperationIsMissing_whenBuildingSnapshot() throws Exception {
        bindRole();
        grant(null, "VIEW", true, null, null);
        insertMapping(registerApi("missing-op"), "POST", "/api/demo/view", viewOpId);
        Long unrelatedId = OperationFixtures.insertOperation(jdbc, 1L, TYPE_VALUE, "UNRELATED");
        assertThat(candidates().operationCandidates()).isNotEmpty();
        assertThat(routes().routes()).hasSize(1);
        // 与路由要求无关的操作缺失（绕过写入口守卫的存量脏数据）：快照照常构建
        jdbc.update("UPDATE operation_permission SET delete_flag = id, deleted_at = now() WHERE id = ?", unrelatedId);
        assertThat(candidates().operationCandidates()).isNotEmpty();
        assertThat(routes().routes()).hasSize(1);
        // 路由所需操作行缺失：两层快照与在线判定均报 20071 配置故障（不猜默认操作）
        jdbc.update("UPDATE operation_permission SET delete_flag = id, deleted_at = now() WHERE id = ?", viewOpId);
        mvc.perform(post("/api/access/auth/interface-admission-routes")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Internal-Secret", "test-internal-secret-for-access-service")
                .header("X-Tenant-Id", "1")
                .content(json.writeValueAsString(routesReq())))
            .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(20071));
        mvc.perform(post("/api/access/auth/interface-admission-candidates")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Internal-Secret", "test-internal-secret-for-access-service")
                .header("X-Tenant-Id", "1")
                .content(json.writeValueAsString(candidatesReq())))
            .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(20071));
        mvc.perform(post("/api/access/auth/interface-admission")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Internal-Secret", "test-internal-secret-for-access-service")
                .header("X-Tenant-Id", "1")
                .content(json.writeValueAsString(admissionReq("POST", "/api/demo/view", null))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(20071));
    }

    @Test
    void snapshotShouldCarryFullRoutesAndProjectedCandidates() {
        bindRole();
        Long apiView = registerApi("view");
        insertMapping(apiView, "POST", "/api/demo/view", viewOpId);
        Long apiAll = registerApi("wild");
        insertMapping(apiAll, "POST", "/api/demo/**", exportOpId);
        jdbc.update("DELETE FROM role_resource_permission WHERE resource_type = ? AND scope_all = true", TYPE_VALUE);
        grant(null, "VIEW", true, null, null);                       // 类型级 VIEW（ALL 候选）
        conditionId = insertIpWhitelistCondition("10.0.0.0/8");
        Long instance = jdbc.queryForObject("INSERT INTO resource_entity (tenant_id, resource_type, code, code_type, name, status) "
            + "VALUES (1, ?, 'admit-r1', 'default', '实例', 1) RETURNING id", Long.class, TYPE_VALUE);
        // 条件实例候选授 EXPORT（授权行一行一操作；若实例行也授 VIEW，VIEW 要求会同时出现
        // ALL 与条件实例两类候选，两要求的候选互相串档）
        grant(instance, "EXPORT", false, conditionId, null);

        var routes = routes();
        var candidates = candidates();

        // 路由表层：与主体无关，携带完整启用路由与各自要求（不按主体权限裁剪）＋配置代次
        assertThat(routes.schemaVersion()).isEqualTo(InterfaceAdmissionRoutesResp.CURRENT_SCHEMA_VERSION);
        assertThat(routes.serviceCode()).isEqualTo(SERVICE);
        assertThat(routes.configGeneration()).isGreaterThanOrEqualTo(0L);
        assertThat(routes.expiresAt()).isAfter(routes.generatedAt());
        assertThat(routes.routes()).extracting("httpMethod", "pathPattern")
            .containsExactlyInAnyOrder(
                org.assertj.core.groups.Tuple.tuple("POST", "/api/demo/view"),
                org.assertj.core.groups.Tuple.tuple("POST", "/api/demo/**"));
        assertThat(routes.routes()).extracting(RouteEntry::requiredPermission).containsExactlyInAnyOrder(
            new AdmissionRequirement(TYPE, "VIEW"), new AdmissionRequirement(TYPE, "EXPORT"));
        // 候选层：与路由表同一协议版本，只带当前主体在该服务的候选
        assertThat(candidates.schemaVersion()).isEqualTo(InterfaceAdmissionCandidatesResp.CURRENT_SCHEMA_VERSION)
            .isEqualTo(routes.schemaVersion());
        assertThat(candidates.subject().subjectTypeCode()).isEqualTo("USER");
        assertThat(candidates.subject().subjectExternalId()).isEqualTo(String.valueOf(subjectId));
        assertThat(candidates.conditionTimeZone()).isEqualTo("UTC");
        assertThat(candidates.authorizationStage()).isEqualTo("OPERATION_ADMISSION");
        assertThat(candidates.finalCheckRequired()).isTrue();
        assertThat(candidates.serviceCode()).isEqualTo(SERVICE);
        assertThat(candidates.expiresAt()).isAfter(candidates.generatedAt());
        // 候选投影：VIEW 类型级无条件 ALL 分支 + EXPORT 公共条件实例分支。条件身份显式写入 conditionKind；
        // 只引用 request.* 的公共条件下发规范化文本，由网关本地求值
        assertThat(candidates.operationCandidates()).anySatisfy(candidate -> {
            assertThat(candidate.resourceTypeCode()).isEqualTo(TYPE);
            assertThat(candidate.operationCode()).isEqualTo("VIEW");
            assertThat(candidate.conditionId()).isNull();
            assertThat(candidate.candidateKind()).isEqualTo("ALL");
            assertThat(candidate.conditionKind()).isEqualTo(OperationCandidateEntry.CONDITION_UNCONDITIONAL);
            assertThat(candidate.conditionExpression()).isNull();
            assertThat(candidate.gatewayEvaluable()).isTrue();
        });
        assertThat(candidates.operationCandidates()).anySatisfy(candidate -> {
            assertThat(candidate.operationCode()).isEqualTo("EXPORT");
            assertThat(candidate.conditionId()).isEqualTo(conditionId);
            assertThat(candidate.conditionKind()).isEqualTo(OperationCandidateEntry.CONDITION_MANAGED);
            assertThat(candidate.conditionExpression()).isEqualTo("cidrMatch(request.ip, [\"10.0.0.0/8\"])");
            assertThat(candidate.gatewayEvaluable()).isTrue();
        });
    }

    /** 授权行内联条件夹具：表达式取规范化文本，哈希与可下发位与写入口同源（共享 CEL 运行时编译）。 */
    private Long grantInline(Long entityId, String operationCode, String expression) {
        CompiledCelCondition compiled = cel.compile(expression);
        return jdbc.queryForObject("INSERT INTO role_resource_permission "
            + "(tenant_id, abstract_role_id, resource_entity_id, operation_permission_id, resource_type, scope_all, "
            + "inline_condition, inline_condition_hash, inline_gateway_evaluable, grant_source) "
            + "VALUES (1, ?, ?, ?, ?, false, ?, ?, ?, 'MANUAL') RETURNING id",
            Long.class, roleId, entityId, OperationFixtures.operationId(jdbc, 1L, TYPE_VALUE, operationCode),
            TYPE_VALUE, compiled.normalizedExpression(), compiled.hash(), compiled.gatewayEvaluable());
    }

    private Long insertInstance(String code) {
        return jdbc.queryForObject("INSERT INTO resource_entity (tenant_id, resource_type, code, code_type, name, status) "
            + "VALUES (1, ?, ?, 'default', ?, 1) RETURNING id", Long.class, TYPE_VALUE, code, code);
    }

    @Test
    void snapshotShouldCarryExplicitConditionIdentityForEveryBranchKind() {
        bindRole();
        Long auditOpId = OperationFixtures.insertOperation(jdbc, 1L, TYPE_VALUE, "AUDIT");
        insertMapping(registerApi("view"), "POST", "/api/demo/view", viewOpId);
        insertMapping(registerApi("export"), "POST", "/api/demo/export", exportOpId);
        insertMapping(registerApi("audit"), "POST", "/api/demo/audit", auditOpId);
        // 公共条件：引用主体变量的不可下发（即使行上 gateway_evaluable 误置为 true，也按表达式自身派生）
        Long vipCondition = insertCondition("admit-it VIP", "subject.attrs.level == 'vip'");
        conditionId = insertIpWhitelistCondition("10.0.0.0/8");
        grant(null, "VIEW", true, null, null);
        grant(insertInstance("admit-r6"), "VIEW", false, null, null);
        grant(insertInstance("admit-r1"), "EXPORT", false, conditionId, null);
        grant(null, "EXPORT", true, vipCondition, null);
        grantInline(insertInstance("admit-r3"), "AUDIT", "cidrMatch(request.ip, ['192.168.0.0/16'])");
        grantInline(insertInstance("admit-r4"), "AUDIT", "cidrMatch(request.ip, ['192.168.0.0/16'])");   // 同一表达式：按哈希归并
        grantInline(insertInstance("admit-r5"), "AUDIT", "subject.attrs.level == 'vip'");

        var snapshot = candidates();

        List<OperationCandidateEntry> candidates = snapshot.operationCandidates();
        // VIEW 要求：无条件授权类型级与实例级各一条；EXPORT 蕴含 VIEW，两条带 EXPORT 的条件授权同样是 VIEW 的候选
        assertThat(candidates).filteredOn(c -> c.operationCode().equals("VIEW"))
            .extracting(OperationCandidateEntry::conditionKind, OperationCandidateEntry::candidateKind,
                OperationCandidateEntry::conditionId)
            .containsExactlyInAnyOrder(
                org.assertj.core.groups.Tuple.tuple(OperationCandidateEntry.CONDITION_UNCONDITIONAL, "ALL", null),
                org.assertj.core.groups.Tuple.tuple(OperationCandidateEntry.CONDITION_UNCONDITIONAL, "INSTANCE", null),
                org.assertj.core.groups.Tuple.tuple(OperationCandidateEntry.CONDITION_MANAGED, "INSTANCE", conditionId),
                org.assertj.core.groups.Tuple.tuple(OperationCandidateEntry.CONDITION_MANAGED, "ALL", vipCondition));
        // 公共条件：可下发的带规范化文本，引用主体变量的不带文本
        assertThat(candidates).filteredOn(c -> c.operationCode().equals("EXPORT"))
            .extracting(OperationCandidateEntry::conditionKind, OperationCandidateEntry::conditionId,
                OperationCandidateEntry::gatewayEvaluable, OperationCandidateEntry::conditionExpression)
            .containsExactlyInAnyOrder(
                org.assertj.core.groups.Tuple.tuple(OperationCandidateEntry.CONDITION_MANAGED, conditionId, true,
                    "cidrMatch(request.ip, [\"10.0.0.0/8\"])"),
                org.assertj.core.groups.Tuple.tuple(OperationCandidateEntry.CONDITION_MANAGED, vipCondition, false, null));
        // 内联条件：可下发按规范化文本去重，不可下发保留为回源分支
        assertThat(candidates).filteredOn(c -> c.operationCode().equals("AUDIT"))
            .extracting(OperationCandidateEntry::conditionKind, OperationCandidateEntry::conditionId,
                OperationCandidateEntry::gatewayEvaluable, OperationCandidateEntry::conditionExpression)
            .containsExactlyInAnyOrder(
                org.assertj.core.groups.Tuple.tuple(OperationCandidateEntry.CONDITION_INLINE, null,
                    true, "cidrMatch(request.ip, [\"192.168.0.0/16\"])"),
                org.assertj.core.groups.Tuple.tuple(OperationCandidateEntry.CONDITION_INLINE, null,
                    false, null));
        // 带条件分支一律不是无条件身份
        assertThat(candidates).filteredOn(c -> c.conditionId() != null || c.conditionExpression() != null)
            .allSatisfy(c -> assertThat(c.conditionKind()).isNotEqualTo(OperationCandidateEntry.CONDITION_UNCONDITIONAL));
        // 在线判定口径不变：VIEW 无条件可进入；EXPORT 与 AUDIT 的可下发条件按客户端 IP 求值，
        // VIP 属性条件不满足
        assertThat(admission.interfaceAdmission(TENANT, admissionReq("POST", "/api/demo/view", null)).decision())
            .isEqualTo("MAY_ENTER");
        assertThat(admission.interfaceAdmission(TENANT, admissionReq("POST", "/api/demo/export", "10.1.2.3")).decision())
            .isEqualTo("MAY_ENTER");
        assertThat(admission.interfaceAdmission(TENANT, admissionReq("POST", "/api/demo/export", "192.168.1.1")).decision())
            .isEqualTo("DENY");
        assertThat(admission.interfaceAdmission(TENANT, admissionReq("POST", "/api/demo/audit", "192.168.1.1")).decision())
            .isEqualTo("MAY_ENTER");
        assertThat(admission.interfaceAdmission(TENANT, admissionReq("POST", "/api/demo/audit", "10.1.2.3")).decision())
            .isEqualTo("DENY");
    }

    @Test
    void snapshotShouldKeepContextDeferredCandidateDistinctFromMainAuthorization() {
        bindRole();
        Long api = registerApi("view");
        insertMapping(api, "POST", "/api/demo/view", viewOpId);
        Long parent = grant(null, "VIEW", true, insertIpWhitelistCondition("10.0.0.0/8"), null);
        jdbc.update("INSERT INTO resource_entity (tenant_id, resource_type, code, code_type, name, status) "
            + "VALUES (1, ?, 'admit-child', 'default', '子行', 1)", TYPE_VALUE);
        Long childEntity = jdbc.queryForObject(
            "SELECT id FROM resource_entity WHERE tenant_id = 1 AND code = 'admit-child'", Long.class);
        grant(childEntity, "VIEW", false, null, parent);             // 结构合法上下文子行

        var snapshot = candidates();
        // 主授权的条件分支与 CONTEXT_DEFERRED 分支各自独立；上下文子行恒不可本地评估
        assertThat(snapshot.operationCandidates()).anySatisfy(candidate -> {
            assertThat(candidate.candidateKind()).isEqualTo("CONTEXT_DEFERRED");
            assertThat(candidate.conditionKind()).isEqualTo(OperationCandidateEntry.CONDITION_CONTEXT_DEFERRED);
            assertThat(candidate.gatewayEvaluable()).isFalse();
            assertThat(candidate.conditionId()).isNull();
            assertThat(candidate.conditionExpression()).isNull();
        });
        assertThat(snapshot.operationCandidates()).anySatisfy(candidate -> {
            assertThat(candidate.candidateKind()).isEqualTo("ALL");
            assertThat(candidate.conditionKind()).isEqualTo(OperationCandidateEntry.CONDITION_MANAGED);
            assertThat(candidate.conditionExpression()).isEqualTo("cidrMatch(request.ip, [\"10.0.0.0/8\"])");
        });
    }

    @Test
    void snapshotShouldReturnEmptyCandidatesForSubjectWithoutRole() {
        Long api = registerApi("view");
        insertMapping(api, "POST", "/api/demo/view", viewOpId);
        // 路由表与主体无关：无角色主体照样拿到完整路由表，候选层为空
        assertThat(routes().routes()).hasSize(1);
        assertThat(candidates().operationCandidates()).isEmpty();
    }


    @Test
    void snapshotShouldReturnEmptySnapshotForDisabledOrUnregisteredService() {
        // 外评拍板（2026-09-28）：停用/未登记＝该服务无参与授权的路由 → 两层均为空的成功快照，
        // 网关本地无命中按无注册匹配拒绝（DENY→403，与在线 notRegistered 语义对称）；
        // 不抛 20071——停用是例行管理操作，抛配置故障会使网关对该服务全量 503 重试风暴
        jdbc.update("UPDATE service_config SET status = 0 WHERE service_code = ?", SERVICE);
        var disabledRoutes = routes();
        assertThat(disabledRoutes.routes()).isEmpty();
        assertThat(disabledRoutes.configGeneration()).isGreaterThanOrEqualTo(0L);
        assertThat(disabledRoutes.expiresAt()).isAfter(disabledRoutes.generatedAt());
        var disabledCandidates = candidates();
        assertThat(disabledCandidates.operationCandidates()).isEmpty();
        assertThat(disabledCandidates.authorizationStage()).isEqualTo("OPERATION_ADMISSION");
        assertThat(disabledCandidates.expiresAt()).isAfter(disabledCandidates.generatedAt());
        jdbc.update("DELETE FROM service_config WHERE service_code = ?", SERVICE);
        var unregistered = routes();
        assertThat(unregistered.routes()).isEmpty();
        assertThat(unregistered.configGeneration()).isZero();
        assertThat(candidates().operationCandidates()).isEmpty();
    }

    @Test
    void snapshotShouldTreatDanglingOperationReferenceAsConfigFault() {
        Long api = registerApi("view");
        insertMapping(api, "POST", "/api/demo/view", viewOpId);
        jdbc.update("UPDATE resource_api_mapping SET required_operation_id = NULL WHERE service_code = ?", SERVICE);
        assertThatThrownBy(() -> routes())
            .isInstanceOfSatisfying(BizException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(20071));
        assertThatThrownBy(() -> candidates())
            .isInstanceOfSatisfying(BizException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(20071));
    }

    @Test
    void snapshotShouldTreatApiTypeRequirementAsConfigFault() {
        // T-ACCESS-062 后 API 授权全灭：API 类型操作作准入要求恒无候选（绑定即恒 deny 死配置）——
        // 读侧兜底报 20071 配置故障（写侧共用保存入口已拒绝，此处锁存量/直写脏数据形态；
        // 旧实现只识别悬空/损坏引用，对 API 类型要求返回正常快照，本用例在其下失败）
        Long apiAccessOpId = jdbc.queryForObject(
            "SELECT op.id FROM operation_permission op WHERE op.tenant_id = 1 AND op.delete_flag = 0 "
                + "AND op.code = 'ACCESS' AND op.resource_type = "
                + "(SELECT type_value FROM type_definition WHERE tenant_id = 1 AND type_key = 'resource_type' "
                + "AND type_code = 'API' AND delete_flag = 0)", Long.class);
        Long api = registerApi("apireq");
        insertMapping(api, "POST", "/api/demo/apireq", apiAccessOpId);
        assertThatThrownBy(() -> routes())
            .isInstanceOfSatisfying(BizException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(20071));
        assertThatThrownBy(() -> candidates())
            .isInstanceOfSatisfying(BizException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(20071));
    }

    // ─── 在线判定 ───

    @Test
    void onlineAdmissionShouldReturnMayEnterForCoveringCandidate() {
        bindRole();
        Long api = registerApi("view");
        insertMapping(api, "POST", "/api/demo/view", viewOpId);
        grant(null, "VIEW", true, null, null);

        var resp = admission.interfaceAdmission(TENANT, admissionReq("POST", "/api/demo/view", null));
        assertThat(resp.decision()).isEqualTo("MAY_ENTER");
        assertThat(resp.finalCheckRequired()).isTrue();
        assertThat(resp.reason()).isNull();
        assertThat(resp.requiredPermission()).isEqualTo(
            new cn.ac.fage.accessmesh.perm.common.dto.resp.AdmissionRequirement(TYPE, "VIEW"));
    }

    @Test
    void onlineAdmissionShouldReturnNoRoleAndNoCandidateAndConditionNotMet() {
        Long api = registerApi("view");
        insertMapping(api, "POST", "/api/demo/view", viewOpId);
        // 主体 A（无角色绑定）→ NO_ROLE（EFFECTIVE_ROLES 为 L2 缓存，A 的空集不污染 B）
        assertThat(admission.interfaceAdmission(TENANT, admissionReq("POST", "/api/demo/view", null)).reason())
            .isEqualTo("NO_ROLE");
        // 主体 B（同测试新建、绑定角色）：有角色无候选 → NO_CANDIDATE
        long seq = SEQ.incrementAndGet();
        Long subjectB = jdbc.queryForObject(
            "INSERT INTO abstract_user (id, tenant_id, user_type, external_id, name, enabled, extra) "
                + "VALUES (?, 1, 1, ?, 'admit-it-user-b', true, '{}') RETURNING id",
            Long.class, 9_661_000L + seq, String.valueOf(9_661_000L + seq));
        jdbc.update("INSERT INTO user_role (tenant_id, abstract_user_id, target_type, target_id) "
            + "VALUES (1, ?, 'ROLE', ?)", subjectB, roleId);
        var reqB = new cn.ac.fage.accessmesh.perm.common.dto.req.InterfaceAdmissionReq(
            "USER", String.valueOf(subjectB), SERVICE, "POST", "/api/demo/view", null);
        var reqBip = new cn.ac.fage.accessmesh.perm.common.dto.req.InterfaceAdmissionReq(
            "USER", String.valueOf(subjectB), SERVICE, "POST", "/api/demo/view", Map.of("clientIp", "192.168.1.9"));
        var reqBok = new cn.ac.fage.accessmesh.perm.common.dto.req.InterfaceAdmissionReq(
            "USER", String.valueOf(subjectB), SERVICE, "POST", "/api/demo/view", Map.of("clientIp", "10.1.2.3"));
        assertThat(admission.interfaceAdmission(TENANT, reqB).reason()).isEqualTo("NO_CANDIDATE");
        // 有候选但条件不通过 → CONDITION_NOT_MET
        grant(null, "VIEW", true, insertIpWhitelistCondition("10.0.0.0/8"), null);
        assertThat(admission.interfaceAdmission(TENANT, reqBip).reason()).isEqualTo("CONDITION_NOT_MET");
        // 同候选同 IP 通过 → MAY_ENTER（本地与在线同规则）
        assertThat(admission.interfaceAdmission(TENANT, reqBok).decision()).isEqualTo("MAY_ENTER");
    }

    @Test
    void onlineAdmissionShouldDenyUnregisteredPathEvenForAllHolder() {
        bindRole();
        grant(null, "VIEW", true, null, null);
        // 无任何映射：未注册路径拒绝，ALL 不放行未注册
        assertThat(admission.interfaceAdmission(TENANT, admissionReq("POST", "/api/unknown", null)).reason())
            .isEqualTo("API_NOT_REGISTERED");
        Long api = registerApi("view");
        insertMapping(api, "POST", "/api/demo/view", viewOpId);
        // 已注册但不匹配（方法/路径不命中）
        assertThat(admission.interfaceAdmission(TENANT, admissionReq("GET", "/api/demo/view", null)).reason())
            .isEqualTo("API_NOT_REGISTERED");
    }

    @Test
    void onlineAdmissionShouldRejectAmbiguousRequirementsAsConfigFault() {
        Long api = registerApi("view");
        insertMapping(api, "POST", "/api/demo/**", viewOpId);
        Long other = registerApi("export");
        insertMapping(other, "POST", "/api/demo/export", exportOpId);
        // /api/demo/export 同时命中 VIEW 通配与 EXPORT 精确且要求不同 → 20070 配置故障
        assertThatThrownBy(() -> admission.interfaceAdmission(TENANT, admissionReq("POST", "/api/demo/export", null)))
            .isInstanceOfSatisfying(BizException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(20070));
        // 同要求多匹配去重为正常判定（/api/demo/other 仅命中通配）
        bindRole();
        grant(null, "VIEW", true, null, null);
        assertThat(admission.interfaceAdmission(TENANT, admissionReq("POST", "/api/demo/other", null)).decision())
            .isEqualTo("MAY_ENTER");
    }

    @Test
    void onlineAdmissionShouldDenyUnknownSubject() {
        Long api = registerApi("view");
        insertMapping(api, "POST", "/api/demo/view", viewOpId);
        var resp = admission.interfaceAdmission(TENANT,
            new cn.ac.fage.accessmesh.perm.common.dto.req.InterfaceAdmissionReq(
                "USER", "no-such-subject", SERVICE, "POST", "/api/demo/view", null));
        assertThat(resp.decision()).isEqualTo("DENY");
        assertThat(resp.reason()).isEqualTo("USER_NOT_FOUND");
    }

    // ─── 配置代次（计数列载体回归锁：逐写入口 +1） ───

    @Test
    void configGenerationShouldIncrementOnEveryMappingWritePath() {
        long base = generation();
        Long api = registerApi("gen");
        // ① 手工保存（共用保存入口）
        var saved = resources.addApiMapping(TENANT, new ApiMappingAddReq(api, SERVICE, "POST", "/api/gen", 0, true, null,
            new RequiredPermission(TYPE, "VIEW")));
        assertThat(generation()).isEqualTo(base + 1);
        // ② 更新（保留既有要求，路径变化）
        resources.updateApiMapping(TENANT, new cn.ac.fage.accessmesh.access.resource.dto.req.ApiMappingUpdateReq(
            api, saved.id(), "POST", "/api/gen2", 0, true, null, null, null));
        assertThat(generation()).isEqualTo(base + 2);
        // ③ 删除
        resources.removeApiMappingsByIds(TENANT, List.of(saved.id()), 100L);
        assertThat(generation()).isEqualTo(base + 3);
    }

    @Test
    void resourceDeletionShouldSoftDeleteMappingsBumpGenerationAndUnregisterRoutes() {
        // 统一资源删除入口（T-ACCESS-171）删掉带映射的 API 资源：映射行随行软删。准入快照与在线判定组装
        // 路由只看映射行与操作定义、不解析资源行有效性，映射行留着，被删资源的路由就仍是注册状态
        bindRole();
        grant(null, "VIEW", true, null, null);
        Long removed = registerApi("removed");
        insertMapping(removed, "POST", "/api/demo/removed", viewOpId);
        Long kept = registerApi("kept");
        insertMapping(kept, "POST", "/api/demo/kept", viewOpId);
        long base = generation();
        assertThat(admission.interfaceAdmission(TENANT, admissionReq("POST", "/api/demo/removed", null)).decision())
            .isEqualTo("MAY_ENTER");

        // 入口取真实树写锁，须在事务内执行（应用服务入口由 @Transactional 保证）
        new org.springframework.transaction.support.TransactionTemplate(transactionManager)
            .executeWithoutResult(status -> resourceDeletion.deleteResources(TENANT, Set.of(removed), 100L));

        // 被删资源的路由不再注册：快照不含它，类型级 ALL 持有者也被按未注册路由拒绝
        assertThat(admission.interfaceAdmission(TENANT, admissionReq("POST", "/api/demo/removed", null))
            .reason()).isEqualTo("API_NOT_REGISTERED");
        assertThat(routes().routes()).extracting(RouteEntry::pathPattern).containsExactly("/api/demo/kept");
        // 路由集变化：该服务的准入快照配置代次递增一次（T-ACCESS-059 映射写路径口径）
        assertThat(generation()).isEqualTo(base + 1);
        assertThat(apiMappingReads.selectByResourceEntityIds(TENANT, Set.of(removed))).isEmpty();
        assertThat(apiMappingReads.selectByResourceEntityIds(TENANT, Set.of(kept))).hasSize(1);
    }

    @Test
    void snapshotBuildShouldDiscardAndRebuildWhenGenerationChangesMidBuild() throws Exception {
        // N21 真库并发路径（2026-09-28 外评修正：MockitoSpyBean doReturn 喂代次序列不经 MyBatis
        // 执行器，测不出 SESSION 级一级缓存吞掉同语句复读——自一致校验曾在生产恒失效）：
        // 装配器首次解析挂起，另一线程独立连接真实提交「新增路由+代次递增」，
        // 构建事务复读（flushCache 落库）必须看到新代次并废弃重建，不得发出混合快照
        Long api = registerApi("view");
        insertMapping(api, "POST", "/api/demo/view", viewOpId);
        Long apiExport = registerApi("export");
        long current = generation();
        CountDownLatch buildStarted = new CountDownLatch(1);
        CountDownLatch concurrentWriteDone = new CountDownLatch(1);
        AtomicBoolean firstBuild = new AtomicBoolean();
        doAnswer(invocation -> {
            Object result = invocation.callRealMethod();
            if (firstBuild.compareAndSet(false, true)) {
                buildStarted.countDown();
                // 超时防御：写线程异常也放行构建，失败留给断言而非悬挂
                concurrentWriteDone.await(10, TimeUnit.SECONDS);
            }
            return result;
        }).when(snapshotAssembler).resolveRouteRequirements(any(), anyList());

        Thread concurrentWriter = new Thread(() -> {
            try {
                buildStarted.await(10, TimeUnit.SECONDS);
                // 独立线程=独立连接自动提交，模拟并发事务提交（映射写路径同事务递增代次）
                jdbc.update("INSERT INTO resource_api_mapping "
                    + "(tenant_id, resource_entity_id, service_code, http_method, path_pattern, required_operation_id, maintain_source, enabled, match_order) "
                    + "VALUES (1, ?, ?, 'POST', '/api/demo/export', ?, 'BOOTSTRAP', true, 0)",
                    apiExport, SERVICE, exportOpId);
                jdbc.update("UPDATE service_config SET config_generation = config_generation + 1 "
                    + "WHERE tenant_id = 1 AND service_code = ?", SERVICE);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                concurrentWriteDone.countDown();
            }
        });
        concurrentWriter.start();

        var snapshot = routes();
        concurrentWriter.join(10_000);

        // 废弃重建生效：以新代次返回，且路由集含并发提交的新路由（无旧集混合）
        assertThat(snapshot.configGeneration()).isEqualTo(current + 1);
        assertThat(snapshot.routes()).extracting("pathPattern").contains("/api/demo/export");
    }

    @Test
    void serviceConfigSaveShouldNotRegressGenerationOnConcurrentBump() {
        // 外评修正回归锁：保存服务配置不得把加载时的 config_generation 整实体写回库
        // （并发递增后倒退，快照自一致校验依赖代次单调）。落库前在同事务连接先行 +1，
        // 等价复现「写回旧值覆盖新值」的竞争窗口：旧实现 update(config) 提交后倒退为旧值
        long base = generation();
        doAnswer(invocation -> {
            jdbc.update("UPDATE service_config SET config_generation = config_generation + 1 "
                + "WHERE tenant_id = 1 AND service_code = ?", SERVICE);
            return invocation.callRealMethod();
        }).when(serviceConfigMapper).update(any(ServiceConfig.class));
        serviceConfigs.saveServiceConfig(TENANT, new ServiceConfigReq(
            SERVICE, "改名不触代次", null, null, null, null, null, null, null), 100L);
        assertThat(generation()).isEqualTo(base + 1);
    }

    // ─── T-ACCESS-060：失效广播反查（N19）与模式切换演练（N23 access 侧） ───

    @Test
    void conditionUpdateShouldBroadcastMappedServicesByGrantTypeSuperset() {
        // N19：条件同 ID 改规则 → 相关服务准入快照失效。安全超集=「引用条件的授权类型→
        // 该类型所需操作→映射服务」——映射行 resource_entity_id 指向 API 登记实体，旧
        // 「授权资源=API 资源」等值联接在此数据形态下返回空（改条件不广播任何服务）；
        // markConditions 通道反查由 PermissionChangeAspect flush 统一承载（红跑证据：
        // 屏蔽 flush 反查块后本用例 serviceCodes 断言失败，见任务卡验收对照）
        Long apiA = registerApi("n19-a");
        insertMapping(apiA, "POST", "/api/n19/a", viewOpId);
        // 负向服务：只映射 ADMIT3 的操作，不受 ADMIT2 条件变更影响
        insertMapping(SERVICE_OTHER, registerApi("n19-b"), "POST", "/api/n19/b", otherTypeViewOp());

        String condCode = "admit-it:n19-" + SEQ.incrementAndGet();
        String condCodeExpr = "cidrMatch(request.ip, [\"10.0.0.0/8\"])";
        Long cond = jdbc.queryForObject(
            "INSERT INTO permission_condition (tenant_id, code, name, expression, enabled, gateway_evaluable) "
                + "VALUES (1, ?, 'n19 条件', ?, true, true) RETURNING id", Long.class, condCode, condCodeExpr);
        grant(null, "VIEW", true, cond, null);                        // ADMIT2 类型级 VIEW 带条件

        clearInvocations(invalidationPublisher);
        // 真实改表达式（外评 P3 处置：仅改名锁不住「规则变化必须失效」——未来把 mark 收窄为
        // 仅名称变化不登记时本用例须转红），载荷换成不同 CIDR 的合法可下发表达式
        conditions.updateCondition(TENANT, new ConditionUpdateReq(condCode, "n19 改规则",
            "cidrMatch(request.ip, [\"192.168.0.0/16\"])", null, null, null), 100L);

        // 广播恰含映射 ADMIT2 操作的正向服务；负向服务不在集合中
        assertThat(captureBroadcastServiceCodes()).containsExactly(SERVICE);
    }

    @Test
    void operationTypeSupersetShouldSelectOnlyServicesMappingThatType() {
        // N19 另半边（操作定义/覆盖变更反查，T-ACCESS-058 已实现、本卡补测试锁）：
        // 「类型→该类型所需操作→映射服务」超集只命中映射该类型操作的服务
        insertMapping(registerApi("op-a"), "POST", "/api/op/a", viewOpId);
        insertMapping(SERVICE_OTHER, registerApi("op-b"), "POST", "/api/op/b", otherTypeViewOp());

        assertThat(apiMappingReads.selectServiceCodesByRequiredOperationTypes(TENANT, Set.of(TYPE_VALUE)))
            .containsExactly(SERVICE);
        assertThat(apiMappingReads.selectServiceCodesByRequiredOperationTypes(TENANT, Set.of(TYPE_VALUE2)))
            .containsExactly(SERVICE_OTHER);
    }


    // ─── 身份约束与 HTTP 契约 ───

    @Test
    void credentialIdentityShouldBeRestrictedToOwnedService() {
        Long api = registerApi("view");
        insertMapping(api, "POST", "/api/demo/view", viewOpId);
        // 凭证=本服务：身份校验通过、判定正常执行（无角色主体 → DENY/NO_ROLE）
        AccessRequestContext.bind(RequestContext.service(TENANT, SERVICE));
        var owned = admission.interfaceAdmission(TENANT, admissionReq("POST", "/api/demo/view", null));
        assertThat(owned.decision()).isEqualTo("DENY");
        assertThat(owned.reason()).isEqualTo("NO_ROLE");
        // 凭证=他服务：两端点均拒绝（sync-v2 先例）
        AccessRequestContext.bind(RequestContext.service(TENANT, "admission-other"));
        assertThatThrownBy(() -> admission.interfaceAdmission(TENANT, admissionReq("POST", "/api/demo/view", null)))
            .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> routes()).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> candidates()).isInstanceOf(SecurityException.class);
    }

    @Test
    void endpointsShouldServeInternalSecretFormAndRejectOldSecretSelfReportedService() throws Exception {
        Long api = registerApi("view");
        insertMapping(api, "POST", "/api/demo/view", viewOpId);
        // 平台内部密钥形态（网关：X-Internal-Secret + X-Tenant-Id，无自报服务头）→ 200 信封；
        // 两层同版本 4，时间字段为本地时间线格式（LocalDateTime，网关按此解码并判新鲜度）
        mvc.perform(post("/api/access/auth/interface-admission-routes")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Internal-Secret", "test-internal-secret-for-access-service")
                .header("X-Tenant-Id", "1")
                .content(json.writeValueAsString(routesReq())))
            .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200))
            .andExpect(jsonPath("$.data.schemaVersion").value(InterfaceAdmissionRoutesResp.CURRENT_SCHEMA_VERSION))
            .andExpect(jsonPath("$.data.authorizationStage").value("OPERATION_ADMISSION"))
            .andExpect(jsonPath("$.data.routes[0].pathPattern").value("/api/demo/view"))
            .andExpect(jsonPath("$.data.routes[0].requiredPermission.operationCode").value("VIEW"))
            .andExpect(jsonPath("$.data.generatedAt", matchesPattern(LOCAL_DATE_TIME)))
            .andExpect(jsonPath("$.data.expiresAt", matchesPattern(LOCAL_DATE_TIME)));
        mvc.perform(post("/api/access/auth/interface-admission-candidates")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Internal-Secret", "test-internal-secret-for-access-service")
                .header("X-Tenant-Id", "1")
                .content(json.writeValueAsString(candidatesReq())))
            .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200))
            .andExpect(jsonPath("$.data.schemaVersion").value(InterfaceAdmissionCandidatesResp.CURRENT_SCHEMA_VERSION))
            .andExpect(jsonPath("$.data.authorizationStage").value("OPERATION_ADMISSION"))
            .andExpect(jsonPath("$.data.finalCheckRequired").value(true))
            .andExpect(jsonPath("$.data.subject.subjectTypeCode").value("USER"))
            .andExpect(jsonPath("$.data.expiresAt", matchesPattern(LOCAL_DATE_TIME)));
        // 旧密钥 + 自报 X-Service-Code（SDK 直连旧形态）→ 403（sync-v2 先例：新端点不扩展旧密钥自报通道）
        for (String endpoint : List.of("interface-admission", "interface-admission-routes",
                "interface-admission-candidates")) {
            mvc.perform(post("/api/access/auth/" + endpoint)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("X-Internal-Secret", "test-internal-secret-for-access-service")
                    .header("X-Tenant-Id", "1")
                    .header("X-Service-Code", SERVICE)
                    .content(json.writeValueAsString(endpoint.equals("interface-admission-candidates")
                        ? candidatesReq() : endpoint.equals("interface-admission") ? admissionReq("POST", "/api/demo/view", null) : routesReq())))
                .andExpect(status().isForbidden());
        }
    }
}
