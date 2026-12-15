package cn.ac.fage.accessmesh.access;

import tools.jackson.databind.json.JsonMapper;

import cn.ac.fage.accessmesh.access.user.entity.SysUser;
import cn.ac.fage.accessmesh.access.auth.service.domain.OAuth2ClientDomainService;
import cn.ac.fage.accessmesh.access.user.service.domain.UserDomainService;
import cn.ac.fage.accessmesh.access.org.service.domain.UserOrgDomainService;
import cn.ac.fage.accessmesh.access.menu.service.UserMenuQueryAppService;
import cn.dev33.satoken.stp.StpUtil;
import cn.dev33.satoken.dao.SaTokenDao;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import static org.awaitility.Awaitility.await;
import cn.dev33.satoken.dao.SaTokenDaoDefaultImpl;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static cn.ac.fage.accessmesh.access.it.GatewayTestSignatures.PUBLIC_KEYS;
import cn.ac.fage.accessmesh.access.it.OAuth2TestSigningKeys;

/**
 * 平台用户会话生命周期测试——登录签发、身份绑定、绝对失效、注销（T-ACCESS-011 验收 8）。
 * <p>
 * 用户决策（2026-08-22）：运行时失效语义用缩短配置验证（真实等待 30 分钟/2 小时不可行），
 * 生产权威值 7200/1800 由 AccessServiceApplicationTest / GatewayApplicationConfigTest
 * 的配置级断言钉住。本类 sa-token.timeout=4（绝对）、active-timeout=10（放宽），
 * 隔离验证「绝对失效」语义：持续活跃也不能续命超过 timeout。
 * 无操作 30 分钟失效语义由 {@link PlatformSessionIdleTimeoutTest} 以
 * active-timeout=2 放宽 timeout 的对称配置验证。
 * </p>
 * <p>
 * 会话存储使用内存 SaTokenDao（@Primary 替换 redis-jackson dao）——
 * 令牌校验/会话读取键语义与共享 Redis 一致（同一 token-name/loginType），
 * Gateway 侧对等校验见 gateway AuthTokenFilterTest（双端结果一致性的组合证据）。
 * </p>
 */
@SpringBootTest(
    classes = {AccessServiceApplication.class, AccessServiceApplicationTest.TestDataSourceConfig.class,
        PlatformSessionAbsoluteTimeoutTest.InMemorySessionDaoConfig.class},
    webEnvironment = SpringBootTest.WebEnvironment.MOCK
)
@AutoConfigureMockMvc
@TestPropertySource(properties = {
    // H2 内存库无 Flyway 支持模块（V1 为 PostgreSQL 专用 DDL）：上下文装配轨关闭应用启动自动迁移
    "spring.flyway.enabled=false",
    "spring.config.import=optional:classpath:/test-nacos-dummy.yml",
    "spring.cloud.nacos.config.enabled=false",
    "spring.cloud.nacos.config.import-check.enabled=false",
    "spring.cloud.nacos.discovery.enabled=false",
    "accessmesh.sync.scheduler.enabled=false", "access.tenant.gate-repair.enabled=false",
    "spring.autoconfigure.exclude=org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration,org.springframework.boot.data.redis.autoconfigure.DataRedisRepositoriesAutoConfiguration,org.redisson.spring.starter.RedissonAutoConfigurationV4,com.alibaba.cloud.nacos.NacosConfigAutoConfiguration,com.alibaba.cloud.nacos.NacosDiscoveryAutoConfiguration,com.alibaba.cloud.nacos.discovery.NacosDiscoveryClientConfiguration",
    "mybatis-flex.configuration.map-underscore-to-camel-case=true",
    "logging.level.cn.ac.fage.accessmesh=WARN",
    "JWT_SECRET_KEY=test-jwt-secret-for-session-lifecycle",
    "ACCESSMESH_SIGNATURE_PUBLIC_KEYS=" + PUBLIC_KEYS,
    // 标准 OAuth2/OIDC 协议面（T-ACCESS-183）：对外地址与 RS256 签名密钥无默认值，未启用 test profile 的上下文须显式提供
    "ACCESS_OAUTH2_PUBLIC_BASE_URL=" + OAuth2TestSigningKeys.PUBLIC_BASE_URL,
    "ACCESS_OAUTH2_SIGNING_ACTIVE_KID=" + OAuth2TestSigningKeys.KID,
    "ACCESS_OAUTH2_SIGNING_KEYS=" + OAuth2TestSigningKeys.SIGNING_KEYS,
    "PERM_INTERNAL_SECRET=test-internal-secret-for-session-lifecycle",
    // 缩短配置（用户决策）：4 秒绝对失效；active-timeout 放宽到 10s 隔离绝对语义
    "sa-token.timeout=4",
    "sa-token.active-timeout=10"
})
class PlatformSessionAbsoluteTimeoutTest {

    private static final ObjectMapper MAPPER = JsonMapper.builder().configureForJackson2().build();
    private static final String PASSWORD = "Pass@123";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private UserDomainService userDomainService;
    @MockitoBean
    private UserOrgDomainService userOrgDomainService;
    @MockitoBean
    private OAuth2ClientDomainService oauth2ClientDomainService;
    @MockitoBean
    private UserMenuQueryAppService userMenuQueryService;
    /** 验证码/失败计数 Redis：mock（验证码脚本返回固定值）。 */
    @MockitoBean
    private StringRedisTemplate stringRedisTemplate;
    /** 认证限流器另有专项测试；本类的 StringRedisTemplate 是 mock，真实限流器无法判定，故一并替换为放行。 */
    @MockitoBean
    private cn.ac.fage.accessmesh.access.auth.security.AuthRateLimiter rateLimiter;

    @MockitoBean
    private cn.ac.fage.accessmesh.access.user.mapper.SysUserMapper userMapper;
    @MockitoBean
    private cn.ac.fage.accessmesh.access.engine.AdminPermissionValidator permissionValidator;
    @MockitoBean
    private cn.ac.fage.accessmesh.access.infrastructure.PasswordResetLockSupport passwordResetLocks;
    @MockitoBean
    private cn.ac.fage.accessmesh.access.org.service.domain.OrgTreeConfigDomainService orgTreeConfigDomainService;


    @MockitoBean
    private cn.ac.fage.accessmesh.access.tenant.service.domain.TenantDomainService tenants;
    @MockitoBean
    private cn.ac.fage.accessmesh.access.tenant.service.TenantAccessGuard tenantAccess;
    @org.junit.jupiter.api.BeforeEach
    void activeTenantFixture() {

        org.mockito.Mockito.when(tenants.findByCode(cn.ac.fage.accessmesh.access.it.TenantTestSupport.CODE))
            .thenReturn(cn.ac.fage.accessmesh.access.it.TenantTestSupport.activeTenant());
    }

    @TestConfiguration
    static class InMemorySessionDaoConfig {
        /** @Primary：SaBeanInject 按类型注入 dao，内存实现优先于 redis-jackson（mock 连接无真实存储）。 */
        @Bean
        @Primary
        SaTokenDao saTokenDao() {
            return new SaTokenDaoDefaultImpl();
        }
    }

    private SysUser mockUser() {
        SysUser user = new SysUser();
        user.setId(9L);
        user.setTenantId(1L);
        user.setUsername("alice");
        user.setPassword(cn.dev33.satoken.secure.BCrypt.hashpw(PASSWORD));
        user.setStatus(1);
        user.setForceResetPwd(false);
        user.setCredentialVersion(1L);
        return user;
    }

    /** 走真实 /auth/login 签发链路（验证码脚本 mock、领域服务 mock、真实会话写入）。 */
    private String login() throws Exception {
        return login(mockUser());
    }

    private String login(SysUser user) throws Exception {
        when(userDomainService.lockValidByUsername(1L, user.getUsername())).thenReturn(user);
        when(stringRedisTemplate.execute(any(DefaultRedisScript.class), anyList())).thenReturn("8888");
        // 登录链路锁定判定/清除走 LoginFailureStore（opsForValue.get / delete），mock 掉（get 默认 null=未锁定）
        org.springframework.data.redis.core.ValueOperations<String, String> valueOperations =
            org.mockito.Mockito.mock(org.springframework.data.redis.core.ValueOperations.class);
        org.mockito.Mockito.lenient().when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        org.mockito.Mockito.lenient().when(valueOperations.get(anyString())).thenReturn(null);

        MvcResult result = mockMvc.perform(post("/api/access/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(MAPPER.writeValueAsString(java.util.Map.of(
                    "tenantCode", cn.ac.fage.accessmesh.access.it.TenantTestSupport.CODE, "username", user.getUsername(), "password", PASSWORD,
                    "captchaId", "cap-1", "captchaCode", "8888", "clientId", "console"))))
            .andExpect(status().isOk())
            .andReturn();
        JsonNode body = MAPPER.readTree(result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
        assertThat(body.get("code").asInt()).isEqualTo(200);
        // expiresIn 单一权威来源 = sa-token.timeout（测试上下文缩短为 4）
        assertThat(body.get("data").get("expiresIn").asLong())
            .as("LoginResp.expiresIn 必须等于 sa-token.timeout（当前测试配置 4s）")
            .isEqualTo(4);
        return body.get("data").get("accessToken").asText();
    }

    private int userinfoStatus(String token) throws Exception {
        return mockMvc.perform(post("/api/access/auth/userinfo")
                                .header("Authorization", "Bearer " + token))
            .andReturn().getResponse().getStatus();
    }

    @Test
    void adminPasswordResetRevokesAllTargetSessionsButKeepsAdminSession() throws Exception {
        String first = login();
        String second = login();
        SysUser target = mockUser();
        when(userDomainService.selectValidById(1L, 9L)).thenReturn(target);
        when(userDomainService.lockValidById(1L, 9L)).thenReturn(target);
        SysUser admin = mockUser();
        admin.setId(900L);
        admin.setUsername("administrator");
        String adminToken = login(admin);
        when(userDomainService.selectValidById(1L, 900L)).thenReturn(admin);
        assertThat(userinfoStatus(first)).isEqualTo(200);
        assertThat(userinfoStatus(second)).isEqualTo(200);

        mockMvc.perform(post("/api/access/user/reset-password")
                .header("Authorization", "Bearer " + adminToken)
                .header("X-Internal-Secret", "test-internal-secret-for-session-lifecycle")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"userId\":9,\"newPassword\":\"Replacement123!\"}"))
            .andExpect(status().isOk())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code").value(200));

        assertThat(StpUtil.getLoginIdByToken(first)).isNull();
        assertThat(StpUtil.getLoginIdByToken(second)).isNull();
        assertThat(userinfoStatus(first)).isEqualTo(401);
        assertThat(userinfoStatus(second)).isEqualTo(401);
        assertThat(userinfoStatus(adminToken)).isEqualTo(200);
        // 2026-10-06 逐任务评审 P1-3：resetPassword 改触达列 patch 写（UpdateEntity 代理，
        // 凭据三列专属）——不再整实体回写，验证迁移为捕获 patch 断言密码已更新
        var cap = org.mockito.ArgumentCaptor.forClass(
            cn.ac.fage.accessmesh.access.user.entity.SysUser.class);
        org.mockito.Mockito.verify(userMapper).update(cap.capture());
        org.assertj.core.api.Assertions.assertThat(cap.getValue().getPassword()).isNotBlank();
        org.assertj.core.api.Assertions.assertThat(cap.getValue().getId()).isEqualTo(target.getId());
    }

    @Test
    @DisplayName("登录签发：/auth/login 200，accessToken 非空且 expiresIn=缩短后的 timeout（单一来源）")
    void loginIssuesToken_expiresInFollowsSaTokenTimeout() throws Exception {
        String token = login();
        assertThat(token).isNotBlank();

        // 立即身份绑定：真实会话经拦截器绑定（非 mock AuthAppService）
        SysUser user = mockUser();
        when(userDomainService.selectValidById(anyLong(), anyLong())).thenReturn(user);

        int status = userinfoStatus(token);
        assertThat(status).as("刚签发的令牌 userinfo 必须 200（绑定成功），实际 %s", status).isEqualTo(200);
    }

    @Test
    @DisplayName("真实请求续写活动时间但不延长绝对 TTL，到期后 401")
    void absoluteTimeout_invalidatesDespiteContinuousActivity() throws Exception {
        String token = login();
        SysUser user = mockUser();
        when(userDomainService.selectValidById(anyLong(), anyLong())).thenReturn(user);
        AtomicInteger successfulRequests = new AtomicInteger();
        await().pollInSameThread().pollInterval(Duration.ofMillis(100)).atMost(Duration.ofSeconds(10))
            .until(() -> {
                long remainingBefore = StpUtil.getTokenTimeout(token);
                long requestStarted = System.currentTimeMillis();
                int status = userinfoStatus(token);
                long remainingAfter = StpUtil.getTokenTimeout(token);
                if (status == 401) {
                    assertThat(remainingAfter).as("必须实际达到绝对过期，不能把其他 401 当作到期").isEqualTo(SaTokenDao.NOT_VALUE_EXPIRE);
                    return true;
                }
                assertThat(status).isEqualTo(200);
                successfulRequests.incrementAndGet();
                assertThat(remainingAfter).as("活动请求不得延长令牌绝对 TTL").isLessThanOrEqualTo(remainingBefore);
                long refreshed = StpUtil.stpLogic.getTokenLastActiveTime(token);
                // 响应成功后令牌可能恰好到期；不再在绝对边界前强行断言仍有时间戳。
                if (refreshed != SaTokenDao.NOT_VALUE_EXPIRE) {
                    assertThat(refreshed).as("成功请求确实续写活动时间").isGreaterThanOrEqualTo(requestStarted);
                }
                return false;
            });
        assertThat(successfulRequests.get()).as("必须经过正常活跃请求再观察绝对到期").isPositive();
    }

    @Test
    @DisplayName("注销：/auth/logout 后同一令牌立即 401")
    void logout_invalidatesTokenImmediately() throws Exception {
        String token = login();
        SysUser user = mockUser();
        when(userDomainService.selectValidById(anyLong(), anyLong())).thenReturn(user);
        assertThat(userinfoStatus(token)).isEqualTo(200);

        mockMvc.perform(post("/api/access/auth/logout")
                                .header("Authorization", "Bearer " + token))
            .andExpect(status().isOk());

        assertThat(userinfoStatus(token)).as("注销后同一令牌必须立即 401").isEqualTo(401);
    }
}
