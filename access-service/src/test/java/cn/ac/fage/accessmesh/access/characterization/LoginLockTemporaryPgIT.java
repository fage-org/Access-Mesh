package cn.ac.fage.accessmesh.access.characterization;

import tools.jackson.databind.json.JsonMapper;

import static cn.ac.fage.accessmesh.access.it.GatewayTestSignatures.signedByGateway;

import cn.ac.fage.accessmesh.access.auth.service.impl.AuthAppServiceImpl;
import cn.ac.fage.accessmesh.access.it.SharedPgItBase;
import cn.ac.fage.accessmesh.access.support.LogCapture;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 登录临时锁定语义特征测试（T-ADMIN-022，真实 PostgreSQL + Redis）。
 * <p>
 * 固化「计数键即锁」终态：连续失败达阈值（5）后仅凭 Redis 计数键拒绝登录，
 * sys_user.status 全程保持 0/1 不被锁定改写；键过期（DEL 模拟 TTL 到期）自动
 * 恢复可登录；锁定拒绝输出一条登录失败 WARN 日志；/user/update 的 status 仅接纳 0/1。
 * T-ACCESS-182 起先判锁再验密：锁定期内错误密码同样被拒且不累加计数，达到阈值时锁定窗口
 * 重置为完整 30 分钟，既停用又锁定的账号先看到锁定提示。
 * Docker 不可用时由 Testcontainers 自动跳过（容器轨道）。
 * </p>
 */
class LoginLockTemporaryPgIT extends SharedPgItBase {
    @org.junit.jupiter.api.BeforeEach
    void activeTenantFixture() {
        cn.ac.fage.accessmesh.access.it.TenantTestSupport.enableFixture(jdbc,stringRedisTemplate,1L);
    }


    private static final Long TENANT = 1L;
    private static final String INTERNAL_SECRET = TEST_INTERNAL_SECRET;


    /** Gateway 转发形态身份头（T-ACCESS-042：/api/access/** 统一内部密钥边界，MockMvc 直连按 Gateway 注入形态模拟）。 */
    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder gatewayHeaders(
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder builder, long userId) throws Exception {
return builder
            .header("X-Internal-Secret", INTERNAL_SECRET)
            .with(signedByGateway(String.valueOf(userId), String.valueOf(TENANT)));
    }
    private static final String PASSWORD = "Pass@123";
    /** 每用例独立用户名（UUID），避免 Redis 失败计数与租户内唯一约束跨用例冲突 */
    private static final java.util.concurrent.atomic.AtomicLong USER_SEQ = new java.util.concurrent.atomic.AtomicLong();

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    private final ObjectMapper mapper = JsonMapper.builder().configureForJackson2().build();

    /** 真实验证码 + 单次登录请求，返回信封 body。 */
    private JsonNode login(String username, String password) throws Exception {
        String captchaId = UUID.randomUUID().toString();
        String captchaCode = "5926";
        stringRedisTemplate.opsForValue().set("captcha:" + captchaId, captchaCode, 5, TimeUnit.MINUTES);
        MvcResult result = mockMvc.perform(post("/api/access/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of(
                    "tenantCode", cn.ac.fage.accessmesh.access.it.TenantTestSupport.CODE, "username", username, "password", password,
                    "captchaId", captchaId, "captchaCode", captchaCode, "clientId", "console"))))
            .andExpect(status().isOk())
            .andReturn();
        return mapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    /** 每用例独立用户（独立 id + 独立 username），返回 userId。 */
    private long insertUser(String name) {
        long id = 920600L + USER_SEQ.incrementAndGet();
        String username = "pglock_" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.update(
            "INSERT INTO sys_user (id, tenant_id, username, password, name, status, user_type, force_reset_pwd) "
                + "VALUES (?, ?, ?, ?, ?, 1, 3, false)",
            id, TENANT, username, cn.dev33.satoken.secure.BCrypt.hashpw(PASSWORD), name);
        return id;
    }

    private String usernameOf(long userId) {
        return jdbc.queryForObject(
            "SELECT username FROM sys_user WHERE id = ? AND tenant_id = ?", String.class, userId, TENANT);
    }

    private Integer dbStatus(long userId) {
        return jdbc.queryForObject(
            "SELECT status FROM sys_user WHERE id = ? AND tenant_id = ?", Integer.class, userId, TENANT);
    }

    @Test
    @DisplayName("失败 5 次锁拒（10004）不落库；键过期自动恢复；锁定拒绝输出失败日志")
    void lockIsTemporaryCountKeyOnlyAndRecoversAfterExpiry() throws Exception {
        long userId = insertUser("特征测试-临时锁定");
        String username = usernameOf(userId);
        String lockKey = "login:fail:1:" + username;

        // 连续 5 次错误密码：计数键 1→5，sys_user.status 不被任何一次失败改写
        for (int i = 1; i <= 5; i++) {
            JsonNode fail = login(username, "wrong-" + i);
            assertThat(fail.get("code").asInt()).isEqualTo(10005);
            assertThat(dbStatus(userId)).as("第 %d 次失败后 status 仍为 1（锁定不落库）", i).isEqualTo(1);
        }
        assertThat(stringRedisTemplate.opsForValue().get(lockKey)).isEqualTo("5");
        // 计数键必须带 TTL（Lua INCR+EXPIRE）：剩余 TTL 即剩余锁定时长，永不过期键会使锁定变永久
        assertThat(stringRedisTemplate.getExpire(lockKey, TimeUnit.SECONDS))
            .as("失败计数键应带正 TTL").isPositive();

        // 第 6 次正确密码：凭计数键拒绝（10004），仍不落库，且输出一条锁定失败日志
        JsonNode locked;
        try (var logs = LogCapture.warn(AuthAppServiceImpl.class)) {
            locked = login(username, PASSWORD);
            assertThat(logs.linesStartingWith("LOGIN_FAILED")).singleElement().asString()
                .as("锁定拒绝输出 LOGIN_FAILED WARN，原因表达临时锁定")
                .contains("username=" + username + " reason=登录失败次数过多，账号临时锁定 clientIp=");
        }
        assertThat(locked.get("code").asInt()).isEqualTo(10004);
        assertThat(locked.get("message").asText()).contains("30分钟").contains("临时锁定");
        assertThat(dbStatus(userId)).isEqualTo(1);

        // 键过期（DEL 模拟 TTL 到期）→ 正确密码自动恢复可登录，成功后清除计数键
        stringRedisTemplate.delete(lockKey);
        JsonNode recovered = login(username, PASSWORD);
        assertThat(recovered.get("code").asInt()).isEqualTo(200);
        assertThat(stringRedisTemplate.opsForValue().get(lockKey)).isNull();
        assertThat(dbStatus(userId)).isEqualTo(1);
    }

    @Test
    @DisplayName("先判锁再验密（T-ACCESS-182）：锁定期内错误密码同样 10004，不累加计数、不延长锁定")
    void lockedAccountIsRejectedBeforePasswordWorkWithoutExtendingTheLock() throws Exception {
        long userId = insertUser("特征测试-锁前置");
        String username = usernameOf(userId);
        String lockKey = "login:fail:1:" + username;
        for (int i = 1; i <= 5; i++) login(username, "wrong-" + i);
        long lockedFor = stringRedisTemplate.getExpire(lockKey, TimeUnit.SECONDS);

        JsonNode rejected = login(username, "wrong-again");

        assertThat(rejected.get("code").asInt()).isEqualTo(10004);
        assertThat(stringRedisTemplate.opsForValue().get(lockKey)).isEqualTo("5");
        assertThat(stringRedisTemplate.getExpire(lockKey, TimeUnit.SECONDS)).isLessThanOrEqualTo(lockedFor);
        assertThat(dbStatus(userId)).isEqualTo(1);
    }

    @Test
    @DisplayName("触锁刷新完整锁定窗口（T-ACCESS-182）：统计窗口只剩 30 秒时第 5 次失败，锁定仍持续约 30 分钟")
    void reachingThresholdRefreshesTheFullLockWindow() throws Exception {
        long userId = insertUser("特征测试-触锁刷新");
        String username = usernameOf(userId);
        String lockKey = "login:fail:1:" + username;
        stringRedisTemplate.opsForValue().set(lockKey, "4", java.time.Duration.ofSeconds(30));

        assertThat(login(username, "wrong-once").get("code").asInt()).isEqualTo(10005);
        // 原脚本只在首次失败时设过期时间：此时锁定会随 30 秒后的键过期一起解除
        assertThat(stringRedisTemplate.getExpire(lockKey, TimeUnit.SECONDS)).isGreaterThan(1740);
        assertThat(login(username, PASSWORD).get("code").asInt()).isEqualTo(10004);
    }

    @Test
    @DisplayName("既停用又锁定：锁定期内返回 10004，锁定解除后才披露停用 10003")
    void temporaryLockIsReportedBeforeDisabledStatus() throws Exception {
        long userId = insertUser("特征测试-停用与锁定");
        String username = usernameOf(userId);
        String lockKey = "login:fail:1:" + username;
        stringRedisTemplate.opsForValue().set(lockKey, "5", java.time.Duration.ofMinutes(30));
        jdbc.update("UPDATE sys_user SET status = 0 WHERE id = ? AND tenant_id = ?", userId, TENANT);

        assertThat(login(username, PASSWORD).get("code").asInt()).isEqualTo(10004);

        stringRedisTemplate.delete(lockKey);
        assertThat(login(username, PASSWORD).get("code").asInt()).isEqualTo(10003);
    }

    @Test
    @DisplayName("/api/access/user/update status 仅接纳 0/1：status=2 拒绝（10008）且库值不变；合法值自身写须持 USER:ENABLE")
    void userUpdateRejectsStatusOutsideZeroAndOne() throws Exception {
        long userId = insertUser("特征测试-status收口");
        String username = usernameOf(userId);

        JsonNode loginBody = login(username, PASSWORD);
        assertThat(loginBody.get("code").asInt()).isEqualTo(200);
        String token = loginBody.get("data").get("accessToken").asText();

        // 非法值域校验先于门禁（T-PERM-067 对齐 updateStatus 先验参后门禁）：
        // 无操作授权主体 status=2 仍得 10008 业务拒绝而非安全拒绝
        MvcResult rejected = mockMvc.perform(gatewayHeaders(post("/api/access/user/update"), userId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of("id", userId, "status", 2))))
            .andExpect(status().isOk())
            .andReturn();
        JsonNode rejectBody = mapper.readTree(
            rejected.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertThat(rejectBody.get("code").asInt()).isEqualTo(10008);
        assertThat(rejectBody.get("message").asText()).contains("0(停用)或1(启用)");
        assertThat(dbStatus(userId)).as("status=2 被拒后库值不变").isEqualTo(1);

        // 合法值 1 自身写不豁免：零 USER:ENABLE 授权 → 安全拒绝且库值不变
        // （T-PERM-067 Q-002 收窄——旧实现自身全免幂等写回成功，本段为新语义锁）
        mockMvc.perform(gatewayHeaders(post("/api/access/user/update"), userId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of("id", userId, "status", 1))))
            .andExpect(status().isForbidden());
        assertThat(dbStatus(userId)).as("无操作授权自身启停被拒后库值不变").isEqualTo(1);
    }
}
