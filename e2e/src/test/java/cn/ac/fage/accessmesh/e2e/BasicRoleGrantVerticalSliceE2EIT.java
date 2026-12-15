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
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * BASIC_ROLE 授权垂直切片 E2E（T-ACCESS-021，里程碑 A 唯一产品验收链路）。
 *
 * <p>固定 8 步顺序（T-ACCESS-016 定稿，不可重排）：① 空库 bootstrap 首管理员真实登录 →
 * ② 创建目标用户与空权限 BASIC_ROLE 并分配 → ③ 为 POST /api/access/role/my-info 真实创建
 * API 映射（bootstrap 仅预建资源未建映射）→ ④ 目标用户实测 403（授权前拒绝真实执行）→
 * ⑤ 授权（IT 轨经 apply-grant-plan——与授权页同一唯一写入口、同构请求体；授权页 GUI 场景
 * 由受控 runbook 另行覆盖）→ ⑥ 实测 200（30 秒陈旧窗口内轮询）→ ⑦ 重启 access-service
 * 与 Gateway（无人工改 DB/Redis）后仍 200 → ⑧ 撤权后 30 秒内恢复 403（自撤权响应单调计时）。
 * 「权限服务不可用 → Gateway 503 fail-closed」与步骤⑦合并执行：停机断言 503 后重启再断言 200。
 *
 * <p><b>追加验收</b>（排在固定 8 步之后，不改变其顺序）：操作覆盖传播跨服务链路（T-ACCESS-172 蕴含边，
 * T-ACCESS-174 移交）——角色仅持覆盖方授权 {@code ORG:MANAGE_MEMBER}（类型级），先将目标接口准入要求改为
 * {@code ORG:MANAGE_MEMBER} 验证 403 → 200（证明 Gateway 已加载新授权），再改为被覆盖操作 {@code ORG:VIEW_POSITION}
 * 验证 200 → 403（证明新快照下未加边前真实拒绝，消除与步骤⑧ 403 的不可观测区间）→ 经 {@code implication/add} 新增
 * {@code MANAGE_MEMBER → VIEW_POSITION} 后 30 秒窗口内放行 → 经 {@code implication/remove} 移除后
 * 30 秒窗口内恢复拒绝。放行前后角色的授权行不增不减，证明放行来自操作蕴含闭包而不是新增的授权行。
 *
 * <p><b>拓扑</b>：PG/Redis 为 Testcontainers；access-service 与 Gateway 以<b>子进程</b>（独立 JVM、
 * 固定随机端口）从本测试的 java.class.path 启动——重启即 kill 后重新 spawn，语义等同真实服务
 * 重启，无静态状态残留（2026-08-24 用户决策）。子进程类路径过滤掉 test-classes，仅携带生产
 * classes 与依赖；Gateway 路由与权限回源客户端经 SimpleDiscoveryClient 静态实例直连
 * access-service（免 Nacos，路由 predicates/filters/serviceCode 元数据不变），真实 Nacos
 * 由 compose 手动 runbook 段覆盖。
 *
 * <p><b>令牌契约</b>：所有令牌经真实 /auth/captcha + /auth/login（租户编码由开通链建立、
 * clientId 仅作登录失败留痕标签、目标用户使用 UserCreateResp.initialPassword）取得；验证码为真实签发与校验，仅答案由测试
 * 从 Redis 按 captchaId 只读取出（2026-08-24 用户决策，T-ACCESS-020 验收同款）。测试不直接
 * 签发或注入令牌，不旁路平台超管。
 *
 * <p>注意：本 IT 需在 maven（surefire/IDE 传递完整 java.class.path）下执行；
 * T-ACCESS-031 自 gateway 测试树迁入独立 e2e 模块（模块整轨即 E2E）——随 mvn test
 * 执行，日常全仓经 -DskipE2E=true 跳过（收口必跑）；{@code @Tag("testcontainers")}
 * 保留轨道标识（与各服务容器轨同词汇）。
 */
@Tag("testcontainers")
@Testcontainers(disabledWithoutDocker = true)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class BasicRoleGrantVerticalSliceE2EIT {

    // ------------------------------------------------------------------
    // 常量：固定链路键（bootstrap 固定图对齐 BootstrapGraphDefinition）
    // ------------------------------------------------------------------

    /**
     * reactor 布局下 access-service 生产 classes（本地仓库 jar 为 fat jar，不可 -cp 加载）。
     * 必须绝对路径——子进程 cwd 在 target/e2e/&lt;name&gt; 下，相对路径无法解析。
     */
    private static final String ACCESS_SERVICE_CLASSES_DIR =
        Path.of("..", "access-service", "target", "classes").toAbsolutePath().toString();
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

    /** E2E 目标接口（外部路径=服务路径，T-ACCESS-042 单命名空间；bootstrap 预建资源未建映射） */
    private static final String TARGET_API_CODE = "POST:/api/access/role/my-info";
    private static final String TARGET_API_METHOD = "POST";
    private static final String TARGET_API_PATH = "/api/access/role/my-info";

    /** E2E 目标角色/用户（空库每次全新容器，固定业务键无碰撞） */
    private static final String ROLE_TYPE = "BASIC_ROLE";
    private static final String ROLE_EXTERNAL_ID = "e2e-basic-role";
    private static final String TARGET_USERNAME = "e2e-target";

    /**
     * 操作覆盖传播用的覆盖方与被覆盖操作（同属 ORG 类型）。种子边只有写类操作 → VIEW，
     * {@code MANAGE_MEMBER} 不覆盖 {@code VIEW_POSITION}；租户首管理员在 ORG 类型上可转授的操作
     * 只有 {@code MANAGE_MEMBER}，覆盖方因此取它。
     */
    private static final String IMPLICATION_TYPE = "ORG";
    private static final String COVERING_OPERATION = "MANAGE_MEMBER";
    private static final String COVERED_OPERATION = "VIEW_POSITION";

    /** Gateway 快照 L1 TTL 上限 15s（启动校验），等待其过期以强制回源验证 fail-closed */
    private static final Duration SNAPSHOT_STALE_WAIT = Duration.ofSeconds(16);
    /** 30 秒陈旧窗口（授权生效/撤权恢复共用同一上界，超时即失败） */
    private static final Duration STALE_WINDOW = Duration.ofSeconds(30);

    // ------------------------------------------------------------------
    // 基础设施容器
    // ------------------------------------------------------------------

    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16-alpine")
        .withDatabaseName("access_db")
        .withUsername("perm")
        .withPassword("perm")
        .withCommand("postgres", "-c", "fsync=off", "-c", "synchronous_commit=off", "-c", "full_page_writes=off");

    /** 各服务 REDIS_PASSWORD 无默认必填（T-ACCESS-086 基线）；本测试自起容器固定该口令 */
    private static final String REDIS_PASSWORD = "accessmesh-dev";

    @Container
    static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine")
        .withCommand("redis-server", "--requirepass", REDIS_PASSWORD)
        .withExposedPorts(6379);

    // ------------------------------------------------------------------
    // 子进程服务与共享状态
    // ------------------------------------------------------------------

    private static final HttpClient HTTP = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(5))
        .build();
    private static final ObjectMapper JSON = JsonMapper.builder().configureForJackson2().build();

    private static ServiceHandle accessService;
    private static ServiceHandle gatewayService;

    // 步间共享状态（8 步固定顺序，前序步骤产物为后序输入）
    private static String adminToken;
    private static long targetUserId;
    private static String targetInitialPassword;
    private static String targetToken;
    private static long targetApiResourceId;
    private static long grantedPermissionId;
    /** 授权（⑤）响应到达的单调时刻——⑥的 30 秒陈旧窗口自该时刻起算（与⑧撤权同口径） */
    private static long grantResponseAtNanos;

    @BeforeAll
    static void bootStack() throws Exception {
        // 权威迁移在空库执行一次（与应用子进程同版本、同 classpath:db/migration 脚本）；
        // 子进程启动时 Flyway 只校验迁移历史
        E2eAccessSchema.migrate(postgres);

        int accessPort = freePort();
        int gatewayPort = freePort();
        int gatewayMgmtPort = freePort();

        // 并行拉起 access-service 与 Gateway（Gateway 经 SimpleDiscoveryClient 静态直连，无需等 access 先就绪）
        var started = E2eProcessSupport.startParallel(List.of(
            () -> startService("access-service", ACCESS_MAIN_CLASS,
                accessServiceArgs(accessPort), accessServiceEnv(),
                URI.create("http://localhost:" + accessPort + "/api/access/auth/captcha"), true),
            () -> startService("gateway", GATEWAY_MAIN_CLASS,
                gatewayArgs(gatewayPort, gatewayMgmtPort, accessPort), gatewayEnv(),
                URI.create("http://127.0.0.1:" + gatewayMgmtPort + "/actuator/health"), false)));
        accessService = started.get(0);
        gatewayService = started.get(1);

        // bootstrap 完成前 Web 已就绪（runner 在 context refresh 后执行），轮询首管理员
        // 主体落库后再进入步骤①，避免登录与种子竞态
        waitAdminSeeded();
    }

    @AfterAll
    static void tearDown() {
        if (gatewayService != null) {
            gatewayService.destroy();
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
        // 创建目标用户：initialPassword 仅本次返回
        JsonNode created = postForData(gateway() + "/api/access/user/create", adminToken,
            JSON.createObjectNode().put("username", TARGET_USERNAME).put("name", "E2E Target User"));
        targetUserId = created.path("id").asLong();
        targetInitialPassword = created.path("initialPassword").asText();
        assertThat(targetUserId).as("目标用户必须取得新 ID").isPositive();
        assertThat(targetInitialPassword).as("initialPassword 必须在创建响应中返回一次").isNotBlank();

        // 创建普通 BASIC_ROLE（不含任何 API 权限）
        JsonNode role = postForData(gateway() + "/api/access/abstract-role/create", adminToken,
            JSON.createObjectNode()
                .put("roleTypeCode", ROLE_TYPE)
                .put("externalId", ROLE_EXTERNAL_ID)
                .put("name", "E2E Basic Role"));
        assertThat(role.path("externalId").asText())
            .as("BASIC_ROLE 必须按固定业务键创建").isEqualTo(ROLE_EXTERNAL_ID);

        // 分配给目标用户（此时角色不含任何 API 权限）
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
    @DisplayName("③ 为目标接口 POST /api/access/role/my-info 真实创建 API 资源映射（bootstrap 未建映射）")
    void step3_createTargetApiMapping() {
        // 经授权页同款资源树定位 bootstrap 预建的 API 资源（同时验证授权页读链路可用）；
        // 树接口按资源类型返回多棵树（ItemsResp<ResourceTreeResp>），逐棵遍历
        JsonNode treeData = postForData(gateway() + "/api/access/resource-entity/tree", adminToken,
            JSON.createObjectNode().putNull("resourceTypeCode").putNull("domainCode"));
        for (JsonNode tree : treeData.path("items")) {
            targetApiResourceId = findApiResourceId(tree.path("root"));
            if (targetApiResourceId > 0) {
                break;
            }
        }
        assertThat(targetApiResourceId)
            .as("bootstrap 预建的 my-info API 资源必须可见，实际树响应：%s", treeData)
            .isPositive();

        // T-ACCESS-059：无迁移期统一 OPERATION_ADMISSION——映射必绑业务操作引用（USER:VIEW，
        // 与 my-info 服务层自身视图语义同码；网关准入候选=BASIC_ROLE 即将获得的 USER 实例授权）
        JsonNode mapping = postForData(gateway() + "/api/access/resource-api-mapping/create", adminToken,
            JSON.createObjectNode()
                .put("resourceId", targetApiResourceId)
                .put("serviceCode", "access-service")
                .put("httpMethod", TARGET_API_METHOD)
                .put("pathPattern", TARGET_API_PATH)
                .put("enabled", true)
                .set("requiredPermission", JSON.createObjectNode()
                    .put("resourceTypeCode", "USER")
                    .put("operationCode", "VIEW")));
        assertThat(mapping.path("pathPattern").asText())
            .as("目标 API 映射必须按 Gateway 外部路径创建").isEqualTo(TARGET_API_PATH);
        assertThat(mapping.path("requiredPermission").path("operationCode").asText())
            .as("映射必须回显业务准入要求").isEqualTo("VIEW");
    }

    @Test
    @Order(4)
    @DisplayName("④ 目标用户凭 initialPassword 真实登录后调用目标接口，断言 403（授权前拒绝）")
    void step4_targetUserDeniedBeforeGrant() throws IOException {
        targetToken = realLogin(TARGET_USERNAME, targetInitialPassword);
        assertThat(targetToken).as("目标用户必须能以 initialPassword 取得真实令牌").isNotBlank();

        int status = postStatus(gateway() + TARGET_API_PATH, targetToken);
        assertThat(status).as("授权前目标接口必须真实拒绝（403，非 401——令牌有效）").isEqualTo(403);
    }

    @Test
    @Order(5)
    @DisplayName("⑤ 管理员授予 BASIC_ROLE 目标用户的 USER:VIEW（准入要求候选，apply-grant-plan 同源写入口）")
    void step5_grantApiAccess() {
        // T-ACCESS-059：网关准入按业务操作候选判定——授予目标用户自身实例的 USER:VIEW
        // （resource_entity(USER).code = subjectId，T-ORG-001 统一主体 ID）；API:ACCESS 不再参与
        var key = JSON.createObjectNode();
        key.put("resourceTypeCode", "USER");
        key.put("resourceCode", String.valueOf(targetUserId));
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

        JsonNode items = applyGrantPlan(req).path("items");
        // ⑥的 30 秒陈旧窗口自授权响应到达时刻起算（与⑧撤权同口径）
        grantResponseAtNanos = System.nanoTime();
        assertThat(items.isArray() && items.size() == 1)
            .as("授权计划必须产生恰好一条授权记录").isTrue();
        grantedPermissionId = items.get(0).path("id").asLong();
        assertThat(grantedPermissionId).as("授权记录 ID 必须返回（撤权输入）").isPositive();
    }

    @Test
    @Order(6)
    @DisplayName("⑥ 目标用户再次调用目标接口，授权响应起 30 秒陈旧窗口内轮询至真实成功")
    void step6_targetUserAllowedAfterGrant() {
        // 窗口自⑤授权响应时刻起算——若步骤方法间发生调度停顿，不得挤占 30 秒预算
        long deadline = grantResponseAtNanos + STALE_WINDOW.toNanos();
        Boolean allowed = null;
        IOException lastError = null;
        while (System.nanoTime() < deadline) {
            try {
                EnvelopeResult r = postEnvelope(gateway() + TARGET_API_PATH, targetToken);
                if (r.status() == 200) {
                    // 到达时刻校验：请求发起在窗内不代表响应到达在窗内（单次请求可阻塞），
                    // 超窗到达的 200 不得判通过——「超时即失败」以响应到达时刻为准
                    assertThat(System.nanoTime())
                        .as("授权生效响应必须在 30 秒窗口内到达（发起在窗内不代表到达在窗内）")
                        .isLessThanOrEqualTo(deadline);
                    // HTTP 200 必须同时信封 code=200 与目标用户数据结构——业务失败（HTTP 200 +
                    // code≠200）不会自愈，立即失败而非继续轮询
                    assertMyInfoSuccess(r, "授权生效");
                    allowed = true;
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
        assertThat(allowed).withFailMessage(() -> "授权必须在授权响应起 30 秒陈旧窗口内真实生效（最后错误："
            + finalLastError + "；服务端快照探针：" + probeInternalSnapshot()
            + "；DB 关键行：" + dumpGrantChainRows() + "）").isTrue();
    }

    @Test
    @Order(7)
    @DisplayName("⑦ fail-closed 合并：停 access-service 断言 503 → 重启两服务（无人工改 DB/Redis）断言 200")
    void step7_failClosedThenRestartStillAllowed() throws Exception {
        // 等待 Gateway 快照 L1（≤15s）与 L2 过期，强制下次调用走回源——否则命中本地缓存
        // 放行缓存无法证明权限服务不可用时的行为
        sleepQuiet(SNAPSHOT_STALE_WAIT.toMillis());

        // 停 access-service：权限回源不可达必须固定 fail-closed 503，不得误放行
        accessService.destroy();
        int denied = postStatus(gateway() + TARGET_API_PATH, targetToken);
        assertThat(denied).as("权限服务不可用时 Gateway 必须 fail-closed 503（不误放行）").isEqualTo(503);

        // 并行重启 access-service 与 Gateway（无人工改 DB/Redis）：授权事实以 DB/Redis 为源，重启后仍 200
        int accessPort = accessService.port();
        int gatewayPort = gatewayService.port();
        gatewayService.destroy();
        int restartMgmtPort = freePort();
        var restarted = E2eProcessSupport.startParallel(List.of(
            () -> startService("access-service", ACCESS_MAIN_CLASS,
                accessServiceArgs(accessPort), accessServiceEnv(),
                URI.create("http://localhost:" + accessPort + "/api/access/auth/captcha"), true),
            () -> startService("gateway", GATEWAY_MAIN_CLASS,
                gatewayArgs(gatewayPort, restartMgmtPort, accessPort), gatewayEnv(),
                URI.create("http://127.0.0.1:" + restartMgmtPort + "/actuator/health"), false)));
        accessService = restarted.get(0);
        gatewayService = restarted.get(1);

        long deadline = System.nanoTime() + STALE_WINDOW.toNanos();
        Boolean stillAllowed = null;
        IOException lastError = null;
        while (System.nanoTime() < deadline) {
            try {
                EnvelopeResult r = postEnvelope(gateway() + TARGET_API_PATH, targetToken);
                if (r.status() == 200) {
                    // 重启后同样按信封级判定（HTTP 200 + code=200 + 目标用户数据结构）
                    assertMyInfoSuccess(r, "重启后");
                    stillAllowed = true;
                    break;
                }
            } catch (IOException e) {
                lastError = e;
            }
            sleepQuiet(1000);
        }
        assertThat(stillAllowed)
            .as("重启后目标接口必须仍为真实成功（最后错误：" + lastError + "）")
            .isTrue();
    }

    @Test
    @Order(8)
    @DisplayName("⑧ 撤权后自撤权响应单调计时轮询至 403，断言不超过 30 秒")
    void step8_revokeRestoresDenyWithin30s() {
        // 重新以管理员登录（原管理员令牌经两次服务重启仍有效，但按链路重新登录更贴近操作者语义）
        adminToken = realLogin("admin", BOOTSTRAP_ADMIN_PASSWORD);

        JsonNode plan = JSON.createObjectNode()
            .putNull("creates")
            .putNull("updates")
            .set("removes", JSON.createArrayNode().add(grantedPermissionId));
        JsonNode req = JSON.createObjectNode()
            .putNull("domainCode")
            .put("roleTypeCode", ROLE_TYPE)
            .put("roleExternalId", ROLE_EXTERNAL_ID)
            .set("plan", plan);
        applyGrantPlan(req);

        // 自撤权响应起单调计时
        long start = System.nanoTime();
        long deadline = start + STALE_WINDOW.toNanos();
        Integer denied = null;
        IOException lastError = null;
        while (System.nanoTime() < deadline) {
            try {
                int status = postStatus(gateway() + TARGET_API_PATH, targetToken);
                if (status == 403) {
                    // 到达时刻校验（与⑥同口径）：超窗到达的 403 不得判通过
                    assertThat(System.nanoTime())
                        .as("撤权恢复 403 响应必须在 30 秒窗口内到达（发起在窗内不代表到达在窗内）")
                        .isLessThanOrEqualTo(deadline);
                    denied = status;
                    break;
                }
                assertThat(status == 200 || status == 503)
                    .as("撤权等待期只允许 200（陈旧放行）或 503（失效竞争回源瞬时失败），实际 " + status)
                    .isTrue();
            } catch (IOException e) {
                lastError = e;
            }
            sleepQuiet(1000);
        }
        assertThat(denied).as("撤权后 30 秒内必须恢复 403（最后错误：" + lastError + "）").isEqualTo(403);
    }

    @Test
    @Order(9)
    @DisplayName("管理界面入口经 Gateway 可用：凭证签发/停用/删除、同步状态")
    void managementPagesUseGatewayRoutes() {
        JsonNode menus = postForData(gateway() + "/api/access/auth/user-menu", adminToken, JSON.createObjectNode());
        assertThat(menus.toString()).contains("/system/service-credential", "/system/sync-status");
        postForData(gateway() + "/api/access/service-config/save", adminToken,
            JSON.createObjectNode().put("serviceCode", "e2e-credential-service").put("name", "凭证测试服务").put("status", 1));
        JsonNode issued = postForData(gateway() + "/api/access/service-credential/create", adminToken,
            JSON.createObjectNode().put("serviceCode", "e2e-credential-service"));
        assertThat(issued.path("secret").asText()).startsWith("sk-");
        long id = issued.path("id").asLong();
        JsonNode listed = postForData(gateway() + "/api/access/service-credential/list", adminToken,
            JSON.createObjectNode().put("serviceCode", "e2e-credential-service"));
        assertThat(listed.toString()).doesNotContain(issued.path("secret").asText(), "secretHash");
        postForData(gateway() + "/api/access/service-credential/update", adminToken,
            JSON.createObjectNode().put("id", id).put("status", 0));
        postForData(gateway() + "/api/access/service-credential/remove", adminToken, JSON.createObjectNode().put("id", id));
        assertThat(postForData(gateway() + "/api/access/sync-status/list", adminToken,
            JSON.createObjectNode().put("pageNum", 1).put("pageSize", 20)).path("items").isArray()).isTrue();
    }

    // ------------------------------------------------------------------
    // 操作覆盖传播（T-ACCESS-172 蕴含边；T-ACCESS-174 移交，排在固定 8 步之后）
    // ------------------------------------------------------------------

    @Test
    @Order(10)
    @DisplayName("操作覆盖传播①（蕴含边未配置）：先以 ORG:MANAGE_MEMBER 验证 403→200，再改要求为 ORG:VIEW_POSITION 验证 200→403")
    void step10_coveringGrantOnlyDeniedBeforeImplication() throws IOException {
        assertThat(hasImplication(COVERING_OPERATION, COVERED_OPERATION))
            .as("加边前不得存在 %s:%s → %s 蕴含边", IMPLICATION_TYPE, COVERING_OPERATION, COVERED_OPERATION)
            .isFalse();

        // 定位目标接口映射（my-info 无服务层门禁，网关准入即全部门禁）
        JsonNode mappings = postForData(gateway() + "/api/access/resource-api-mapping/list", adminToken,
            JSON.createObjectNode().put("resourceId", targetApiResourceId)).path("items");
        long mappingId = -1;
        for (JsonNode mapping : mappings) {
            if (TARGET_API_METHOD.equals(mapping.path("httpMethod").asText())
                && TARGET_API_PATH.equals(mapping.path("pathPattern").asText())) {
                mappingId = mapping.path("id").asLong();
            }
        }
        assertThat(mappingId).as("目标接口映射必须存在，实际响应：%s", mappings).isPositive();

        // 角色只获覆盖方授权（类型级；apply-grant-plan 同源写入口）
        var key = JSON.createObjectNode();
        key.put("resourceTypeCode", IMPLICATION_TYPE);
        key.putNull("resourceCode");
        key.putNull("codeType");
        key.put("operationCode", COVERING_OPERATION);
        key.put("scopeMode", "ALL");
        key.putNull("conditionCode");
        key.put("canGrant", false);
        var plan = JSON.createObjectNode();
        plan.set("creates", JSON.createArrayNode().add(JSON.createObjectNode().set("key", key)));
        plan.putNull("updates");
        plan.putNull("removes");
        var req = JSON.createObjectNode();
        req.putNull("domainCode");
        req.put("roleTypeCode", ROLE_TYPE);
        req.put("roleExternalId", ROLE_EXTERNAL_ID);
        req.set("plan", plan);
        JsonNode items = applyGrantPlan(req).path("items");
        assertThat(items.isArray() && items.size() == 1)
            .as("覆盖方授权计划必须产生恰好一条授权记录").isTrue();
        assertRoleHoldsOnlyCoveringGrant("加边前");

        // 先将目标接口准入要求改为覆盖方操作自身，验证 403 → 200：证明 Gateway 已加载新的 ORG:MANAGE_MEMBER 授权
        JsonNode directRequired = postForData(gateway() + "/api/access/resource-api-mapping/update", adminToken,
            JSON.createObjectNode()
                .put("resourceId", targetApiResourceId)
                .put("mappingId", mappingId)
                .set("requiredPermission", JSON.createObjectNode()
                    .put("resourceTypeCode", IMPLICATION_TYPE)
                    .put("operationCode", COVERING_OPERATION)));
        long directUpdatedAtNanos = System.nanoTime();
        assertThat(directRequired.path("requiredPermission").path("operationCode").asText())
            .as("目标接口准入要求必须先改为覆盖方操作，响应：%s", directRequired).isEqualTo(COVERING_OPERATION);
        awaitTargetStatus(200, Set.of(403, 503), "覆盖方直接要求", directUpdatedAtNanos);

        // 再将目标接口准入要求改为被覆盖操作，验证 200 → 403：证明 Gateway 基于新快照真实拒绝（不依赖步骤⑧的旧 403）
        JsonNode retargeted = postForData(gateway() + "/api/access/resource-api-mapping/update", adminToken,
            JSON.createObjectNode()
                .put("resourceId", targetApiResourceId)
                .put("mappingId", mappingId)
                .set("requiredPermission", JSON.createObjectNode()
                    .put("resourceTypeCode", IMPLICATION_TYPE)
                    .put("operationCode", COVERED_OPERATION)));
        long retargetedAtNanos = System.nanoTime();
        assertThat(retargeted.path("requiredPermission").path("operationCode").asText())
            .as("目标接口准入要求必须改为被覆盖操作，响应：%s", retargeted).isEqualTo(COVERED_OPERATION);
        awaitTargetStatus(403, Set.of(200, 503), "改要求为被覆盖操作后（加边前）", retargetedAtNanos);
    }

    @Test
    @Order(11)
    @DisplayName("操作覆盖传播②（implication/add）：新增 MANAGE_MEMBER → VIEW_POSITION 后自加边响应起 30 秒内放行，授权行不增不减")
    void step11_allowedWithinWindowAfterImplicationAdded() throws IOException {
        JsonNode edge = postForData(gateway() + "/api/access/operation-permission/implication/add", adminToken,
            implicationReq());
        // 30 秒陈旧窗口自加边响应到达时刻起算（与步骤⑥授权响应同口径）
        long addedAtNanos = System.nanoTime();
        assertThat(edge.path("parentOperationCode").asText()).isEqualTo(COVERING_OPERATION);
        assertThat(edge.path("impliedOperationCode").asText()).isEqualTo(COVERED_OPERATION);
        assertThat(hasImplication(COVERING_OPERATION, COVERED_OPERATION))
            .as("蕴含边接口返回后 list 必须能查到这条边").isTrue();

        awaitTargetStatus(200, Set.of(403, 503), "加边后", addedAtNanos);
        // 放行只来自操作蕴含闭包：角色的授权行不增不减
        assertRoleHoldsOnlyCoveringGrant("加边后");
    }

    @Test
    @Order(12)
    @DisplayName("操作覆盖传播③（implication/remove）：移除蕴含边后自删边响应起 30 秒内恢复 403")
    void step12_deniedAgainWithinWindowAfterImplicationRemoved() throws IOException {
        postForData(gateway() + "/api/access/operation-permission/implication/remove", adminToken, implicationReq());
        long removedAtNanos = System.nanoTime();
        assertThat(hasImplication(COVERING_OPERATION, COVERED_OPERATION))
            .as("蕴含边移除后 list 不得再查到这条边").isFalse();

        // 等待期容忍 200（陈旧放行）与 503（失效竞争回源瞬时失败）
        awaitTargetStatus(403, Set.of(200, 503), "删边后", removedAtNanos);
    }

    @Test
    @Order(13)
    @DisplayName("T-ACCESS-180 网关入口路径处理：上跳段在入口即被拒，不进白名单")
    void step13_gatewayRejectsParentSegmentAtEntry() throws IOException {
        // 上跳段（字面量与百分号编码）：目标是白名单端点也不放行。拒绝发生在入口的 Sa-Token 防火墙
        //    （WebFilter，先于网关过滤器链）：HTTP 200 + text/plain「非法请求：…」，不转发下游；
        //    PathNormalizationFilter 的 400 是其后的第二层，防火墙关闭时才可达（单测锁定）。
        //    注：能穿过防火墙的编码变体（如 %63aptcha）经网关白名单放行后，access-service 的匿名公开路径
        //    判定仍按原始请求 URI，回 401（fail-closed）——不在本用例断言范围
        for (String rawPath : List.of("/api/access/user/../auth/captcha",
            "/api/access/user/%2E%2E/auth/captcha")) {
            EnvelopeResult rejected = postEnvelope(gateway() + rawPath, null);
            assertThat(rejected.status()).as("路径 %s", rawPath).isEqualTo(200);
            assertThat(rejected.rawBody()).as("路径 %s", rawPath).startsWith("非法请求：");
        }
    }

    // ------------------------------------------------------------------
    // 子进程服务管理
    // ------------------------------------------------------------------

    /** access-service 子进程启动参数（首启与步骤⑦重启共用） */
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
            // 共享类路径带入了 spring-cloud-gateway 自动配置：servlet 上下文会触发
            // MvcFoundOnClasspathException 与 GatewayRedisAutoConfiguration 缺 Bean 失败——
            // enabled=false 只关主装配，Redis/发现/CORS 等独立自动配置需显式排除（本服务不是网关）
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
                // 共享类路径同时有 reactor 版 sa-token starter（网关用）：其注册器同样无条件生效，
                // servlet 侧会出现两个 SaTokenContext Bean（注入歧义启动失败），排除 reactor 版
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

    /** Gateway 子进程启动参数（首启与步骤⑦重启共用） */
    private static List<String> gatewayArgs(int port, int managementPort, int accessPort) {
        return List.of(
            // 共享类路径含 webmvc（access-service test 依赖），必须显式 reactive
            "--spring.main.web-application-type=reactive",
            "--server.port=" + port,
            // T-GW-007：actuator 经独立管理端口提供（默认 8081 固定值会与本机占用/并发运行冲突，
            // 传 E2E 分配的空闲端口）；就绪探针同样改探管理端口（主端口已无 /actuator/**）
            "--management.server.port=" + managementPort,
            "--spring.data.redis.host=" + redis.getHost(),
            "--spring.data.redis.port=" + redis.getMappedPort(6379),
            "--spring.data.redis.password=" + REDIS_PASSWORD,
            "--spring.config.import=optional:classpath:/e2e-nope.yml",
            "--spring.cloud.nacos.config.enabled=false",
            "--spring.cloud.nacos.config.import-check.enabled=false",
            "--spring.cloud.nacos.discovery.enabled=false",
            // 共享类路径带入了 access-service 依赖树的 Redisson/sa-token-servlet/数据源系自动配置：
            // 生产 Gateway 无 Redisson、只有 reactor 版 sa-token、无 JDBC/MyBatis——排除后保持生产装配面
            // The shared E2E classpath contains Tomcat; production Gateway uses Netty only.
            "--spring.autoconfigure.exclude=org.springframework.boot.tomcat.autoconfigure.reactive.TomcatReactiveWebServerAutoConfiguration,"
                + "org.springframework.boot.tomcat.autoconfigure.actuate.web.server.TomcatReactiveManagementContextAutoConfiguration,"
                + "org.redisson.spring.starter.RedissonAutoConfigurationV4,"
                + "cn.ac.fage.accessmesh.common.cache.RedissonCacheAutoConfiguration,"
                + "cn.dev33.satoken.spring.SaTokenContextRegister,"
                + "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
                + "org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration,"
                + "com.mybatisflex.spring.boot.v4.MybatisFlexAutoConfiguration," + E2eProcessSupport.LEAKED_SECURITY_AUTO_CONFIGURATIONS,
            // 路由与权限回源 WebClient 的 lb://access-service 解析目标（免 Nacos 直连）
            "--spring.cloud.discovery.client.simple.instances.access-service[0].uri=http://localhost:" + accessPort,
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
     * <p>类路径取当前测试 JVM 的 java.class.path 并过滤掉 test-classes——子进程只应看到
     * 生产 classes 与依赖；各服务 main class 均在该类路径上（gateway/access-service/
     * example-service 经 e2e 模块 test 依赖引入，T-ACCESS-031 迁移前 gateway 为「自身」）。注意两点：① 本地仓库中的 access-service jar 已被 spring-boot 插件
     * repackage 为 fat jar（主类在 BOOT-INF 下、不可经 -cp 加载），须显式加入 reactor 布局
     * 下的 ../access-service/target/classes；② 共享类路径上两服务的 application.yml 同名——
     * access-service 子进程必须把自己的 classes 目录<b>前置</b>（classpath 首个命中），
     * 否则会读到 gateway 的 application.yml（缺 sa-token.jwt-secret-key 等占位符即启动失败）。
     * {@code prependAccessClasses} 仅 access-service 子进程为 true。
     */
    private static ServiceHandle startService(String name, String mainClass, List<String> args,
                                              Map<String, String> env, URI readinessUrl,
                                              boolean prependAccessClasses) throws Exception {
        if (!Files.exists(Path.of(ACCESS_SERVICE_CLASSES_DIR))) {
            throw new IllegalStateException("缺少 access-service 生产 classes（" + ACCESS_SERVICE_CLASSES_DIR
                + "）——请先构建上游模块（如 mvn -pl access-service -am install 或全量构建）");
        }
        String baseClasspath = filterOutTestClasses(System.getProperty("java.class.path"));
        String childClasspath = prependAccessClasses
            ? ACCESS_SERVICE_CLASSES_DIR + java.io.File.pathSeparator + baseClasspath
            : baseClasspath + java.io.File.pathSeparator + ACCESS_SERVICE_CLASSES_DIR;
        ServiceHandle handle = E2eProcessSupport.launch(name, mainClass, args, env, childClasspath);
        return E2eProcessSupport.readyOrDestroy(handle, () -> waitReady(name, readinessUrl, handle));
    }

    /** 就绪等待：端点轮询至 HTTP 200（/auth/captcha 走 POST，其余按 GET health）；进程提前退出立即失败并带日志尾部 */
    private static void waitReady(String name, URI url, ServiceHandle handle) throws InterruptedException {
        boolean postProbe = "/api/access/auth/captcha".equals(url.getPath());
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
                        .POST(HttpRequest.BodyPublishers.ofString("{}", StandardCharsets.UTF_8));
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

    /** 轮询 bootstrap 首管理员落库（web 就绪可能早于 ApplicationRunner 种子完成） */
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
                        BOOTSTRAP_ADMIN_PASSWORD,E2eTenantSupport.TENANT_CODE,BOOTSTRAP_ADMIN_PASSWORD,BasicRoleGrantVerticalSliceE2EIT::readCaptchaFromRedis);
                    assertThat(tenant).isEqualTo(1L);
                    return;
                }
            } catch (java.sql.SQLException e) {
                // 容器就绪瞬间连接抖动可容忍，下一轮重试
            }
            Thread.sleep(200);
        }
        throw new IllegalStateException("平台初始管理员 2 分钟内未落库");
    }

    /** 从 --server.port=N 参数解析端口 */


    /** java.class.path 过滤 test-classes 条目（子进程仅携带生产 classes 与依赖） */

    // ------------------------------------------------------------------
    // HTTP / Redis 辅助
    // ------------------------------------------------------------------

    private static String gateway() {
        return "http://localhost:" + gatewayService.port();
    }

    /** POST + JSON Body；返回 HTTP 状态码（用于 403/503 断言） */
    private static int postStatus(String url, String bearerToken) throws IOException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(20))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("{}", StandardCharsets.UTF_8));
        if (bearerToken != null) {
            builder.header("Authorization", "Bearer " + bearerToken);
        }
        try {
            HttpResponse<String> response = HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            return response.statusCode();
        } catch (HttpTimeoutException e) {
            throw new IOException("请求超时: " + url, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("请求被中断: " + url, e);
        }
    }

    /** HTTP 状态 + 响应体（envelope 为懒解析：仅 HTTP 200 时可信为信封 JSON） */
    private record EnvelopeResult(int status, String rawBody) {}

    /** POST + JSON Body；返回状态码与原始响应体（放行路径需信封级判定，拒绝路径只看状态码） */
    private static EnvelopeResult postEnvelope(String url, String bearerToken) throws IOException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(20))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("{}", StandardCharsets.UTF_8));
        if (bearerToken != null) {
            builder.header("Authorization", "Bearer " + bearerToken);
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

    /**
     * 目标接口真实成功断言：HTTP 200 之外必须信封 code=200 且返回目标用户自身的数据结构
     * （userId 一致、roles 含已分配角色）——业务失败（HTTP 200 + code≠200）不得判成功。
     * 契约口径：my-info（loadUserRolesAndPermissions）仅角色/权限/组织列表有值，
     * username 等字段为 null 属契约内行为，不作断言。
     */
    private static void assertMyInfoSuccess(EnvelopeResult r, String scene) {
        JsonNode envelope;
        try {
            envelope = JSON.readTree(r.rawBody());
        } catch (tools.jackson.core.JacksonException e) {
            throw new IllegalStateException(scene + "：响应不是合法 JSON：" + r.rawBody(), e);
        }
        assertThat(envelope.path("code").asInt())
            .as(scene + "目标接口必须信封 code=200（HTTP 200 + 业务失败不得判成功），响应：" + r.rawBody())
            .isEqualTo(200);
        JsonNode data = envelope.path("data");
        assertThat(data.path("userId").asLong())
            .as(scene + "必须返回目标用户自身数据，响应：" + r.rawBody()).isEqualTo(targetUserId);
        assertThat(data.path("roles").isArray() && data.path("roles").size() >= 1)
            .as(scene + "必须含已分配角色，响应：" + r.rawBody()).isTrue();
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

    /** 蕴含边增删请求体：覆盖方 COVERING_OPERATION 覆盖被覆盖操作 COVERED_OPERATION（同属 IMPLICATION_TYPE）。 */
    private static JsonNode implicationReq() {
        return JSON.createObjectNode()
            .put("resourceTypeCode", IMPLICATION_TYPE)
            .put("parentOperationCode", COVERING_OPERATION)
            .put("impliedOperationCode", COVERED_OPERATION);
    }

    /** ORG 类型下是否存在 parentOperationCode → impliedOperationCode 蕴含边（经 implication/list 读取）。 */
    private static boolean hasImplication(String parentOperationCode, String impliedOperationCode) {
        JsonNode edges = postForData(gateway() + "/api/access/operation-permission/implication/list", adminToken,
            JSON.createObjectNode().put("resourceTypeCode", IMPLICATION_TYPE)).path("items");
        boolean found = false;
        for (JsonNode edge : edges) {
            if (parentOperationCode.equals(edge.path("parentOperationCode").asText())
                && impliedOperationCode.equals(edge.path("impliedOperationCode").asText())) {
                found = true;
            }
        }
        return found;
    }

    /**
     * 角色授权行必须恰好一条：类型级的手工覆盖方授权。加边前后各核一次——加边触发的 AUTO_DEP 重算
     * 不得为该角色派生任何授权行，放行只能来自操作蕴含闭包。
     */
    private static void assertRoleHoldsOnlyCoveringGrant(String scene) {
        JsonNode items = postForData(gateway() + "/api/access/role-resource-permission/list", adminToken,
            JSON.createObjectNode().putNull("domainCode").put("roleTypeCode", ROLE_TYPE)
                .put("roleExternalId", ROLE_EXTERNAL_ID).put("includeChildren", false))
            .path("items");
        assertThat(items.size()).as("%s角色授权行必须恰好一条，实际：%s", scene, items).isEqualTo(1);
        JsonNode only = items.get(0);
        assertThat(only.path("resourceTypeCode").asText() + ":" + only.path("operationCode").asText())
            .as("%s唯一授权行必须是覆盖方授权，实际：%s", scene, items)
            .isEqualTo(IMPLICATION_TYPE + ":" + COVERING_OPERATION);
        assertThat(only.path("scopeMode").asText()).as("%s覆盖方授权必须是类型级", scene).isEqualTo("ALL");
        assertThat(only.path("grantSource").asText())
            .as("%s覆盖方授权必须是手工授权行（不得是派生行）", scene).isEqualTo("MANUAL");
    }

    /**
     * 自变更时刻起在 30 秒陈旧窗口内轮询目标接口，直到返回 expected（到达时刻校验与步骤⑥同口径）。
     * 等待期只容忍 tolerated 中的过渡状态（陈旧快照的旧结论、失效竞争回源的瞬时 503）；其他状态立即失败
     * ——被证性质的反面（如加边前出现 200）不得被轮询吞掉。
     */
    private static void awaitTargetStatus(int expected, Set<Integer> tolerated, String scene, long changedAtNanos)
            throws IOException {
        long deadline = changedAtNanos + STALE_WINDOW.toNanos();
        Integer lastStatus = null;
        IOException lastError = null;
        while (System.nanoTime() < deadline) {
            try {
                EnvelopeResult r = postEnvelope(gateway() + TARGET_API_PATH, targetToken);
                lastStatus = r.status();
                if (r.status() == expected) {
                    assertThat(System.nanoTime())
                        .as(scene + "目标接口的 %s 响应必须在 30 秒窗口内到达（发起在窗内不代表到达在窗内）", expected)
                        .isLessThanOrEqualTo(deadline);
                    if (expected == 200) {
                        assertMyInfoSuccess(r, scene);
                    }
                    return;
                }
                assertThat(tolerated.contains(r.status()))
                    .as(scene + "等待期出现不允许的状态 %s（只容忍 %s）", r.status(), tolerated)
                    .isTrue();
            } catch (IOException e) {
                lastError = e;
            }
            sleepQuiet(1000);
        }
        Integer finalLastStatus = lastStatus;
        IOException finalLastError = lastError;
        throw new AssertionError(scene + "目标接口未在 30 秒陈旧窗口内返回 " + expected + "（最后状态：" + finalLastStatus
            + "；最后错误：" + finalLastError + "；服务端快照探针：" + probeInternalSnapshot()
            + "；DB 关键行：" + dumpGrantChainRows() + "）");
    }

    /** POST + JSON Body；断言 HTTP 200 + 信封 code=200，返回 data 节点（失败信息含响应体） */
    private static JsonNode postForData(String url, String bearerToken, JsonNode body) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(20))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8));
        if (bearerToken != null) {
            builder.header("Authorization", "Bearer " + bearerToken);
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
        JsonNode envelope = null;
        try {
            envelope = JSON.readTree(raw);
        } catch (tools.jackson.core.JacksonException e) {
            throw new IllegalStateException("响应不是合法 JSON: " + raw, e);
        }
        assertThat(envelope.path("code").asInt())
            .as("管理链路 " + url + " 信封 code 必须 200，响应：" + raw).isEqualTo(200);
        return envelope.path("data");
    }

    /**
     * 真实登录：/auth/captcha 签发 → 从 Redis 按 captchaId 只读取码 → /auth/login。
     * 验证码与令牌均为服务真实签发校验，测试不注入任何凭据。
     */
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
        return E2eTenantSupport.finishForcedLogin(gateway(),login,username,BasicRoleGrantVerticalSliceE2EIT::readCaptchaFromRedis);
    }

    /**
     * 授权链路关键行转储（失败诊断用）：主体/角色/绑定/授权/映射/API 资源六表——
     * 定位服务端快照为空时的事实断点。
     */
    private static String dumpGrantChainRows() {
        String[] queries = {
            "SELECT 'user' t, id, user_type::text, external_id, enabled::text, delete_flag FROM abstract_user WHERE id=" + targetUserId,
            "SELECT 'role' t, id, role_type::text, external_id, status::text, delete_flag FROM abstract_role WHERE external_id='" + ROLE_EXTERNAL_ID + "'",
            "SELECT 'user_role' t, id, abstract_user_id, target_id, relation_id, delete_flag FROM user_role WHERE abstract_user_id=" + targetUserId,
            "SELECT 'grant' t, id, abstract_role_id, resource_entity_id, operation_permission_id, resource_type, scope_all, condition_id, delete_flag"
                + " FROM role_resource_permission WHERE abstract_role_id=(SELECT id FROM abstract_role WHERE external_id='" + ROLE_EXTERNAL_ID + "')",
            "SELECT 'mapping' t, id, resource_entity_id, service_code, http_method, path_pattern, match_order, enabled, delete_flag"
                + " FROM resource_api_mapping WHERE path_pattern='" + TARGET_API_PATH + "'",
            "SELECT 'api_res' t, id, code, status, delete_flag FROM resource_entity WHERE code='" + TARGET_API_CODE + "'"
        };
        StringBuilder sb = new StringBuilder();
        try (var conn = java.sql.DriverManager.getConnection(
            postgres.getJdbcUrl() + "?stringtype=unspecified", postgres.getUsername(), postgres.getPassword())) {
            for (String q : queries) {
                try (var st = conn.createStatement(); var rs = st.executeQuery(q)) {
                    var md = rs.getMetaData();
                    while (rs.next()) {
                        sb.append('[');
                        for (int i = 1; i <= md.getColumnCount(); i++) {
                            sb.append(md.getColumnLabel(i)).append('=').append(rs.getString(i)).append(' ');
                        }
                        sb.append("] ");
                    }
                }
            }
        } catch (Exception e) {
            sb.append("dump failed: ").append(e.getMessage());
        }
        return sb.toString();
    }

    /** 只读读取验证码答案（键 captcha:{captchaId}，与 AuthAppServiceImpl 键契约一致） */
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

    /**
     * 服务端候选快照探针（失败诊断用）：以内部密钥直连 access-service 的
     * /api/access/auth/interface-admission-candidates，返回目标用户在 access-service 下的
     * 操作准入候选——用于区分「服务端授权未生效」与「Gateway 快照未刷新」。
     */
    private static String probeInternalSnapshot() {
        try {
            HttpRequest request = HttpRequest.newBuilder(
                    URI.create("http://localhost:" + accessService.port() + "/api/access/auth/interface-admission-candidates"))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .header("X-Tenant-Id", TENANT_ID)
                .header("X-Internal-Secret", INTERNAL_SECRET)
                .POST(HttpRequest.BodyPublishers.ofString(
                    "{\"subjectTypeCode\":\"LOCAL_USER\",\"subjectExternalId\":\"" + targetUserId
                        + "\",\"serviceCode\":\"access-service\"}", StandardCharsets.UTF_8))
                .build();
            HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
            String body = response.body();
            return "HTTP " + response.statusCode() + " " + (body != null ? body.substring(0, Math.min(body.length(), 400)) : "<empty>");
        } catch (Exception e) {
            return "probe failed: " + e;
        }
    }

    /** 在资源树中按 code 定位 API 资源 id */
    private static long findApiResourceId(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return -1;
        }
        if (TARGET_API_CODE.equals(node.path("code").asText())) {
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

    private static void sleepQuiet(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
