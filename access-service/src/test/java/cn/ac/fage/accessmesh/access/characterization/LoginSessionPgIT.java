package cn.ac.fage.accessmesh.access.characterization;

import tools.jackson.databind.json.JsonMapper;

import cn.ac.fage.accessmesh.access.auth.service.impl.AuthAppServiceImpl;
import cn.ac.fage.accessmesh.access.it.ItInfra;
import cn.ac.fage.accessmesh.access.support.LogCapture;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 登录与会话建立特征测试（T-ACCESS-017·链路 1，真实 PostgreSQL + Redis）。
 * <p>
 * 固化 {@code POST /api/access/auth/login} 的当前正确行为：真实 sys_user 表校验（BCrypt）、
 * 真实 Redis 验证码（Lua GET+DEL）与失败计数、Sa-Token 会话建立（redis-jackson dao）、
 * token 颁发（expiresIn = sa-token.timeout 单一权威来源）、userinfo 会话消费、logout 失效。
 * 单测层等价特征断言已由 PlatformSessionIdleTimeoutTest / PlatformSessionAbsoluteTimeoutTest
 * 覆盖（内存 SaTokenDao + mock 领域服务），本类补真实持久层两侧。
 * </p>
 * <p>
 * Docker 不可用时由 Testcontainers 自动跳过（容器轨道）。
 * </p>
 */
@Tag("testcontainers")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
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
    "spring.datasource.hikari.maximum-pool-size=1",
    "spring.datasource.hikari.minimum-idle=1",
    "spring.datasource.hikari.connection-timeout=500",
    // 连接池钉死 1 条以证明登录链路不借第二条连接；Flyway 启动校验要同时持有主连接与迁移连接
    // （两条），故本上下文关闭应用侧自动迁移——库来自 ItInfra 模板克隆，已含迁移历史
    "spring.flyway.enabled=false",
})
class LoginSessionPgIT {
    @org.junit.jupiter.api.BeforeEach
    void activeTenantFixture() {
        cn.ac.fage.accessmesh.access.it.TenantTestSupport.enableFixture(jdbc,stringRedisTemplate,1L);
    }


    private static final Long TENANT = 1L;
    private static final String PASSWORD = "Pass@123";
    /** 每次运行独立用户名与验证码，避免 Redis 失败计数跨运行累积 */
    private static final String USERNAME = "pgit_" + UUID.randomUUID().toString().substring(0, 8);

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        ItInfra.register(registry, LoginSessionPgIT.class);
    }

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    private cn.ac.fage.accessmesh.access.tenant.service.TenantAccessGuard tenantAccess;

    private final ObjectMapper mapper = JsonMapper.builder().configureForJackson2().build();

    @Test
    void passwordUpdateCannotPassTheLoginSessionCreationWindow() throws Exception {
        String username = "locked_" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.update("INSERT INTO sys_user (id,tenant_id,username,password,name,status,user_type,force_reset_pwd) VALUES (910504,?,?,?,?,1,3,false)",
            TENANT, username, cn.dev33.satoken.secure.BCrypt.hashpw(PASSWORD), "login lock");
        var beforeSession = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        // 门禁核对位于登录事务内、用户行锁之后：密码校验完成到会话建立之间行锁不释放
        org.mockito.Mockito.doAnswer(invocation -> {
            invocation.callRealMethod();
            beforeSession.countDown();
            assertThat(release.await(20, TimeUnit.SECONDS)).isTrue();
            return null;
        }).when(tenantAccess).requireLoginGate(org.mockito.ArgumentMatchers.eq(TENANT), org.mockito.ArgumentMatchers.anyLong());
        try (var executor = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var login = executor.submit(() -> browserLogin(username));
            try {
                assertThat(beforeSession.await(20, TimeUnit.SECONDS)).isTrue();
                // 独立连接模拟密码重置 UPDATE；不借登录池的唯一连接，避免把池等待误当行锁等待。
                try (var connection = java.sql.DriverManager.getConnection(ItInfra.jdbcUrl(LoginSessionPgIT.class), ItInfra.username(), ItInfra.password())) {
                    connection.setAutoCommit(false);
                    try (var statement = connection.createStatement()) { statement.execute("SET LOCAL lock_timeout='500ms'"); }
                    try (var update = connection.prepareStatement("UPDATE sys_user SET password=? WHERE tenant_id=? AND id=910504")) {
                        update.setString(1, "changed"); update.setLong(2, TENANT);
                        assertThatThrownBy(update::executeUpdate).isInstanceOfSatisfying(java.sql.SQLException.class,
                            error -> assertThat(error.getSQLState()).isEqualTo("55P03"));
                    } finally { connection.rollback(); }
                }
            } finally { release.countDown(); }
            assertThat(mapper.readTree(login.get(20, TimeUnit.SECONDS).getResponse().getContentAsString()).path("code").asInt()).isEqualTo(200);
            assertThat(jdbc.update("UPDATE sys_user SET password=? WHERE tenant_id=? AND id=910504", cn.dev33.satoken.secure.BCrypt.hashpw(PASSWORD), TENANT)).isEqualTo(1);
        }
    }

    @Test
    void browserSessionUsesRealNativeAuthenticationAndCannotLogoutAReplacementSession() throws Exception {
        String username = "browser_" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.update("INSERT INTO sys_user (id, tenant_id, username, password, name, status, user_type, force_reset_pwd) VALUES (?, ?, ?, ?, 'Browser', 1, 3, false)",
            910502L, TENANT, username, cn.dev33.satoken.secure.BCrypt.hashpw(PASSWORD));
        var first = browserLogin(username);
        var second = browserLogin(username);
        assertThat(first.getResponse().getHeaders("Set-Cookie")).hasSize(1);
        assertThat(first.getResponse().getHeader("Authorization")).isNull();
        String markerA = mapper.readTree(first.getResponse().getContentAsString()).path("data").path("sessionId").asText();
        String markerB = mapper.readTree(second.getResponse().getContentAsString()).path("data").path("sessionId").asText();
        jakarta.servlet.http.Cookie cookieA = first.getResponse().getCookie("am-local-tenant");
        jakarta.servlet.http.Cookie cookieB = second.getResponse().getCookie("am-local-tenant");
        assertThat(markerA).hasSize(43).isNotEqualTo(markerB);
        assertThat(first.getResponse().getContentAsString()).doesNotContain("accessToken", cookieA.getValue());
        mockMvc.perform(browserRequest("/api/access/auth/userinfo", markerB, cookieB)).andExpect(status().isOk());
        // Late A logout carries B's automatically attached Cookie: reject, never revoke B.
        mockMvc.perform(browserRequest("/api/access/auth/browser-logout", markerA, cookieB)).andExpect(status().isConflict());
        mockMvc.perform(browserRequest("/api/access/auth/userinfo", markerB, cookieB)).andExpect(status().isOk());
        var logout = mockMvc.perform(browserRequest("/api/access/auth/browser-logout", markerA, cookieA)).andExpect(status().isOk()).andReturn();
        assertThat(logout.getResponse().getHeader("Set-Cookie")).isNull();
        mockMvc.perform(browserRequest("/api/access/auth/userinfo", markerB, cookieB)).andExpect(status().isOk());
        mockMvc.perform(browserRequest("/api/access/auth/userinfo", markerA, cookieA)).andExpect(status().is4xxClientError());
    }

    private MvcResult browserLogin(String username) throws Exception {
        String captchaId = UUID.randomUUID().toString();
        stringRedisTemplate.opsForValue().set("captcha:" + captchaId, "3141", 5, TimeUnit.MINUTES);
        return mockMvc.perform(post("/api/access/auth/browser-login").contentType(MediaType.APPLICATION_JSON)
            .header("Origin", "http://127.0.0.1:8848").header("X-AM-Browser-Request", "1")
            .content(mapper.writeValueAsString(Map.of("tenantCode", cn.ac.fage.accessmesh.access.it.TenantTestSupport.CODE,
                "username", username, "password", PASSWORD, "captchaId", captchaId, "captchaCode", "3141"))))
            .andExpect(status().isOk()).andReturn();
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder browserRequest(String path, String marker, jakarta.servlet.http.Cookie cookie) {
        return post(path).contentType(MediaType.APPLICATION_JSON).content("{}")
            .header("Origin", "http://127.0.0.1:8848").header("X-AM-Browser-Request", "1").header("X-AM-Session", marker).cookie(cookie);
    }

    @Test
    @DisplayName("登录：真实库用户 + 真实 Redis 验证码 → 会话建立 → userinfo 消费 → logout 失效")
    void loginShouldEstablishSessionAgainstRealDatabaseAndRedis() throws Exception {
        // 真实 sys_user 行（BCrypt 密码，登录链路走 UserDomainService 真实 SQL）
        // T-ORG-001：sys_user.id 已去自增（显式主体 ID），fixture 显式给 id
        jdbc.update(
            "INSERT INTO sys_user (id, tenant_id, username, password, name, status, user_type, force_reset_pwd) "
                + "VALUES (?, ?, ?, ?, '特征测试-登录用户', 1, 3, false)",
            910501L, TENANT, USERNAME, cn.dev33.satoken.secure.BCrypt.hashpw(PASSWORD));

        // 真实 Redis 验证码（validateCaptcha 的 Lua GET+DEL 一次性消费）
        String captchaId = UUID.randomUUID().toString();
        String captchaCode = "3141";
        stringRedisTemplate.opsForValue().set("captcha:" + captchaId, captchaCode, 5, TimeUnit.MINUTES);

        // 登录成功：code=200 + accessToken + expiresIn = sa-token.timeout（单一权威来源）
        MvcResult loginResult = mockMvc.perform(post("/api/access/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of(
                    "tenantCode", cn.ac.fage.accessmesh.access.it.TenantTestSupport.CODE, "username", USERNAME, "password", PASSWORD,
                    "captchaId", captchaId, "captchaCode", captchaCode, "clientId", "console"))))
            .andExpect(status().isOk())
            .andReturn();
        JsonNode loginBody = mapper.readTree(
            loginResult.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertThat(loginBody.get("code").asInt()).isEqualTo(200);
        String token = loginBody.get("data").get("accessToken").asText();
        assertThat(token).isNotBlank();
        assertThat(loginBody.get("data").get("expiresIn").asLong())
            .isEqualTo(cn.dev33.satoken.SaManager.getConfig().getTimeout());

        // 验证码一次性消费：同 captchaId 二次登录必失败（Lua 已 DEL）；拒绝必留一条 LOGIN_FAILED WARN
        JsonNode replayBody;
        try (var logs = LogCapture.warn(AuthAppServiceImpl.class)) {
            MvcResult replay = mockMvc.perform(post("/api/access/auth/login")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsString(Map.of(
                        "tenantCode", cn.ac.fage.accessmesh.access.it.TenantTestSupport.CODE, "username", USERNAME, "password", PASSWORD,
                        "captchaId", captchaId, "captchaCode", captchaCode, "clientId", "console"))))
                .andReturn();
            replayBody = mapper.readTree(
                replay.getResponse().getContentAsString(StandardCharsets.UTF_8));
            assertThat(logs.linesStartingWith("LOGIN_FAILED")).singleElement().asString()
                .as("验证码失败日志在登录事务回滚后仍可见")
                .contains("username=" + USERNAME + " reason=验证码错误 clientIp=");
        }
        assertThat(replayBody.get("code").asInt()).isNotEqualTo(200);

        // 会话消费：userinfo 200（RequestContextInterceptor 经 Sa-Token 会话绑定身份）
        mockMvc.perform(post("/api/access/auth/userinfo")
                .header("Authorization", "Bearer " + token))
            .andExpect(status().isOk());

        // 注销后立即失效：userinfo 401
        mockMvc.perform(post("/api/access/auth/logout")
                .header("Authorization", "Bearer " + token))
            .andExpect(status().isOk());
        mockMvc.perform(post("/api/access/auth/userinfo")
                .header("Authorization", "Bearer " + token))
            .andExpect(status().is(401));
    }

    @Test
    void wrongPasswordStillLogsFailureWithOnlyOneConnection() throws Exception {
        String username = "audit_" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.update("INSERT INTO sys_user (id,tenant_id,username,password,name,status,user_type,force_reset_pwd) VALUES (910503,?,?,?,?,1,3,false)",
            TENANT, username, cn.dev33.satoken.secure.BCrypt.hashpw(PASSWORD), "audit pool");
        String captcha = UUID.randomUUID().toString();
        stringRedisTemplate.opsForValue().set("captcha:" + captcha, "3141", 5, TimeUnit.MINUTES);
        try (var logs = LogCapture.warn(AuthAppServiceImpl.class)) {
            var result = mockMvc.perform(post("/api/access/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of("tenantCode", cn.ac.fage.accessmesh.access.it.TenantTestSupport.CODE,
                    "username", username, "password", "WrongPass9", "captchaId", captcha, "captchaCode", "3141"))))
                .andExpect(status().isOk()).andReturn();
            assertThat(mapper.readTree(result.getResponse().getContentAsString()).path("code").asInt()).isEqualTo(10005);
            assertThat(logs.linesStartingWith("LOGIN_FAILED")).singleElement().asString()
                .as("单连接池下登录失败日志不占数据库连接，照常输出")
                .contains("username=" + username + " reason=密码错误 clientIp=");
        }
    }
}
