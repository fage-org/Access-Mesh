package cn.ac.fage.accessmesh.e2e;

import tools.jackson.databind.json.JsonMapper;

import cn.ac.fage.accessmesh.e2e.E2eProcessSupport.ServiceHandle;
import static cn.ac.fage.accessmesh.e2e.E2eProcessSupport.filterOutTestClasses;
import static cn.ac.fage.accessmesh.e2e.E2eProcessSupport.freePort;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.api.StatefulRedisConnection;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.IntPredicate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * example-service 受保护接口接入 E2E（T-API-001，Gateway 主线验收链路）。
 *
 * <p>固定 8 步顺序：① 空库 bootstrap 首管理员真实登录 → ② 创建目标用户与空权限
 * BASIC_ROLE 并分配 → ③ 为 example 接口真实创建 API 资源实体与映射（bootstrap 固定图
 * 不含 example 资源）→ ④ 目标用户经 Gateway 调用 /api/example/demo/hello 断言
 * 403（授权前拒绝）→ ⑤ 授予 BASIC_ROLE 示例业务实例的 EXAMPLE:VIEW（准入候选，T-ACCESS-059）→ ⑥ 30 秒陈旧窗口内轮询至
 * HTTP 200 + 信封 code=200 + Gateway 身份头回显（userId=目标用户），并验证授权后参数
 * 非法仍返回信封 code=30001（业务错误不因放行被吞）→ ⑦ T-PERM-070 凭证认证链
 * （签发/M2M 放行/半头 401/错凭证 403/管理端点不被旁路/停用 20067）→ ⑧ 撤销与恢复
 * （T-ACCESS-053 接入主线闭环）：apply-grant-plan removes 撤销授权行 → 30 秒陈旧
 * 窗口内轮询回 403（撤权与授权受同一陈旧窗口约束）→ 重授同键 → 轮询回 200。
 *
 * <p><b>拓扑</b>：PG/Redis 为 Testcontainers；access-service、Gateway 与 example-service
 * 以<b>子进程</b>（独立 JVM、固定随机端口）从本测试的 java.class.path 启动（模式与
 * {@link BasicRoleGrantVerticalSliceE2EIT} 一致）。Gateway 路由 /api/example/**（无 StripPrefix、
 * serviceCode=example-service）经 SimpleDiscoveryClient 静态实例直连 example-service 子进程；
 * API 映射 pathPattern 按外部路径=服务路径口径（/api/example/demo/hello，T-ACCESS-042）创建。
 * 业务服务不做服务内鉴权、不消费 perm-client——保护完全由 Gateway 承担（规范 §2.4）。
 *
 * <p>example-service 无 actuator 依赖，就绪探针直接 POST /api/example/demo/hello：
 * 就绪后无身份头返回 HTTP 200 + 信封 code=30002（BizException 映射 HTTP 200）。
 *
 * <p>T-ACCESS-176 追加 ⑫：CEL 条件在 Gateway 的求值路径——可下发的公共条件与授权行内联条件由
 * 网关用共享 CEL 运行时本地求值，不可下发（引用主体变量）的条件回源在线判定；观测面是网关的
 * 本地判定四态计数 {@code gateway.perm.local-decision}（管理端口 metrics 端点）。
 *
 * <p>注意：本 IT 需在 maven（surefire/IDE 传递完整 java.class.path）下执行；
 * T-ACCESS-031 自 gateway 测试树迁入独立 e2e 模块（模块整轨即 E2E）——随 mvn test
 * 执行，日常全仓经 -DskipE2E=true 跳过（收口必跑）；{@code @Tag("testcontainers")}
 * 保留轨道标识（与各服务容器轨同词汇）。
 */
@Tag("testcontainers")
@Testcontainers(disabledWithoutDocker = true)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ExampleProtectedApiE2EIT {

    /** reactor 布局下各服务生产 classes（本地仓库 jar 为 fat jar，不可 -cp 加载）；必须绝对路径 */
    private static final String ACCESS_SERVICE_CLASSES_DIR =
        Path.of("..", "access-service", "target", "classes").toAbsolutePath().toString();
    private static final String EXAMPLE_SERVICE_CLASSES_DIR =
        Path.of("..", "example-service", "target", "classes").toAbsolutePath().toString();
    private static final String BOOTSTRAP_ADMIN_PASSWORD = "E2E-Bootstrap-Admin-2026!";
    private static final String JWT_SECRET = "e2e-jwt-secret-0123456789abcdef0123456789abcdef";
    /** 网关内部身份凭证密钥对（T-ACCESS-180）：私钥给 Gateway 子进程，公钥清单给下游子进程。 */
    private static final E2eGatewayIdentityKeys IDENTITY_KEYS = E2eGatewayIdentityKeys.generate();
    private static final E2eOAuth2SigningKeys OAUTH2_KEYS = E2eOAuth2SigningKeys.generate();
    private static final String INTERNAL_SECRET = "e2e-internal-secret-0123456789abcdef";

    private static final String TENANT_ID = "1";
    private static final String CLIENT_ID = "admin-web";
    private static final String ACCESS_MAIN_CLASS = "cn.ac.fage.accessmesh.access.AccessServiceApplication";
    private static final String GATEWAY_MAIN_CLASS = "cn.ac.fage.accessmesh.gateway.GatewayApplication";
    private static final String EXAMPLE_MAIN_CLASS = "cn.ac.fage.accessmesh.example.ExampleServiceApplication";

    /** E2E 目标接口（T-ACCESS-042 起外部路径=服务路径，注册值即 /api/example/demo/hello） */
    private static final String TARGET_API_METHOD = "POST";
    private static final String TARGET_API_PATH = "/api/example/demo/hello";
    /** 示例业务实例业务码（⑤ 实例授权目标；T-ACCESS-059 准入候选载体） */
    private static final String TARGET_REPORT_CODE = "e2e-example-report-1";

    /** API 资源业务码：service-config 声明通道 DTO @Pattern（^[a-zA-Z0-9_:.-]+$）禁斜杠，冒号段式 */
    private static final String TARGET_API_RESOURCE_CODE = "example:demo:hello";

    private static final String ROLE_TYPE = "BASIC_ROLE";
    private static final String ROLE_EXTERNAL_ID = "e2e-example-role";
    private static final String TARGET_USERNAME = "e2e-example-target";

    /** Gateway 管理端口（⑫ 读本地判定四态计数用；管理地址固定 127.0.0.1） */
    private static int gatewayManagementPort;
    /** 30 秒陈旧窗口（授权生效上界，超时即失败；与 BasicRoleGrant E2E 同口径） */
    private static final Duration STALE_WINDOW = Duration.ofSeconds(30);

    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("access_db")
        .withUsername("perm")
        .withPassword("perm")
        .withCommand("postgres", "-c", "fsync=off", "-c", "synchronous_commit=off", "-c", "full_page_writes=off");

    private static final String REDIS_PASSWORD = "accessmesh-dev";

    @Container
    static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine")
        .withCommand("redis-server", "--requirepass", REDIS_PASSWORD)
        .withExposedPorts(6379);

    private static final HttpClient HTTP = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(5))
        .build();
    private static final ObjectMapper JSON = JsonMapper.builder().configureForJackson2().build();

    private static ServiceHandle accessService;
    private static ServiceHandle gatewayService;
    private static ServiceHandle exampleService;

    private static String adminToken;
    private static long targetUserId;
    private static String targetInitialPassword;
    private static String targetToken;
    /** 授权（⑤/⑧恢复）响应到达的单调时刻——⑥授权向与⑧恢复向的 30 秒陈旧窗口均自最近一次赋值起算 */
    private static long grantResponseAtNanos;
    /** ⑤ 首授产生的授权行 id——⑧撤销（apply-grant-plan removes）以此定位 */
    private static long grantPermissionId;

    @BeforeAll
    static void bootStack() throws Exception {
        // 权威迁移在空库执行一次（与应用子进程同版本、同 classpath:db/migration 脚本）；
        // 子进程启动时 Flyway 只校验迁移历史
        E2eAccessSchema.migrate(postgres);
        try (var conn = java.sql.DriverManager.getConnection(
            postgres.getJdbcUrl() + "?stringtype=unspecified", postgres.getUsername(), postgres.getPassword());
             var st = conn.createStatement()) {
            // 环境种子：example-service 接入服务注册（service-config/sync-v2 的前置——服务配置须已存在）；
            // 正式接入由管理员经 service-config 管理接口维护。API 资源/映射由第③步
            // service-config/sync-v2 接口声明通道自动创建（API 类型种子声明 SYNC+access-service，
            // T-PERM-069——外部 resource-entity/sync 来源不匹配拒绝、资源管理面手工 CRUD 20055，
            // 旧 syncTypes.resourceTypeCodes 白名单已退役）
            st.execute("INSERT INTO service_config (tenant_id, service_code, name, status) VALUES ("
                + "1, 'example-service', 'Example Service', 1)");
        }

        var exampleDatabase = E2eExampleDatabase.create(postgres);

        int accessPort = freePort();
        int gatewayPort = freePort();
        gatewayManagementPort = freePort();
        int examplePort = freePort();

        // 三服务并行拉起（均走 SimpleDiscoveryClient 静态直连，互不阻塞启动），就绪后等首管理员落库
        var started = E2eProcessSupport.startParallel(List.of(
            () -> startService("access-service", ACCESS_MAIN_CLASS,
                accessServiceArgs(accessPort), accessServiceEnv(),
                URI.create("http://localhost:" + accessPort + "/api/access/auth/captcha"), ACCESS_SERVICE_CLASSES_DIR),
            // 验签公钥清单与 Gateway 子进程的私钥配对：example 的 GatewaySignatureFilter
            // 只持公钥，验 Gateway 注入的内部身份凭证（身份信任链示例）
            () -> startService("example-service", EXAMPLE_MAIN_CLASS,
                exampleServiceArgs(examplePort), exampleDatabase.environment(Map.of("JWT_SECRET_KEY", JWT_SECRET,
                    "ACCESSMESH_SIGNATURE_PUBLIC_KEYS", IDENTITY_KEYS.publicKeys())),
                URI.create("http://localhost:" + examplePort + "/api/example/demo/hello"),
                EXAMPLE_SERVICE_CLASSES_DIR),
            () -> startService("gateway", GATEWAY_MAIN_CLASS,
                gatewayArgs(gatewayPort, gatewayManagementPort, accessPort, examplePort), gatewayEnv(),
                URI.create("http://127.0.0.1:" + gatewayManagementPort + "/actuator/health"), null)));
        accessService = started.get(0);
        exampleService = started.get(1);
        gatewayService = started.get(2);
        waitAdminSeeded();
    }

    @AfterAll
    static void tearDown() {
        if (gatewayService != null) {
            gatewayService.destroy();
        }
        if (exampleService != null) {
            exampleService.destroy();
        }
        if (accessService != null) {
            accessService.destroy();
        }
    }

    // ------------------------------------------------------------------
    // 固定 8 步
    // ------------------------------------------------------------------

    @Test
    @Order(1)
    @DisplayName("① 空库启动：bootstrap 首管理员经真实验证码链路登录")
    void step1_bootstrapAdminRealLogin() {
        adminToken = realLogin("admin", BOOTSTRAP_ADMIN_PASSWORD);
        assertThat(adminToken).as("首管理员登录必须取得真实令牌").isNotBlank();
    }

    @Test
    @Order(2)
    @DisplayName("② 创建目标用户（initialPassword 取令牌）与空权限 BASIC_ROLE 并分配给目标用户")
    void step2_createTargetUserAndEmptyBasicRole() {
        JsonNode created = postForData(gateway() + "/api/access/user/create", adminToken,
            JSON.createObjectNode().put("username", TARGET_USERNAME).put("name", "E2E Example Target"));
        targetUserId = created.path("id").asLong();
        targetInitialPassword = created.path("initialPassword").asText();
        assertThat(targetUserId).as("目标用户必须取得新 ID").isPositive();
        assertThat(targetInitialPassword).as("initialPassword 必须在创建响应中返回一次").isNotBlank();

        JsonNode role = postForData(gateway() + "/api/access/abstract-role/create", adminToken,
            JSON.createObjectNode()
                .put("roleTypeCode", ROLE_TYPE)
                .put("externalId", ROLE_EXTERNAL_ID)
                .put("name", "E2E Example Role"));
        assertThat(role.path("externalId").asText())
            .as("BASIC_ROLE 必须按固定业务键创建").isEqualTo(ROLE_EXTERNAL_ID);

        JsonNode assignItem = JSON.createObjectNode()
            .put("subjectTypeCode", "LOCAL_USER")
            .put("subjectExternalId", String.valueOf(targetUserId))
            .putNull("domainCode")
            .put("roleTypeCode", ROLE_TYPE)
            .put("roleExternalId", ROLE_EXTERNAL_ID);
        JsonNode assignReq = JSON.createObjectNode().set("items",
            JSON.createArrayNode().add(assignItem));
        postForData(gateway() + "/api/access/user-role/assign", adminToken, assignReq);
    }

    @Test
    @Order(3)
    @DisplayName("③ example 经 service-config 接口声明通道注册 API 资源与 Gateway 映射（FULL）")
    void step3_createExampleApiResourceAndMapping() {
        // API 资源的唯一事实入口是 service-config/sync-v2 接口声明通道（api-contract §19.8）：FULL
        // 上报即完整事实来源，自动创建 API 资源与 resource_api_mapping（owner=example-service、
        // maintainSource=SERVICE_SYNC、pathPattern=basePath+path）。API 类型种子声明
        // SYNC+access-service（T-PERM-069，2026-09-18 Q-008「仅 API 收紧」）——resource-entity/sync
        // 外部通道来源不匹配一律 RESOURCE_TYPE_OWNERSHIP_DENIED，资源管理面手工 CRUD 20055，
        // 本通道（领域直写不经管理面门禁）不受影响，经 Gateway 走管理面（bootstrap 固定图含本路径）
        // T-ACCESS-059 无迁移期统一 OPERATION_ADMISSION：先建 example 业务类型（VIEW 操作随
        // 类型创建联动预置，T-PERM-028），再以 sync-v2 版本化声明 API 与业务准入要求
        // （EXAMPLE:VIEW）；旧 /sync 协议不携带操作引用，不再用于新链接入
        JsonNode typeCreated = postForData(gateway() + "/api/access/type-definition/create", adminToken,
            JSON.createObjectNode()
                .put("typeKey", "resource_type")
                .put("typeCode", "EXAMPLE")
                .put("name", "E2E 示例业务类型"));
        assertThat(typeCreated.path("id").asLong())
            .as("example 业务类型必须创建成功，响应：" + typeCreated).isPositive();
        JsonNode reportCreated = postForData(gateway() + "/api/access/resource-entity/create", adminToken,
            JSON.createObjectNode()
                .put("resourceTypeCode", "EXAMPLE")
                .put("code", TARGET_REPORT_CODE)
                .put("name", "E2E 示例报表"));
        assertThat(reportCreated.path("id").asLong())
            .as("示例业务实例必须创建成功（⑤实例授权目标），响应：" + reportCreated).isPositive();

        JsonNode syncResp = postForData(gateway() + "/api/access/service-config/sync-v2", adminToken,
            JSON.createObjectNode()
                .put("serviceCode", "example-service")
                .put("basePath", "")
                .put("syncMode", "FULL")
                .set("groups", JSON.createArrayNode().add(JSON.createObjectNode()
                    .put("groupCode", "demo")
                    .put("groupName", "示例接口")
                    .set("apis", JSON.createArrayNode().add(JSON.createObjectNode()
                        .put("name", "example 演示问候接口")
                        .put("httpMethod", TARGET_API_METHOD)
                        .put("path", TARGET_API_PATH)
                        .put("resourceCode", TARGET_API_RESOURCE_CODE)
                        .put("description", "E2E 目标接口")
                        .set("requiredPermission", JSON.createObjectNode()
                            .put("resourceTypeCode", "EXAMPLE")
                            .put("operationCode", "VIEW")))))));
        assertThat(syncResp.path("createdResources").asLong())
            .as("接口声明通道必须创建 API 资源，响应：" + syncResp).isPositive();
        assertThat(syncResp.path("createdMappings").asLong())
            .as("接口声明通道必须自动创建 Gateway 映射，响应：" + syncResp).isPositive();

        // 经授权页同款资源树定位新资源 id（bootstrap 固定图含 tree），树按资源类型返回多棵
        JsonNode treeData = postForData(gateway() + "/api/access/resource-entity/tree", adminToken,
            JSON.createObjectNode().putNull("resourceTypeCode").putNull("domainCode"));
        long resourceId = 0;
        for (JsonNode tree : treeData.path("items")) {
            resourceId = findApiResourceId(tree.path("root"));
            if (resourceId > 0) {
                break;
            }
        }
        assertThat(resourceId)
            .as("接口声明注册的 example API 资源必须可见，实际树响应：%s", treeData).isPositive();
    }

    /** 在资源树中按 code 定位 API 资源 id */
    private static long findApiResourceId(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return -1;
        }
        if (TARGET_API_RESOURCE_CODE.equals(node.path("code").asText())) {
            return node.path("id").asLong();
        }
        for (JsonNode child : node.path("children")) {
            long found = findApiResourceId(child);
            if (found > 0) {
                return found;
            }
        }
        return -1;
    }

    @Test
    @Order(4)
    @DisplayName("④ 目标用户凭 initialPassword 真实登录后经 Gateway 调用 example 接口，断言 403（授权前拒绝）")
    void step4_targetUserDeniedBeforeGrant() throws IOException {
        targetToken = realLogin(TARGET_USERNAME, targetInitialPassword);
        assertThat(targetToken).as("目标用户必须能以 initialPassword 取得真实令牌").isNotBlank();

        int status = postStatus(gateway() + TARGET_API_PATH, targetToken, "{\"name\":\"E2E\"}");
        assertThat(status).as("授权前 example 接口必须真实拒绝（403，非 401——令牌有效）").isEqualTo(403);
    }

    @Test
    @Order(5)
    @DisplayName("⑤ 管理员授予 BASIC_ROLE 示例业务实例的 EXAMPLE:VIEW（准入候选，apply-grant-plan 同源写入口）")
    void step5_grantApiAccess() {
        JsonNode items = grantApiAccessOnce();
        assertThat(items.isArray() && items.size() == 1)
            .as("授权计划必须产生恰好一条授权记录").isTrue();
        grantPermissionId = items.get(0).path("id").asLong();
        assertThat(grantPermissionId)
            .as("授权行响应必须回显 id（⑧撤销 removes 依赖），实际 items：" + items).isPositive();
    }

    /**
     * 单次 API:ACCESS 授权提交（⑤ 首授与 ⑧ 恢复共用同一请求形态）：
     * 提交后记录 30 秒陈旧窗口起点，返回响应 items。
     */
    private static tools.jackson.databind.node.ObjectNode grantAccessRequest() {
        // T-ACCESS-059：准入候选=业务操作授权（API:ACCESS 不再参与网关判定）
        var key = JSON.createObjectNode();
        key.put("resourceTypeCode", "EXAMPLE");
        key.put("resourceCode", TARGET_REPORT_CODE);
        key.put("codeType", "default");
        key.put("operationCode", "VIEW");
        key.put("scopeMode", "INSTANCE");
        key.putNull("conditionCode");
        key.put("canGrant", false);
        var createItem = JSON.createObjectNode();
        createItem.set("key", key);
        var plan = JSON.createObjectNode();
        plan.set("creates", JSON.createArrayNode().add(createItem));
        plan.putNull("updates");
        plan.putNull("removes");
        var req = JSON.createObjectNode();
        req.putNull("domainCode");
        req.put("roleTypeCode", ROLE_TYPE);
        req.put("roleExternalId", ROLE_EXTERNAL_ID);
        req.set("plan", plan);
        return req;
    }

    /** 单次授权：以角色当前授权版本作为期望版本提交，返回授权条目。 */
    private static JsonNode grantApiAccessOnce() {
        JsonNode items = applyGrantPlan(grantAccessRequest()).path("items");
        grantResponseAtNanos = System.nanoTime();
        return items;
    }

    /** 授权计划提交：携带目标角色当前授权版本——与授权页「加载后提交」同一客户端行为（T-ACCESS-171）。 */
    private static JsonNode applyGrantPlan(JsonNode requestBody) {
        ((tools.jackson.databind.node.ObjectNode) requestBody).put("expectedGrantVersion", grantVersion());
        return postForData(gateway() + "/api/access/role-resource-permission/apply-grant-plan", adminToken, requestBody);
    }

    /** 目标角色当前授权版本（role-resource-permission/list 响应的 grantVersion）。 */
    private static long grantVersion() {
        return postForData(gateway() + "/api/access/role-resource-permission/list", adminToken, JSON.createObjectNode()
            .putNull("domainCode").put("roleTypeCode", ROLE_TYPE).put("roleExternalId", ROLE_EXTERNAL_ID).put("includeChildren", false))
            .path("grantVersion").asLong();
    }

    @Test
    @Order(6)
    @DisplayName("⑥ 授权响应起 30 秒内轮询至真实成功：信封 200 + Gateway 身份回显；参数非法仍 30001")
    void step6_targetUserAllowedAfterGrant() throws IOException {
        long deadline = grantResponseAtNanos + STALE_WINDOW.toNanos();
        JsonNode successEnvelope = null;
        IOException lastError = null;
        while (System.nanoTime() < deadline) {
            try {
                EnvelopeResult r = postEnvelope(gateway() + TARGET_API_PATH, targetToken, "{\"name\":\"E2E\"}");
                if (r.status() == 200) {
                    assertThat(System.nanoTime())
                        .as("授权生效响应必须在 30 秒窗口内到达")
                        .isLessThanOrEqualTo(deadline);
                    successEnvelope = parseEnvelope(r);
                    break;
                }
                assertThat(r.status() == 403 || r.status() == 503)
                    .as("授权生效等待期只允许 403（陈旧拒绝）或 503（回源瞬时失败），实际 " + r.status())
                    .isTrue();
            } catch (IOException e) {
                lastError = e;
            }
            sleepQuiet(1000);
        }
        final IOException finalLastError = lastError;
        assertThat(successEnvelope)
            .withFailMessage(() -> "授权必须在 30 秒陈旧窗口内真实生效（最后错误：" + finalLastError + "）")
            .isNotNull();

        // 信封级成功：code=200 + 问候语 + Gateway 注入身份回显（请求真实穿过 Gateway 到达业务服务）
        assertThat(successEnvelope.path("code").asInt())
            .as("example 接口必须信封 code=200，响应：" + successEnvelope).isEqualTo(200);
        JsonNode data = successEnvelope.path("data");
        assertThat(data.path("greeting").asText())
            .as("必须返回业务问候语，响应：" + successEnvelope).isEqualTo("hello, E2E");
        assertThat(data.path("userId").asLong())
            .as("身份回显必须是 Gateway 注入的目标用户 ID（X-User-Id），响应：" + successEnvelope)
            .isEqualTo(targetUserId);
        assertThat(data.path("tenantId").asText())
            .as("身份回显必须是 Gateway 注入的租户 ID（X-Tenant-Id）").isEqualTo(TENANT_ID);

        // 授权放行后业务参数校验仍生效：name 空白 → HTTP 200 + 信封 code=30001（example 业务域错误码段）
        EnvelopeResult invalid = postEnvelope(gateway() + TARGET_API_PATH, targetToken, "{\"name\":\"  \"}");
        assertThat(invalid.status()).as("参数非法为业务错误，HTTP 仍须 200").isEqualTo(200);
        assertThat(parseEnvelope(invalid).path("code").asInt())
            .as("参数非法必须映射为 example 业务域错误码 30001").isEqualTo(30001);

        // 身份信任链：绕过 Gateway 直连 example 携伪造身份头 → 验签拒绝信封 code=30003
        // （GatewaySignatureFilter 只持公钥，无有效凭据一律 fail-closed）
        EnvelopeResult forged = postEnvelope(
            "http://localhost:" + exampleService.port() + "/api/example/demo/hello",
            null, "{\"name\":\"E2E\"}",
            Map.of("X-User-Id", String.valueOf(targetUserId), "X-Tenant-Id", TENANT_ID));
        assertThat(forged.status()).as("伪造身份头为业务错误，HTTP 仍须 200").isEqualTo(200);
        assertThat(parseEnvelope(forged).path("code").asInt())
            .as("直连伪造身份头必须被验签拒绝（30003）").isEqualTo(30003);
    }

    @Test
    @Order(7)
    @DisplayName("⑦ T-PERM-070 凭证认证链：签发→经 Gateway M2M 认证通过→半头 401/错凭证 403/"
        + "管理端点不被旁路→停用后 403（20067）")
    void step7_serviceCredentialM2mAuthChain() throws IOException {
        // 前置：example-service 已由 @BeforeAll 种 service_config 注册（status=1）
        // ① 管理面签发凭证（bootstrap 固定图含 service-credential/*；admin 持 SERVICE:MANAGE）
        JsonNode issued = postForData(gateway() + "/api/access/service-credential/create", adminToken,
            JSON.createObjectNode().put("serviceCode", "example-service"));
        String credentialId = issued.path("credentialId").asText();
        String plainSecret = issued.path("secret").asText();
        assertThat(credentialId).as("签发必须回显 credentialId（sc- 前缀）").startsWith("sc-");
        assertThat(plainSecret).as("明文 secret 仅签发响应回显一次（sk- 前缀）").startsWith("sk-");

        Map<String, String> credentialHeaders = Map.of(
            "X-Credential-Id", credentialId, "X-Credential-Secret", plainSecret);
        String fullSyncUrl = gateway() + "/api/access/resource-entity/full-sync";

        // ② 完整凭证头（无 Bearer）经 Gateway 调 M2M 白名单端点：认证链通过——到达业务层
        //（空 body 的参数校验/类型面拒绝均为业务响应，关键断言=非 401 非 403 认证拒绝）
        EnvelopeResult viaCredential = postEnvelope(fullSyncUrl, null, "{}", credentialHeaders);
        assertThat(viaCredential.status())
            .as("凭证经 Gateway M2M 放行链必须通过认证（401/403=认证失败，实际响应：" + viaCredential.rawBody() + "）")
            .isNotIn(401, 403);

        // ②b 真实同步业务成功（验收第 9 条「经 Gateway 两步同步链路成功」的完整兑现，
        // 2026-09-20 拍板补全）：为 example-service 建自有 SYNC 类型（类型级所有权门禁
        // 前置——resourceTypeCode 须声明 managedMode=SYNC + syncSourceService=凭证绑定服务），
        // 再以凭证真实 UPSERT 一条资源断言信封成功——锁「凭证形态下 scope 解析/类型所有权
        // 门禁在 SERVICE 上下文（凭证行派生）下的真实行为」。类型 fixture 为 T-PERM-071
        // manifest 两步同步 E2E 的前置基建，本卡建可直接复用。
        JsonNode typeCreated = postForData(gateway() + "/api/access/type-definition/create", adminToken,
            JSON.createObjectNode()
                .put("typeKey", "resource_type")
                .put("typeCode", "E2E_CRED_RES")
                .put("name", "E2E 凭证同步演示类型")
                .put("managedMode", "SYNC")
                .put("syncSourceService", "example-service"));
        long fixtureTypeId = typeCreated.path("id").asLong();
        assertThat(fixtureTypeId)
            .as("SYNC 类型 fixture 必须创建成功，响应：" + typeCreated).isPositive();

        String syncUrl = gateway() + "/api/access/resource-entity/sync";
        tools.jackson.databind.node.ObjectNode syncBody = JSON.createObjectNode()
            .put("operation", "UPSERT")
            .put("resourceTypeCode", "E2E_CRED_RES")
            .put("resourceCode", "e2e-cred-item-1")
            .put("codeType", "default")
            .put("name", "E2E 凭证同步资源")
            .put("status", 1)
            .put("sourceService", "example-service")
            .put("sourceEntityType", "e2e_cred_res")
            .put("sourceEntityId", "e2e-cred-item-1");
        syncBody.set("syncVersion", JSON.createObjectNode()
            .put("occurredAt", "2026-09-20T12:00:00.000")
            .put("sequenceNo", 1));
        EnvelopeResult realSync = postEnvelope(syncUrl, null, syncBody.toString(), credentialHeaders);
        assertThat(realSync.status()).as("凭证真实同步必须 HTTP 200，实际：" + realSync.rawBody()).isEqualTo(200);
        assertThat(parseEnvelope(realSync).path("code").asInt())
            .as("凭证真实同步必须信封 code=200（类型所有权门禁在凭证派生 SERVICE 上下文下通过），响应：" + realSync.rawBody())
            .isEqualTo(200);

        // ②c 凭证 DELETE 同步资源（幂等软删成功信封）——同时为清理段扫清类型删除守卫
        //（T-PERM-056：类型下有效资源行不可删——SYNC 类型资源行仅能经同步通道软删）
        tools.jackson.databind.node.ObjectNode deleteBody = JSON.createObjectNode()
            .put("operation", "DELETE")
            .put("resourceTypeCode", "E2E_CRED_RES")
            .put("resourceCode", "e2e-cred-item-1")
            .put("codeType", "default")
            .put("sourceService", "example-service")
            .put("sourceEntityType", "e2e_cred_res")
            .put("sourceEntityId", "e2e-cred-item-1");
        deleteBody.set("syncVersion", JSON.createObjectNode()
            .put("occurredAt", "2026-09-20T12:00:01.000")
            .put("sequenceNo", 2));
        EnvelopeResult realDelete = postEnvelope(syncUrl, null, deleteBody.toString(), credentialHeaders);
        assertThat(parseEnvelope(realDelete).path("code").asInt())
            .as("凭证 DELETE 同步必须信封 code=200，响应：" + realDelete.rawBody()).isEqualTo(200);

        // ③ 半头（缺 secret）→ 不被 M2M 识别 → AuthTokenFilter 401
        EnvelopeResult half = postEnvelope(fullSyncUrl, null, "{}",
            Map.of("X-Credential-Id", credentialId));
        assertThat(half.status()).as("半头凭证请求必须 401（Gateway 不识别，回落用户认证）").isEqualTo(401);

        // ④ 错 secret（完整头）→ M2M 识别透传 → 服务端仲裁器 403（20065，禁止降级）
        EnvelopeResult wrongSecret = postEnvelope(fullSyncUrl, null, "{}",
            Map.of("X-Credential-Id", credentialId, "X-Credential-Secret", "sk-wrong-secret"));
        assertThat(wrongSecret.status()).as("错误凭证必须 403").isEqualTo(403);
        assertThat(wrongSecret.rawBody()).as("403 body 必须携带细分码 20065").contains("20065");

        // ⑤ 完整凭证头调管理端点（非 M2M 白名单）→ 不 skipAuth → 401（管理端点不被凭证旁路）
        EnvelopeResult manageViaCredential = postEnvelope(
            gateway() + "/api/access/service-credential/list", null, "{}", credentialHeaders);
        assertThat(manageViaCredential.status()).as("凭证不得旁路管理端点（白名单外 401）").isEqualTo(401);

        // ⑥ 停用凭证（轮换收尾语义）→ 同凭证再调 M2M 端点 403（20067）
        JsonNode updated = postForData(gateway() + "/api/access/service-credential/update", adminToken,
            JSON.createObjectNode().put("id", issued.path("id").asLong()).put("status", 0));
        assertThat(updated.path("status").asInt()).as("停用后回读 status=0").isZero();
        EnvelopeResult disabled = postEnvelope(fullSyncUrl, null, "{}", credentialHeaders);
        assertThat(disabled.status()).as("停用凭证必须立即失效 403").isEqualTo(403);
        assertThat(disabled.rawBody()).as("停用细分码 20067").contains("20067");

        // ⑦ 清理：删除凭证与类型 fixture（类型删除级联清资源行；本用例自清理，幂等重复跑不堆积）
        postForData(gateway() + "/api/access/service-credential/remove", adminToken,
            JSON.createObjectNode().put("id", issued.path("id").asLong()));
        postForData(gateway() + "/api/access/type-definition/remove", adminToken,
            JSON.createObjectNode().set("ids", JSON.createArrayNode().add(fixtureTypeId)));
    }

    @Test
    @Order(8)
    @DisplayName("⑧ 撤销与恢复（T-ACCESS-053 接入主线闭环）：removes 撤销→30 秒内 403→重授→30 秒内 200")
    void step8_revokeAndRestoreGrant() throws IOException {
        // ① 撤销：授权页唯一删除语义=apply-grant-plan 的 removes 段（removes 旧写入口已物理删除）
        var revokePlan = JSON.createObjectNode();
        revokePlan.putNull("creates");
        revokePlan.putNull("updates");
        revokePlan.set("removes", JSON.createArrayNode().add(grantPermissionId));
        var revokeReq = JSON.createObjectNode();
        revokeReq.putNull("domainCode");
        revokeReq.put("roleTypeCode", ROLE_TYPE);
        revokeReq.put("roleExternalId", ROLE_EXTERNAL_ID);
        revokeReq.set("plan", revokePlan);
        // 另一位管理员此刻打开的授权页读到的版本：撤销提交后即陈旧
        long versionSeenByStalePage = grantVersion();
        applyGrantPlan(revokeReq);
        long revokeResponseAtNanos = System.nanoTime();

        // ② 撤权生效受与授权相同的 30 秒陈旧窗口约束：轮询回 403（令牌仍有效，非 401；
        //    等待期 200=陈旧放行、503=回源瞬时失败，与 ⑥ 等待期口径对称）
        awaitEnvelopeStatus(gateway() + TARGET_API_PATH, targetToken, "{\"name\":\"E2E\"}",
            revokeResponseAtNanos, 403, status -> status == 200 || status == 503,
            "撤销授权后必须在 30 秒陈旧窗口内回到 403");

        // ③ 陈旧授权页提交恢复授权：期望版本仍是撤销前的旧值，须明确拒绝（GRANT_VERSION_CONFLICT=20082）
        //    且不产生授权行——否则下一步重授会撞唯一键（20033）
        var stalePageReq = grantAccessRequest().put("expectedGrantVersion", versionSeenByStalePage);
        assertThat(parseEnvelope(postEnvelope(gateway() + "/api/access/role-resource-permission/apply-grant-plan",
            adminToken, stalePageReq.toString())).path("code").asInt())
            .as("基于陈旧授权版本的提交必须以 GRANT_VERSION_CONFLICT 拒绝").isEqualTo(20082);

        // ④ 恢复：重授同一键（与 ⑤ 首授完全同款请求——撤销是软删，重授即新建行）
        JsonNode restoredItems = grantApiAccessOnce();

        // ⑤ 再次轮询回 200 并断言身份回显（恢复语义=与首次授权同口径）
        JsonNode restored = awaitEnvelopeStatus(gateway() + TARGET_API_PATH, targetToken,
            "{\"name\":\"E2E\"}", grantResponseAtNanos, 200, status -> status == 403 || status == 503,
            "恢复授权后必须在 30 秒陈旧窗口内回到 200");
        assertThat(restored.path("code").asInt())
            .as("恢复后信封 code 必须 200，响应：" + restored).isEqualTo(200);
        assertThat(restored.path("data").path("userId").asLong())
            .as("恢复后身份回显仍须是 Gateway 注入的目标用户 ID").isEqualTo(targetUserId);
        assertThat(restoredItems.isArray() && restoredItems.size() == 1)
            .as("恢复授权必须重新产生恰好一条授权记录").isTrue();
    }

    @Test
    @Order(9)
    @DisplayName("租户停用立即压过热快照；恢复只接受新用户会话，有效服务凭证恢复，旧 OAuth2 链不复活")
    void tenantLifecycleBlocksAllCredentialChannels() throws IOException {
        String operator=E2eTenantSupport.platformLogin(gateway(),BOOTSTRAP_ADMIN_PASSWORD,ExampleProtectedApiE2EIT::readCaptchaFromRedis);
        assertThat(postEnvelope(gateway()+"/api/access/tenant/page",adminToken,"{}").status()).isEqualTo(401);
        assertThat(postEnvelope(gateway()+"/api/access/auth/userinfo",operator,"{}").status()).isEqualTo(401);
        assertThat(postEnvelope(gateway()+TARGET_API_PATH,targetToken,"{\"name\":\"warm\"}").status()).isEqualTo(200);
        JsonNode issued=postForData(gateway()+"/api/access/service-credential/create",adminToken,JSON.createObjectNode().put("serviceCode","example-service"));
        Map<String,String> headers=Map.of("X-Credential-Id",issued.path("credentialId").asText(),"X-Credential-Secret",issued.path("secret").asText());
        String check=JSON.createObjectNode().put("subjectTypeCode","LOCAL_USER").put("subjectExternalId",String.valueOf(targetUserId))
            .put("resourceTypeCode","EXAMPLE").put("resourceCode",TARGET_REPORT_CODE).put("operationCode","VIEW").toString();
        assertThat(parseEnvelope(postEnvelope(gateway()+"/api/access/auth/check",null,check,headers)).path("code").asInt()).isEqualTo(200);
        postForData(gateway()+"/api/access/oauth2/client/create",adminToken,JSON.createObjectNode()
            .put("clientId","e2e-lifecycle-client").put("clientName","Lifecycle").put("clientSecret","E2e-Client-secret123!")
            .put("grantTypes","authorization_code,refresh_token").put("redirectUris","http://localhost/callback"));
        JsonNode code=postForData(gateway()+"/api/access/auth/oauth2/authorize",targetToken,JSON.createObjectNode()
            .put("clientId","e2e-lifecycle-client").put("responseType","code").put("redirectUri","http://localhost/callback"));
        JsonNode tokens=postForData(gateway()+"/api/access/auth/oauth2/token",null,JSON.createObjectNode()
            .put("grantType","authorization_code").put("clientId","e2e-lifecycle-client").put("clientSecret","E2e-Client-secret123!")
            .put("code",code.path("code").asText()).put("redirectUri","http://localhost/callback"));
        assertThat(postEnvelope(gateway()+"/api/access/auth/oauth2/userinfo",tokens.path("accessToken").asText(),"{}").status()).isEqualTo(200);
        postForData(gateway()+"/api/access/tenant/update-status",operator,JSON.createObjectNode().put("id",1).put("status",0));
        // 不等待权限缓存过期；紧随停用成功响应的新请求必须被拒绝。
        assertThat(postEnvelope(gateway()+TARGET_API_PATH,targetToken,"{\"name\":\"blocked\"}").status()).isEqualTo(403);
        assertThat(postEnvelope(gateway()+"/api/access/auth/check",null,check,headers).status()).isEqualTo(403);
        postForData(gateway()+"/api/access/tenant/update-status",operator,JSON.createObjectNode().put("id",1).put("status",1));
        assertThat(postEnvelope(gateway()+TARGET_API_PATH,targetToken,"{\"name\":\"old\"}").status()).isEqualTo(401);
        assertThat(postEnvelope(gateway()+"/api/access/auth/oauth2/userinfo",tokens.path("accessToken").asText(),"{}").status()).isEqualTo(401);
        assertThat(postEnvelope(gateway()+"/api/access/auth/oauth2/refresh",null,JSON.createObjectNode()
            .put("clientId","e2e-lifecycle-client").put("refreshToken",tokens.path("refreshToken").asText()).toString()).status()).isEqualTo(401);
        assertThat(parseEnvelope(postEnvelope(gateway()+"/api/access/auth/check",null,check,headers)).path("code").asInt()).isEqualTo(200);
        String fresh=realLogin(TARGET_USERNAME,"E2e-Customer-Changed123!");
        assertThat(postEnvelope(gateway()+TARGET_API_PATH,fresh,"{\"name\":\"fresh\"}").status()).isEqualTo(200);
        assertThat(postEnvelope(gateway()+TARGET_API_PATH,targetToken,"{\"name\":\"old-again\"}").status()).isEqualTo(401);
    }

    @Test
    @Order(10)
    @DisplayName("T-ACCESS-097：两租户同名 OAuth2 客户端并存，兑换链按凭据租户隔离不误绑")
    void sameClientIdAcrossTenants_isolatedAndExchangeBindsByTenant() throws IOException {
        // Order(9) 停用又恢复租户 1：停用前签发的 adminToken 已被即时门禁吊销，重新登录
        adminToken = realLogin("admin", BOOTSTRAP_ADMIN_PASSWORD);
        // 平台运营开第二租户（产品链路：tenant/create → 首登改密 → 重登），与租户 1 共用同名客户端标识
        String operator=E2eTenantSupport.platformLogin(gateway(),BOOTSTRAP_ADMIN_PASSWORD,ExampleProtectedApiE2EIT::readCaptchaFromRedis);
        String secondCode="e2e-oauth2-dup";
        JsonNode opened=postForData(gateway()+"/api/access/tenant/create",operator,JSON.createObjectNode()
            .put("code",secondCode).put("name","OAuth2 同名隔离"));
        JsonNode first=E2eTenantSupport.login(gateway(),secondCode,"admin",
            opened.path("initialPassword").asText(),ExampleProtectedApiE2EIT::readCaptchaFromRedis);
        postForData(gateway()+"/api/access/user/reset-password",first.path("accessToken").asText(),
            JSON.createObjectNode().put("userId",first.path("userId").asLong()).put("newPassword","E2e-Dup-Admin-2026!"));
        String secondAdmin=E2eTenantSupport.login(gateway(),secondCode,"admin","E2e-Dup-Admin-2026!",
            ExampleProtectedApiE2EIT::readCaptchaFromRedis).path("accessToken").asText();

        String shared="e2e-shared-client";
        // 租户 2 先占用同名标识（统一模板 admin 持 ADMIN_OAUTH2_CLIENT:CREATE）
        postForData(gateway()+"/api/access/oauth2/client/create",secondAdmin,JSON.createObjectNode()
            .put("clientId",shared).put("clientName","租户二同名客户端").put("clientSecret","E2e-Dup-Secret-2026!")
            .put("grantTypes","authorization_code,refresh_token").put("redirectUris","http://localhost/callback"));
        // 租户 1 注册同名 → 必须成功（旧全局唯一 DDL 下 insert 冲突 500，本步即红）
        postForData(gateway()+"/api/access/oauth2/client/create",adminToken,JSON.createObjectNode()
            .put("clientId",shared).put("clientName","租户一同名客户端").put("clientSecret","E2e-Own-Secret-2026!")
            .put("grantTypes","authorization_code,refresh_token").put("redirectUris","http://localhost/callback"));

        // 租户 1 用户签发授权码（Order(9) 后旧会话已失效，重新登录）
        String target=realLogin(TARGET_USERNAME,"E2e-Customer-Changed123!");
        JsonNode code=postForData(gateway()+"/api/access/auth/oauth2/authorize",target,JSON.createObjectNode()
            .put("clientId",shared).put("responseType","code").put("redirectUri","http://localhost/callback"));

        // 租户 2 的 secret 兑租户 1 的码 → 拒绝：按授权码租户选中租户 1 行，secret 不匹配
        // （信封非 200；跨租户同名互不可见、不误绑）
        EnvelopeResult cross=postEnvelope(gateway()+"/api/access/auth/oauth2/token",null,JSON.createObjectNode()
            .put("grantType","authorization_code").put("clientId",shared).put("clientSecret","E2e-Dup-Secret-2026!")
            .put("code",code.path("code").asText()).put("redirectUri","http://localhost/callback").toString());
        assertThat(parseEnvelope(cross).path("code").asInt())
            .as("他租户同名 secret 兑换必须拒绝，响应：%s",cross.rawBody()).isNotEqualTo(200);

        // 租户 1 自身 secret 兑同一码 → 成功（预读定位租户后再校验 secret，
        // secret 错误不消费授权码——原码可继续兑换）
        JsonNode tokens=postForData(gateway()+"/api/access/auth/oauth2/token",null,JSON.createObjectNode()
            .put("grantType","authorization_code").put("clientId",shared).put("clientSecret","E2e-Own-Secret-2026!")
            .put("code",code.path("code").asText()).put("redirectUri","http://localhost/callback"));
        assertThat(postEnvelope(gateway()+"/api/access/auth/oauth2/userinfo",
            tokens.path("accessToken").asText(),"{}").status()).isEqualTo(200);
    }

    /**
     * 30 秒陈旧窗口内轮询目标接口直至出现期望状态并返回该次响应信封；窗口内的其余状态
     * 须落在容忍集（撤销向容忍 200=陈旧放行/503=回源瞬时失败，恢复向容忍 403/503），
     * 容忍集外的状态（如 401/500）立即失败，窗口耗尽亦失败。与 ⑥ 内联轮询同口径。
     */
    private static JsonNode awaitEnvelopeStatus(String url, String bearerToken, String body,
                                                long startNanos, int expectedStatus,
                                                IntPredicate tolerated,
                                                String failMessage) throws IOException {
        long deadline = startNanos + STALE_WINDOW.toNanos();
        IOException lastError = null;
        while (System.nanoTime() < deadline) {
            try {
                EnvelopeResult r = postEnvelope(url, bearerToken, body);
                if (r.status() == expectedStatus) {
                    assertThat(System.nanoTime())
                        .as("状态翻转必须在 30 秒窗口内到达").isLessThanOrEqualTo(deadline);
                    return parseEnvelope(r);
                }
                assertThat(tolerated.test(r.status()))
                    .as(failMessage + "（等待期状态 " + r.status() + " 超出容忍集，响应：" + r.rawBody() + "）")
                    .isTrue();
            } catch (IOException e) {
                lastError = e;
            }
            sleepQuiet(1000);
        }
        throw new AssertionError(failMessage + "（30 秒窗口耗尽，最后错误：" + lastError + "）");
    }

    // ------------------------------------------------------------------
    // 子进程服务管理
    // ------------------------------------------------------------------

    private static List<String> accessServiceArgs(int port) {
        return List.of(
            "--server.port=" + port,
            // T-PERM-094：access-service 引入 actuator 后管理端口默认固定 9101，
            // 并发 E2E/本机 dev 服务会冲突——子进程随机分配（就绪探针走业务端点，不探管理端口）
            "--management.server.port=0",
            "--spring.datasource.url=" + postgres.getJdbcUrl() + "?stringtype=unspecified",
            "--spring.datasource.username=" + postgres.getUsername(),
            "--spring.datasource.password=" + postgres.getPassword(),
            "--spring.data.redis.host=" + redis.getHost(),
            "--spring.data.redis.port=" + redis.getMappedPort(6379),
            "--spring.data.redis.password=" + REDIS_PASSWORD,
            "--spring.config.import=optional:classpath:/e2e-nope.yml",
            "--spring.cloud.nacos.config.enabled=false",
            "--spring.cloud.nacos.config.import-check.enabled=false",
            "--spring.cloud.nacos.discovery.enabled=false",
            "--accessmesh.sync.scheduler.enabled=false",
            "--spring.cloud.gateway.server.webflux.enabled=false",
            "--spring.autoconfigure.exclude=org.springframework.cloud.gateway.config.GatewayRedisAutoConfiguration,"
                + "org.springframework.cloud.gateway.config.GatewayClassPathWarningAutoConfiguration,"
                + "org.springframework.cloud.gateway.discovery.GatewayDiscoveryClientAutoConfiguration,"
                + "org.springframework.cloud.gateway.config.SimpleUrlHandlerMappingGlobalCorsAutoConfiguration,"
                + "org.springframework.cloud.gateway.config.GatewayReactiveLoadBalancerClientAutoConfiguration,"
                + "org.springframework.cloud.gateway.config.GatewayReactiveOAuth2AutoConfiguration,"
                + "org.springframework.cloud.gateway.config.LocalResponseCacheAutoConfiguration,"
                + "org.springframework.cloud.gateway.config.GatewayNoLoadBalancerClientAutoConfiguration,"
                + "org.springframework.cloud.gateway.config.GatewayMetricsAutoConfiguration,"
                + "org.springframework.cloud.gateway.config.GatewayResilience4JCircuitBreakerAutoConfiguration,"
                + "cn.dev33.satoken.reactor.spring.SaTokenContextRegister",
                        "--perm.client.enabled=false");
    }

    private static Map<String, String> accessServiceEnv() {
        return Map.of(
            "ACCESS_PLATFORM_BOOTSTRAP_ENABLED", "true",
            "ACCESS_PLATFORM_ADMIN_PASSWORD", BOOTSTRAP_ADMIN_PASSWORD,
            "JWT_SECRET_KEY", JWT_SECRET,
            "ACCESSMESH_SIGNATURE_PUBLIC_KEYS", IDENTITY_KEYS.publicKeys(),
            "PERM_INTERNAL_SECRET", INTERNAL_SECRET,
            // 标准 OAuth2/OIDC 协议面（T-ACCESS-183）：对外地址与 RS256 签名密钥无默认值，缺失即 access-service 启动失败
            "ACCESS_OAUTH2_PUBLIC_BASE_URL", E2eOAuth2SigningKeys.PUBLIC_BASE_URL,
            "ACCESS_OAUTH2_SIGNING_ACTIVE_KID", OAUTH2_KEYS.keyId,
            "ACCESS_OAUTH2_SIGNING_KEYS", OAUTH2_KEYS.signingKeys());
    }

    /**
     * example-service 子进程启动参数。共享类路径（gateway 测试类路径）带入了 gateway /
     * access-service 依赖树的自动配置：Gateway 系（本服务不是网关）、Redisson（无 Redis 消费）
     * 须显式排除；Flyway 同属类路径传染（e2e 为建 access 库引入的 flyway-core 让自动配置生效，
     * example 库不归 Flyway 管），以开关关闭。JDBC/MyBatis 使用独立 example 数据库，与生产装配保持一致。
     * 本服务自身 application.yml 已关缓存装配（accessmesh.cache.enabled=false，caffeine 为 common optional 依赖）。
     */
    private static List<String> exampleServiceArgs(int port) {
        return List.of(
            "--spring.main.web-application-type=servlet",
            "--server.port=" + port,
            "--management.server.port=0",
            "--spring.flyway.enabled=false",
            "--spring.config.import=optional:classpath:/e2e-nope.yml",
            "--spring.cloud.nacos.config.enabled=false",
            "--spring.cloud.nacos.config.import-check.enabled=false",
            "--spring.cloud.nacos.discovery.enabled=false",
            "--spring.cloud.gateway.server.webflux.enabled=false",
            "--spring.autoconfigure.exclude=org.springframework.cloud.gateway.config.GatewayRedisAutoConfiguration,"
                + "org.springframework.cloud.gateway.config.GatewayClassPathWarningAutoConfiguration,"
                + "org.springframework.cloud.gateway.discovery.GatewayDiscoveryClientAutoConfiguration,"
                + "org.springframework.cloud.gateway.config.SimpleUrlHandlerMappingGlobalCorsAutoConfiguration,"
                + "org.springframework.cloud.gateway.config.GatewayReactiveLoadBalancerClientAutoConfiguration,"
                + "org.springframework.cloud.gateway.config.GatewayReactiveOAuth2AutoConfiguration,"
                + "org.springframework.cloud.gateway.config.LocalResponseCacheAutoConfiguration,"
                + "org.springframework.cloud.gateway.config.GatewayNoLoadBalancerClientAutoConfiguration,"
                + "org.springframework.cloud.gateway.config.GatewayMetricsAutoConfiguration,"
                + "org.springframework.cloud.gateway.config.GatewayResilience4JCircuitBreakerAutoConfiguration,"
                + "cn.dev33.satoken.reactor.spring.SaTokenContextRegister,"
                + "org.redisson.spring.starter.RedissonAutoConfigurationV4,"
                + "cn.ac.fage.accessmesh.common.cache.RedissonCacheAutoConfiguration," + E2eProcessSupport.LEAKED_SECURITY_AUTO_CONFIGURATIONS);
    }

    private static List<String> gatewayArgs(int port, int managementPort, int accessPort, int examplePort) {
        return List.of(
            "--spring.main.web-application-type=reactive",
            "--server.port=" + port,
            "--management.server.port=" + managementPort,
            "--spring.data.redis.host=" + redis.getHost(),
            "--spring.data.redis.port=" + redis.getMappedPort(6379),
            "--spring.data.redis.password=" + REDIS_PASSWORD,
            "--spring.config.import=optional:classpath:/e2e-nope.yml",
            "--spring.cloud.nacos.config.enabled=false",
            "--spring.cloud.nacos.config.import-check.enabled=false",
            "--spring.cloud.nacos.discovery.enabled=false",
            // The shared E2E classpath contains Tomcat; production Gateway uses Netty only.
            "--spring.autoconfigure.exclude=org.springframework.boot.tomcat.autoconfigure.reactive.TomcatReactiveWebServerAutoConfiguration,"
                + "org.springframework.boot.tomcat.autoconfigure.actuate.web.server.TomcatReactiveManagementContextAutoConfiguration,"
                + "org.redisson.spring.starter.RedissonAutoConfigurationV4,"
                + "cn.ac.fage.accessmesh.common.cache.RedissonCacheAutoConfiguration,"
                + "cn.dev33.satoken.spring.SaTokenContextRegister,"
                + "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
                + "org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration,"
                + "com.mybatisflex.spring.boot.v4.MybatisFlexAutoConfiguration," + E2eProcessSupport.LEAKED_SECURITY_AUTO_CONFIGURATIONS,
            // /example/** 路由的 lb://example-service 解析目标（免 Nacos 直连子进程）
            "--spring.cloud.discovery.client.simple.instances.access-service[0].uri=http://localhost:" + accessPort,
            "--spring.cloud.discovery.client.simple.instances.example-service[0].uri=http://localhost:" + examplePort,
            "--perm.client.enabled=false");
    }

    private static Map<String, String> gatewayEnv() {
        return Map.of(
            "ACCESSMESH_SIGNATURE_ACTIVE_KID", IDENTITY_KEYS.keyId,
            "ACCESSMESH_SIGNATURE_PRIVATE_KEY", IDENTITY_KEYS.privateKey(),
            "PERM_INTERNAL_SECRET", INTERNAL_SECRET);
    }

    /**
     * 以子进程启动一个服务并等待就绪端点返回 200。
     *
     * <p>类路径取当前测试 JVM 的 java.class.path 并过滤 test-classes；各服务生产 classes
     * 目录前置（application.yml 同名，须让本服务的配置优先命中）；example-service 就绪
     * 探针为其业务接口（无 actuator 依赖，无身份头时 BizException 映射 HTTP 200）。
     */
    private static ServiceHandle startService(String name, String mainClass, List<String> args,
                                              Map<String, String> env, URI readinessUrl,
                                              String prependClassesDir) throws Exception {
        if (!Files.exists(Path.of(ACCESS_SERVICE_CLASSES_DIR))) {
            throw new IllegalStateException("缺少 access-service 生产 classes（" + ACCESS_SERVICE_CLASSES_DIR
                + "）——请先构建上游模块（如 mvn -pl access-service -am install 或全量构建）");
        }
        if (!Files.exists(Path.of(EXAMPLE_SERVICE_CLASSES_DIR))) {
            throw new IllegalStateException("缺少 example-service 生产 classes（" + EXAMPLE_SERVICE_CLASSES_DIR
                + "）——请先构建上游模块（如 mvn -pl example-service -am install 或全量构建）");
        }
        String baseClasspath = filterOutTestClasses(System.getProperty("java.class.path"));
        String childClasspath = prependClassesDir != null
            ? prependClassesDir + java.io.File.pathSeparator + baseClasspath
            : baseClasspath;
        ServiceHandle handle = E2eProcessSupport.launch(name, mainClass, args, env, childClasspath);
        return E2eProcessSupport.readyOrDestroy(handle, () -> waitReady(name, readinessUrl, handle));
    }

    private static void waitReady(String name, URI url, ServiceHandle handle) throws InterruptedException {
        // /auth/captcha 与 example 就绪探针走 POST（example 探针带合法 name，无身份头 → 200）；
        // Gateway 管理端口 health 探针走 GET
        boolean postProbe = url.getPath().endsWith("/api/access/auth/captcha")
            || url.getPath().endsWith("/api/example/demo/hello");
        long deadline = System.nanoTime() + Duration.ofMinutes(4).toNanos();
        IOException lastError = null;
        while (System.nanoTime() < deadline) {
            if (!handle.process.isAlive()) {
                throw new IllegalStateException(name + " 子进程启动即退出（端口 " + handle.port + "），日志尾部：\n"
                    + handle.logTail());
            }
            try {
                HttpRequest.Builder builder = HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(5));
                if (postProbe) {
                    builder.header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{\"name\":\"probe\"}", StandardCharsets.UTF_8));
                } else {
                    builder.GET();
                }
                HttpResponse<String> response = HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() == 200) {
                    return;
                }
                lastError = new IOException("HTTP " + response.statusCode());
            } catch (IOException e) {
                lastError = e;
            }
            Thread.sleep(200);
        }
        handle.destroy();
        throw new IllegalStateException(name + " 就绪超时（最后错误：" + lastError + "），日志尾部：\n"
            + handle.logTail());
    }

    private static void waitAdminSeeded() throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofMinutes(2).toNanos();
        while (System.nanoTime() < deadline) {
            try (var conn = java.sql.DriverManager.getConnection(
                postgres.getJdbcUrl() + "?stringtype=unspecified", postgres.getUsername(), postgres.getPassword());
                 var st = conn.createStatement();
                 var rs = st.executeQuery(
                "SELECT count(*) FROM platform_account WHERE username = 'admin' AND delete_flag = 0")) {
                if (rs.next() && rs.getInt(1) == 1) {
                    long tenant = E2eTenantSupport.openTenant("http://localhost:" + accessService.port(),
                        BOOTSTRAP_ADMIN_PASSWORD,E2eTenantSupport.TENANT_CODE,BOOTSTRAP_ADMIN_PASSWORD,ExampleProtectedApiE2EIT::readCaptchaFromRedis);
                    assertThat(tenant).isEqualTo(1L);
                    return;
                }
            } catch (java.sql.SQLException e) {
                // 容器就绪瞬间连接抖动可容忍，下一轮重试
            }
            Thread.sleep(1000);
        }
        throw new IllegalStateException("平台初始管理员 2 分钟内未落库");
    }

    // ------------------------------------------------------------------
    // HTTP / Redis 辅助
    // ------------------------------------------------------------------

    private static String gateway() {
        return "http://localhost:" + gatewayService.port();
    }

    private static int postStatus(String url, String bearerToken, String body) throws IOException {
        EnvelopeResult r = postEnvelope(url, bearerToken, body);
        return r.status();
    }

    private record EnvelopeResult(int status, String rawBody) {}

    private static EnvelopeResult postEnvelope(String url, String bearerToken, String body) throws IOException {
        return postEnvelope(url, bearerToken, body, null);
    }

    private static EnvelopeResult postEnvelope(String url, String bearerToken, String body,
                                               Map<String, String> extraHeaders) throws IOException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(20))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (bearerToken != null) {
            builder.header("Authorization", "Bearer " + bearerToken);
        }
        if (extraHeaders != null) {
            extraHeaders.forEach(builder::header);
        }
        try {
            HttpResponse<String> response = HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            return new EnvelopeResult(response.statusCode(), response.body());
        } catch (HttpTimeoutException e) {
            throw new IOException("请求超时: " + url, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("请求被中断: " + url, e);
        }
    }

    private static JsonNode parseEnvelope(EnvelopeResult r) {
        try {
            return JSON.readTree(r.rawBody());
        } catch (tools.jackson.core.JacksonException e) {
            throw new IllegalStateException("响应不是合法 JSON：" + r.rawBody(), e);
        }
    }

    private static JsonNode postForData(String url, String bearerToken, JsonNode body) {
        return postForData(url, bearerToken, body, null);
    }

    /** POST + JSON Body（可附额外请求头，如内部同步通道的 X-Internal-Secret/X-Tenant-Id）；
     *  断言 HTTP 200 + 信封 code=200，返回 data 节点 */
    private static JsonNode postForData(String url, String bearerToken, JsonNode body,
                                        Map<String, String> extraHeaders) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(20))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8));
        if (bearerToken != null) {
            builder.header("Authorization", "Bearer " + bearerToken);
        }
        if (extraHeaders != null) {
            extraHeaders.forEach(builder::header);
        }
        String raw;
        try {
            HttpResponse<String> response = HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            raw = response.body();
            assertThat(response.statusCode()).as("管理链路 " + url + " 必须 HTTP 200，实际 " + response.statusCode()
                + "，响应：" + raw).isEqualTo(200);
        } catch (IOException e) {
            throw new IllegalStateException("管理链路请求失败: " + url, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("管理链路请求被中断: " + url, e);
        }
        JsonNode envelope;
        try {
            envelope = JSON.readTree(raw);
        } catch (tools.jackson.core.JacksonException e) {
            throw new IllegalStateException("响应不是合法 JSON: " + raw, e);
        }
        assertThat(envelope.path("code").asInt())
            .as("管理链路 " + url + " 信封 code 必须 200，响应：" + raw).isEqualTo(200);
        return envelope.path("data");
    }

    @Test
    @Order(11)
    void browserCookieAuthenticationPreservesBothRealmsAndTheBearerToolChannel() throws Exception {
        java.util.Map<String, String> cookies = new java.util.LinkedHashMap<>();
        java.util.Map<String, String> markers = new java.util.LinkedHashMap<>();
        for (String realm : java.util.List.of("auth", "platform-auth")) {
            String path = "/api/access/" + realm;
            JsonNode captcha = postForData(gateway() + path + "/captcha", null, JSON.createObjectNode());
            String captchaId = captcha.path("captchaId").asText();
            var body = JSON.createObjectNode().put("username", "admin").put("password", BOOTSTRAP_ADMIN_PASSWORD)
                .put("captchaId", captchaId).put("captchaCode", readCaptchaFromRedis(captchaId));
            if (realm.equals("auth")) body.put("tenantCode", E2eTenantSupport.TENANT_CODE);
            var response = browserPost(path + "/browser-login", body.toString(), null, String.join("; ", cookies.values()), null);
            assertThat(response.statusCode()).isEqualTo(200);
            JsonNode data = JSON.readTree(response.body()).path("data");
            assertThat(data.has("accessToken")).isFalse();
            markers.put(realm, data.path("sessionId").asText());
            assertThat(markers.get(realm)).hasSize(43);
            String cookie = response.headers().firstValue("Set-Cookie").orElseThrow();
            assertThat(cookie).contains("HttpOnly", "SameSite=Strict");
            cookies.put(realm, cookie.split(";", 2)[0]);
        }
        String both = String.join("; ", cookies.values());
        assertThat(browserPost("/api/access/user/page", "{}", markers.get("auth"), both, null).statusCode()).isEqualTo(200);
        assertThat(browserPost("/api/access/platform-auth/me", "{}", markers.get("platform-auth"), both, null).statusCode()).isEqualTo(200);
        assertThat(browserPost("/api/access/auth/userinfo", "{}", markers.get("auth"), both, adminToken).statusCode()).isEqualTo(400);
        assertThat(browserPost("/api/access/auth/userinfo", "{}", null, cookies.get("platform-auth"), adminToken).statusCode()).isEqualTo(200);
        var logout = browserPost("/api/access/auth/browser-logout", "{}", markers.get("auth"), both, null);
        assertThat(logout.statusCode()).isEqualTo(200);
        assertThat(logout.headers().allValues("Set-Cookie")).isEmpty();
        assertThat(browserPost("/api/access/platform-auth/me", "{}", markers.get("platform-auth"), both, null).statusCode()).isEqualTo(200);
        assertThat(browserPost("/api/access/auth/userinfo", "{}", markers.get("auth"), both, null).statusCode()).isBetween(400, 499);
    }

    private static HttpResponse<String> browserPost(String path, String body, String marker, String cookies, String bearer) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(gateway() + path)).timeout(Duration.ofSeconds(30))
            .header("Content-Type", "application/json").header("Origin", "http://127.0.0.1:8848")
            .header("X-AM-Browser-Request", "1").POST(HttpRequest.BodyPublishers.ofString(body));
        if (marker != null) request.header("X-AM-Session", marker);
        if (cookies != null && !cookies.isBlank()) request.header("Cookie", cookies);
        if (bearer != null) request.header("Authorization", "Bearer " + bearer);
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String realLogin(String username, String password) {
        JsonNode captcha = postForData(gateway() + "/api/access/auth/captcha", null, JSON.createObjectNode());
        String captchaId = captcha.path("captchaId").asText();
        assertThat(captchaId).as("验证码必须真实签发").isNotBlank();
        String code = readCaptchaFromRedis(captchaId);
        assertThat(code).as("Redis 必须存有验证码答案（真实签发链路）").isNotBlank();

        JsonNode login = postForData(gateway() + "/api/access/auth/login", null,
            JSON.createObjectNode()
                .put("tenantCode", E2eTenantSupport.TENANT_CODE)
                .put("username", username)
                .put("password", password)
                .put("captchaId", captchaId)
                .put("captchaCode", code)
                .put("clientId", CLIENT_ID));
        return E2eTenantSupport.finishForcedLogin(gateway(),login,username,ExampleProtectedApiE2EIT::readCaptchaFromRedis);
    }

    private static String readCaptchaFromRedis(String captchaId) {
        RedisURI uri = RedisURI.builder()
            .withHost(redis.getHost())
            .withPort(redis.getMappedPort(6379))
            .withPassword(REDIS_PASSWORD.toCharArray())
            .build();
        try (RedisClient client = RedisClient.create(uri);
             StatefulRedisConnection<String, String> connection = client.connect()) {
            return connection.sync().get("captcha:" + captchaId);
        }
    }

    // ------------------------------------------------------------------
    // T-ACCESS-176：CEL 条件在 Gateway 的本地求值与回源
    // ------------------------------------------------------------------

    /** 回环地址白名单（只引用 request.ip，可下发）：E2E 客户端与本机 Gateway 直连，来源必为回环地址。 */
    private static final String LOOPBACK_WHITELIST = "cidrMatch(request.ip, ['127.0.0.0/8', '::1/128'])";
    /** 不含回环地址的白名单：对 E2E 客户端恒不成立。 */
    private static final String FOREIGN_WHITELIST = "cidrMatch(request.ip, ['10.99.0.0/16'])";

    /** 一次目标接口请求，以及请求前后网关本地判定四态计数的增量。 */
    private record DecisionSample(int status, String rawBody, double allow, double fallback, double deny) {}

    private static double localDecisionCount(String decision) throws IOException, InterruptedException {
        HttpResponse<String> response = HTTP.send(HttpRequest.newBuilder(URI.create(
                "http://127.0.0.1:" + gatewayManagementPort
                    + "/actuator/metrics/gateway.perm.local-decision?tag=decision:" + decision))
            .timeout(Duration.ofSeconds(5)).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode())
            .as("读取网关本地判定指标必须成功，响应：" + response.body()).isEqualTo(200);
        return JSON.readTree(response.body()).path("measurements").get(0).path("value").asDouble();
    }

    private static DecisionSample sampleDecision(String token) throws IOException, InterruptedException {
        double allow = localDecisionCount("ALLOW");
        double fallback = localDecisionCount("FALLBACK");
        double deny = localDecisionCount("DENY");
        EnvelopeResult result = postEnvelope(gateway() + TARGET_API_PATH, token, "{\"name\":\"E2E\"}");
        return new DecisionSample(result.status(), result.rawBody(),
            localDecisionCount("ALLOW") - allow, localDecisionCount("FALLBACK") - fallback,
            localDecisionCount("DENY") - deny);
    }

    /**
     * 轮询到「这一次请求的结论正好来自 expectedDecision 本地判定」为止：授权或条件变更后网关快照
     * 有陈旧窗口，窗口内的请求结论还是旧快照的（放行 / 回源 / 拒绝），不能拿来判定求值路径。
     */
    private static DecisionSample awaitDecision(String token, int expectedStatus, String expectedDecision,
                                                String failMessage) throws Exception {
        long deadline = System.nanoTime() + STALE_WINDOW.toNanos();
        while (System.nanoTime() < deadline) {
            DecisionSample sample = sampleDecision(token);
            double expected = switch (expectedDecision) {
                case "ALLOW" -> sample.allow();
                case "FALLBACK" -> sample.fallback();
                default -> sample.deny();
            };
            if (sample.status() == expectedStatus && expected == 1.0) {
                return sample;
            }
            assertThat(sample.status() == 200 || sample.status() == 403 || sample.status() == 503)
                .as(failMessage + "（等待期状态 " + sample.status() + " 超出容忍集，响应：" + sample.rawBody() + "）")
                .isTrue();
            sleepQuiet(500);
        }
        throw new AssertionError(failMessage + "（30 秒陈旧窗口耗尽）");
    }

    /**
     * 改授权行的条件：conditionCode 非空 = 绑定公共条件，conditionCode 为空串 = 清除条件，
     * inlineExpression 非空 = 换绑内联条件（与空串 conditionCode 同传）。返回授权计划提交结果。
     */
    private static JsonNode updateGrantCondition(long permissionId, String conditionCode, String inlineExpression) {
        var update = JSON.createObjectNode().put("id", permissionId);
        if (conditionCode != null) {
            update.put("conditionCode", conditionCode);
        }
        if (inlineExpression != null) {
            update.set("inlineCondition", JSON.createObjectNode().put("expression", inlineExpression));
        }
        var plan = JSON.createObjectNode();
        plan.putNull("creates");
        plan.set("updates", JSON.createArrayNode().add(update));
        plan.putNull("removes");
        var req = JSON.createObjectNode();
        req.putNull("domainCode");
        req.put("roleTypeCode", ROLE_TYPE);
        req.put("roleExternalId", ROLE_EXTERNAL_ID);
        req.set("plan", plan);
        return applyGrantPlan(req);
    }

    @Test
    @Order(12)
    @DisplayName("T-ACCESS-176：可下发的公共条件与授权行内联 CEL 条件由 Gateway 本地求值，不可下发条件回源在线判定")
    void celConditionsAreEvaluatedByGatewayAndNonPushableFallBack() throws Exception {
        // Order(9) 停用租户后旧会话失效：目标用户重新登录
        String target = realLogin(TARGET_USERNAME, "E2e-Customer-Changed123!");
        long permissionId = 0;
        for (JsonNode item : postForData(gateway() + "/api/access/role-resource-permission/list", adminToken,
                JSON.createObjectNode().putNull("domainCode").put("roleTypeCode", ROLE_TYPE)
                    .put("roleExternalId", ROLE_EXTERNAL_ID).put("includeChildren", false)).path("items")) {
            if (TARGET_REPORT_CODE.equals(item.path("resourceCode").asText())
                && "VIEW".equals(item.path("operationCode").asText())) {
                permissionId = item.path("id").asLong();
            }
        }
        assertThat(permissionId).as("必须找到 ⑧ 恢复的 EXAMPLE:VIEW 授权行").isPositive();

        String conditionCode = "e2e-loopback-whitelist";
        postForData(gateway() + "/api/access/permission-condition/create", adminToken, JSON.createObjectNode()
            .put("code", conditionCode).put("name", "E2E 回环白名单")
            .put("expression", LOOPBACK_WHITELIST).put("enabled", true));

        // ① 公共条件（只引用 request.*，可下发）：Gateway 用共享 CEL 运行时本地求值通过 → 放行，不回源
        assertThat(updateGrantCondition(permissionId, conditionCode, null).path("items").toString())
            .contains(conditionCode);
        DecisionSample locallyAllowed = awaitDecision(target, 200, "ALLOW",
            "公共条件绑定后必须由 Gateway 本地求值放行");
        assertThat(locallyAllowed.fallback())
            .as("可下发条件本地求值通过的请求不得回源在线判定").isZero();

        // ② 同一条件改写为不含回环地址：本地求值不通过 → 403，同样不回源
        //    （拒绝原因是网关本地统一文案，不带在线判定的 reason）
        postForData(gateway() + "/api/access/permission-condition/update", adminToken, JSON.createObjectNode()
            .put("code", conditionCode).put("expression", FOREIGN_WHITELIST));
        DecisionSample locallyDenied = awaitDecision(target, 403, "DENY",
            "公共条件改写后必须由 Gateway 本地求值拒绝");
        assertThat(locallyDenied.fallback()).as("可下发条件本地求值不通过的请求不得回源").isZero();
        assertThat(locallyDenied.rawBody()).doesNotContain("CONDITION_NOT_MET");

        // ③ 授权行内联条件（可下发）：与公共条件同一套本地求值
        String inline = updateGrantCondition(permissionId, "", LOOPBACK_WHITELIST).path("items").toString();
        assertThat(inline).contains("inlineCondition").contains("cidrMatch(request.ip");
        assertThat(awaitDecision(target, 200, "ALLOW", "内联条件必须由 Gateway 本地求值放行").fallback())
            .isZero();

        // ④ 内联条件引用主体变量（不可下发）：Gateway 没有主体上下文，必须回源在线判定
        updateGrantCondition(permissionId, null, "subject.userId == " + targetUserId);
        assertThat(awaitDecision(target, 200, "FALLBACK", "不可下发条件必须回源在线判定").fallback())
            .as("不可下发条件的请求恰有一次在线回源").isEqualTo(1.0);

        // ⑤ 在线判定不通过：403 的原因是服务端在线判定的 reason 词表
        updateGrantCondition(permissionId, null, "subject.userId == " + (targetUserId + 1_000_000));
        DecisionSample remotelyDenied = awaitDecision(target, 403, "FALLBACK",
            "不可下发条件不通过时必须由在线判定拒绝");
        assertThat(remotelyDenied.rawBody())
            .as("在线判定拒绝须带 reason=CONDITION_NOT_MET，响应：" + remotelyDenied.rawBody())
            .contains("CONDITION_NOT_MET");

        // ⑥ 清除条件，授权行回到无条件
        updateGrantCondition(permissionId, "", null);
        awaitDecision(target, 200, "ALLOW", "清除条件后必须回到无条件放行");
    }

    @Test
    @Order(13)
    @DisplayName("T-ACCESS-180 网关内部身份凭证：路径两侧各自规范化后验签一致；凭据只对签发时的路径有效，密钥标识未登记即拒")
    void step13_gatewayCredentialIsBoundToTheSignedRequest() throws IOException {
        // ① 经 Gateway 的编码变体：网关按规范化路径签发、下游收到的是原始路径，两侧各自规范化后是同一条路径
        String token = realLogin(TARGET_USERNAME, "E2e-Customer-Changed123!");
        EnvelopeResult encoded = postEnvelope(gateway() + "/api/example/demo/%68ello", token, "{\"name\":\"E2E\"}");
        assertThat(parseEnvelope(encoded).path("code").asInt()).as("响应：%s", encoded.rawBody()).isEqualTo(200);

        // ② 模拟 Gateway 直连 example-service：按本接口的方法与路径签发的凭据被接受
        String directExample = "http://localhost:" + exampleService.port() + TARGET_API_PATH;
        EnvelopeResult bound = postEnvelope(directExample, null, "{\"name\":\"E2E\"}",
            IDENTITY_KEYS.signedHeaders(E2eGatewayIdentityKeys.EXAMPLE_SERVICE, String.valueOf(targetUserId), TENANT_ID, TARGET_API_METHOD, TARGET_API_PATH));
        assertThat(parseEnvelope(bound).path("code").asInt()).as("响应：%s", bound.rawBody()).isEqualTo(200);

        // ③ 同一身份签给另一条路径、或密钥标识未登记：验签拒绝信封 code=30003
        for (Map<String, String> headers : List.of(
                IDENTITY_KEYS.signedHeaders(E2eGatewayIdentityKeys.EXAMPLE_SERVICE, String.valueOf(targetUserId), TENANT_ID, TARGET_API_METHOD, "/api/example/report/view"),
                IDENTITY_KEYS.signedHeadersWithUnknownKeyId(E2eGatewayIdentityKeys.EXAMPLE_SERVICE, String.valueOf(targetUserId), TENANT_ID, TARGET_API_METHOD, TARGET_API_PATH))) {
            EnvelopeResult rejected = postEnvelope(directExample, null, "{\"name\":\"E2E\"}", headers);
            assertThat(rejected.status()).as("验签拒绝为业务错误，HTTP 仍须 200").isEqualTo(200);
            assertThat(parseEnvelope(rejected).path("code").asInt())
                .as("凭据与请求不符或密钥标识未登记必须被拒绝（30003），响应：%s", rejected.rawBody())
                .isEqualTo(30003);
        }
    }

    @Test
    @Order(14)
    @DisplayName("T-ACCESS-180 网关入口路径处理：上跳段在入口即被拒，先于白名单与接口准入")
    void step14_gatewayRejectsParentSegmentAtEntry() throws IOException {
        // 拒绝发生在入口的 Sa-Token 防火墙（WebFilter，先于网关过滤器链）：HTTP 200 + text/plain
        // 「非法请求：…」，不进入白名单、会话与准入，也不转发下游；
        // PathNormalizationFilter 的 400 是其后的第二层，防火墙关闭时才可达（单测锁定）
        for (String rawPath : List.of("/api/example/demo/../demo/hello",
            "/api/example/demo/%2E%2E/demo/hello")) {
            EnvelopeResult rejected = postEnvelope(gateway() + rawPath, null, "{\"name\":\"E2E\"}");
            assertThat(rejected.status()).as("路径 %s", rawPath).isEqualTo(200);
            assertThat(rejected.rawBody()).as("路径 %s", rawPath).startsWith("非法请求：");
        }
    }

    private static void sleepQuiet(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
