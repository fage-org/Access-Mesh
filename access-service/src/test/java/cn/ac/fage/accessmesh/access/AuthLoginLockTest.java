package cn.ac.fage.accessmesh.access;

import tools.jackson.databind.json.JsonMapper;

import cn.ac.fage.accessmesh.access.user.entity.SysUser;
import cn.ac.fage.accessmesh.access.audit.service.domain.LoginLogDomainService;
import cn.ac.fage.accessmesh.access.audit.service.domain.LoginLogDomainService.LoginLogEntry;
import cn.ac.fage.accessmesh.access.auth.service.domain.OAuth2ClientDomainService;
import cn.ac.fage.accessmesh.access.user.service.domain.UserDomainService;
import cn.ac.fage.accessmesh.access.org.service.domain.UserOrgDomainService;
import cn.ac.fage.accessmesh.access.menu.service.UserMenuQueryAppService;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import cn.dev33.satoken.dao.SaTokenDao;
import cn.dev33.satoken.dao.SaTokenDaoDefaultImpl;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 登录临时锁定语义单测（T-ADMIN-022：计数键即锁，不落库）。
 * <p>
 * 固化四个不变量（内存 SaTokenDao + mock 领域服务，同
 * {@link PlatformSessionIdleTimeoutTest} 模式；真实 PG/Redis 两侧由
 * LoginLockTemporaryPgIT 覆盖）：
 * <ol>
 *   <li>计数达阈值（≥5）→ 拒绝登录（10004），不写 sys_user.status（锁定不再落库），
 *       且补记登录失败日志（failReason=临时锁定）</li>
 *   <li>计数键过期（GET null）→ 可正常登录，登录成功清除计数键</li>
 *   <li>锁定检查只读（GET）：任何路径都不经 increment(key, 0) 产生无 TTL 零值键</li>
 *   <li>阈值未达（计数&lt;5）→ 不拦截，正常走密码校验</li>
 * </ol>
 */
@SpringBootTest(
    classes = {AccessServiceApplication.class, AccessServiceApplicationTest.TestDataSourceConfig.class,
        AuthLoginLockTest.InMemorySessionDaoConfig.class},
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
    "JWT_SECRET_KEY=test-jwt-secret-for-login-lock-0123456789",
    "ACCESSMESH_SIGNATURE_SECRET=test-signature-secret-for-login-lock",
    "PERM_INTERNAL_SECRET=test-internal-secret-for-login-lock",
    "sa-token.timeout=300",
    "sa-token.active-timeout=300"
})
class AuthLoginLockTest {

    @Test
    void failedLoginAuditsOutsideTheLoginTransactionButStillLocksInsideIt() throws Exception {
        stubRedis();
        var lockInTransaction = new java.util.concurrent.atomic.AtomicBoolean();
        var auditInTransaction = new java.util.concurrent.atomic.AtomicBoolean(true);
        when(userDomainService.lockValidByUsername(1L, USERNAME)).thenAnswer(invocation -> {
            lockInTransaction.set(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            return enabledUser();
        });
        org.mockito.Mockito.doAnswer(invocation -> {
            auditInTransaction.set(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            return null;
        }).when(loginLogDomainService).recordLoginLog(any());
        assertThat(login("WrongPassword9").path("code").asInt()).isEqualTo(10005);
        verify(loginLogDomainService).recordLoginLog(any());
        assertThat(lockInTransaction).isTrue();
        assertThat(auditInTransaction).isFalse();
    }

    private static final ObjectMapper MAPPER = JsonMapper.builder().configureForJackson2().build();
    private static final String PASSWORD = "Pass@123";
    private static final String USERNAME = "bob";
    private static final String LOCK_KEY = "login:fail:1:" + USERNAME;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    @org.springframework.beans.factory.annotation.Qualifier("requestMappingHandlerMapping")
    private org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping handlerMapping;

    @MockitoBean
    private UserDomainService userDomainService;
    @MockitoBean
    private UserOrgDomainService userOrgDomainService;
    @MockitoBean
    private OAuth2ClientDomainService oauth2ClientDomainService;
    @MockitoBean
    private LoginLogDomainService loginLogDomainService;
    @MockitoBean
    private UserMenuQueryAppService userMenuQueryService;
    @MockitoBean
    private StringRedisTemplate stringRedisTemplate;

    @MockitoBean
    private cn.ac.fage.accessmesh.access.tenant.service.domain.TenantDomainService tenants;
    @MockitoBean
    private cn.ac.fage.accessmesh.access.tenant.service.TenantAccessGuard tenantAccess;
    @org.junit.jupiter.api.BeforeEach
    void activeTenantFixture() {
        org.mockito.Mockito.when(tenantAccess.captureLoginProcess(org.mockito.ArgumentMatchers.anyLong(),org.mockito.ArgumentMatchers.anyLong()))
            .thenReturn("a".repeat(40));
        org.mockito.Mockito.when(tenants.findByCode(cn.ac.fage.accessmesh.access.it.TenantTestSupport.CODE))
            .thenReturn(cn.ac.fage.accessmesh.access.it.TenantTestSupport.activeTenant());
    }

    @TestConfiguration
    static class InMemorySessionDaoConfig {
        @Bean
        @Primary
        SaTokenDao saTokenDao() {
            return new SaTokenDaoDefaultImpl();
        }
    }

    private SysUser enabledUser() {
        SysUser user = new SysUser();
        user.setId(7L);
        user.setTenantId(1L);
        user.setUsername(USERNAME);
        user.setPassword(cn.dev33.satoken.secure.BCrypt.hashpw(PASSWORD));
        user.setStatus(1);
        user.setForceResetPwd(false);
        return user;
    }

    /** captcha Lua（2 参 execute）返回 "8888"；锁定检查走 opsForValue.get。 */
    @SuppressWarnings("unchecked")
    private ValueOperations<String, String> stubRedis() {
        when(stringRedisTemplate.execute(any(DefaultRedisScript.class), anyList())).thenReturn("8888");
        ValueOperations<String, String> valueOperations = mock(ValueOperations.class);
        lenient().when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        return valueOperations;
    }

    private JsonNode login(String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/access/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(MAPPER.writeValueAsString(java.util.Map.of(
                    "tenantCode", cn.ac.fage.accessmesh.access.it.TenantTestSupport.CODE, "username", USERNAME, "password", password,
                    "captchaId", "cap-1", "captchaCode", "8888", "clientId", "console"))))
            .andExpect(status().isOk())
            .andReturn();
        return MAPPER.readTree(result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
    }

    @Test
    void missingUserAndWrongPasswordExposeSameCodeAndMessage() throws Exception {
        stubRedis();
        when(userDomainService.lockValidByUsername(1L, USERNAME)).thenReturn(null, enabledUser());
        JsonNode missing = login("wrong-password");
        JsonNode incorrect = login("wrong-password");
        assertThat(missing.path("code").asInt()).isEqualTo(10005).isEqualTo(incorrect.path("code").asInt());
        assertThat(missing.path("message").asText()).isEqualTo(incorrect.path("message").asText());
    }

    @Test
    @DisplayName("停用先序探测关闭（2026-10-06 拍板移序）：停用账号+错误密码 → 10005 同码，不披露停用")
    void disabledUserWithWrongPassword_returnsPasswordIncorrectOnly() throws Exception {
        SysUser user = enabledUser();
        user.setStatus(0);
        when(userDomainService.lockValidByUsername(1L, USERNAME)).thenReturn(user);
        stubRedis();
        JsonNode body = login(PASSWORD + "x");
        assertThat(body.path("code").asInt()).isEqualTo(10005);
        // 密码失败照常推进计数（旧实现此形态返回 10003 且不计数——红跑实证差异点）
        verify(stringRedisTemplate, times(1)).execute(any(DefaultRedisScript.class), anyList(), any());
        // 审计 failReason 为密码错误：停用状态不再经错误码/日志双面披露
        ArgumentCaptor<LoginLogEntry> captor = ArgumentCaptor.forClass(LoginLogEntry.class);
        verify(loginLogDomainService).recordLoginLog(captor.capture());
        assertThat(captor.getValue().failReason()).isEqualTo("密码错误");
    }

    @Test
    @DisplayName("锁定期错误密码同码（移序副面）：计数已满+错误密码 → 10005 且计数继续推进（锁窗延长）")
    void lockedAccountWithWrongPassword_returnsPasswordIncorrectAndKeepsCounting() throws Exception {
        SysUser user = enabledUser();
        when(userDomainService.lockValidByUsername(1L, USERNAME)).thenReturn(user);
        ValueOperations<String, String> valueOperations = stubRedis();
        when(valueOperations.get(LOCK_KEY)).thenReturn("5");
        assertThat(login("wrong-password").path("code").asInt()).isEqualTo(10005);
        verify(stringRedisTemplate, times(1)).execute(any(DefaultRedisScript.class), anyList(), any());
    }

    @Test
    @DisplayName("验证码失败不计入失败锁（免验证码零成本锁号回退）：拒绝前置+留审计、不动计数键")
    void invalidCaptchaRejectsWithoutLockCountingBeforeUserLookup() throws Exception {
        stubRedis();
        when(stringRedisTemplate.execute(any(DefaultRedisScript.class), anyList())).thenReturn(null);
        assertThat(login(PASSWORD).path("code").asInt()).isEqualTo(10901);
        // 失败计数 Lua（3 参 execute）不得被触发——验证码失败不推进锁号（2026-10-06 拍板恢复改前语义）
        verify(stringRedisTemplate, never()).execute(any(DefaultRedisScript.class), anyList(), any());
        verify(userDomainService, never()).lockValidByUsername(anyLong(), anyString());
        // 留痕不变：验证码失败仍写登录失败日志
        ArgumentCaptor<LoginLogEntry> captor = ArgumentCaptor.forClass(LoginLogEntry.class);
        verify(loginLogDomainService).recordLoginLog(captor.capture());
        assertThat(captor.getValue().failReason()).contains("验证码");
        assertThat(captor.getValue().status()).isEqualTo(0);
        assertThat(captor.getValue().userId()).isNull();
    }

    @Test
    @DisplayName("不存在用户不披露锁定状态（移序）：阈值计数下错误密码仍 10005 同码、计数照常推进")
    void missingUserKeepsSharedCountingWithoutLockDisclosure() throws Exception {
        ValueOperations<String, String> values = stubRedis();
        when(values.get(LOCK_KEY)).thenReturn("5");
        when(userDomainService.lockValidByUsername(1L, USERNAME)).thenReturn(null);
        assertThat(login("wrong-password").path("code").asInt()).isEqualTo(10005);
        verify(stringRedisTemplate, times(1)).execute(any(DefaultRedisScript.class), anyList(), any());
    }

    @Test
    @DisplayName("计数达阈值：正确密码也拒绝（10004），status 不被修改，补记临时锁定失败日志")
    void lockedThresholdRejectsWithoutPersisting() throws Exception {
        SysUser user = enabledUser();
        when(userDomainService.lockValidByUsername(1L, USERNAME)).thenReturn(user);
        ValueOperations<String, String> valueOperations = stubRedis();
        when(valueOperations.get(LOCK_KEY)).thenReturn("5");

        JsonNode body = login(PASSWORD);

        assertThat(body.get("code").asInt()).isEqualTo(10004);
        assertThat(body.get("message").asText()).contains("30分钟").contains("临时锁定");
        // 锁定不再落库：sys_user.status 不被任何路径修改
        verify(userDomainService, never()).update(any(SysUser.class));
        verify(userDomainService, never()).batchUpdateStatus(anyLong(), anyList(), anyInt());
        // 拒绝发生前置，失败计数 Lua（3 参 execute）不应再累加
        verify(stringRedisTemplate, never()).execute(any(DefaultRedisScript.class), anyList(), any());
        // 补记登录失败日志：failReason 表达临时锁定，userId 回填真实用户
        ArgumentCaptor<LoginLogEntry> captor = ArgumentCaptor.forClass(LoginLogEntry.class);
        verify(loginLogDomainService).recordLoginLog(captor.capture());
        assertThat(captor.getValue().failReason()).contains("临时锁定");
        assertThat(captor.getValue().status()).isEqualTo(0);
        assertThat(captor.getValue().userId()).isEqualTo(7L);
    }

    @Test
    @DisplayName("计数键过期（GET null）：锁定自动解除，正确密码可登录且清除计数键")
    void lockExpiryAllowsLoginAndClearsKey() throws Exception {
        SysUser user = enabledUser();
        when(userDomainService.lockValidByUsername(1L, USERNAME)).thenReturn(user);
        ValueOperations<String, String> valueOperations = stubRedis();
        when(valueOperations.get(LOCK_KEY)).thenReturn(null);

        JsonNode body = login(PASSWORD);

        assertThat(body.get("code").asInt()).isEqualTo(200);
        verify(stringRedisTemplate).delete(LOCK_KEY);
    }

    @Test
    @DisplayName("锁定检查只读：不存在用户登录不产生无 TTL 零值键（increment(key,0) 回归保护）")
    void unknownUserNeverCreatesZeroValueKey() throws Exception {
        when(userDomainService.lockValidByUsername(1L, USERNAME)).thenReturn(null);
        ValueOperations<String, String> valueOperations = stubRedis();
        when(valueOperations.get(LOCK_KEY)).thenReturn(null);

        JsonNode body = login("whatever");

        assertThat(body.get("code").asInt()).isEqualTo(10005);
        // GET 只读不建键；失败计数经 Lua INCR+EXPIRE（3 参 execute）恰好一次
        verify(valueOperations, never()).increment(anyString(), anyLong());
        verify(stringRedisTemplate, times(1)).execute(any(DefaultRedisScript.class), anyList(), any());
    }

    @Test
    @DisplayName("阈值未达（计数<5）：不拦截，正常走密码校验")
    void belowThresholdDoesNotBlock() throws Exception {
        SysUser user = enabledUser();
        when(userDomainService.lockValidByUsername(1L, USERNAME)).thenReturn(user);
        ValueOperations<String, String> valueOperations = stubRedis();
        when(valueOperations.get(LOCK_KEY)).thenReturn("4");

        JsonNode wrongPassword = login("wrong-password");
        assertThat(wrongPassword.get("code").asInt()).isEqualTo(10005);

        JsonNode correct = login(PASSWORD);
        assertThat(correct.get("code").asInt()).isEqualTo(200);
    }

    @Test
    @DisplayName("停用与临时锁定重叠：停用（管理员事实）优先，返回 10003 而非误导性的 10004")
    void disabledTakesPrecedenceOverTemporaryLock() throws Exception {
        SysUser user = enabledUser();
        user.setStatus(0);
        when(userDomainService.lockValidByUsername(1L, USERNAME)).thenReturn(user);
        ValueOperations<String, String> valueOperations = stubRedis();
        when(valueOperations.get(LOCK_KEY)).thenReturn("5");

        JsonNode body = login(PASSWORD);

        assertThat(body.get("code").asInt()).isEqualTo(10003);
        ArgumentCaptor<LoginLogEntry> captor = ArgumentCaptor.forClass(LoginLogEntry.class);
        verify(loginLogDomainService).recordLoginLog(captor.capture());
        assertThat(captor.getValue().failReason()).isEqualTo("用户已停用");
    }

    @Test
    @DisplayName("未定义状态值 fail-closed：status=2 脏数据按停用拒绝，不建立会话")
    void undefinedStatusFailsClosed() throws Exception {
        SysUser user = enabledUser();
        user.setStatus(2);
        when(userDomainService.lockValidByUsername(1L, USERNAME)).thenReturn(user);
        ValueOperations<String, String> valueOperations = stubRedis();
        when(valueOperations.get(LOCK_KEY)).thenReturn(null);

        JsonNode body = login(PASSWORD);

        assertThat(body.get("code").asInt()).isEqualTo(10003);
    }

    @Test
    void smsLoginEndpointIsNotRegistered() {
        assertThat(handlerMapping.getHandlerMethods().keySet().stream()
            .flatMap(mapping -> mapping.getPatternValues().stream()))
            .doesNotContain("/api/access/auth/login/sms");
    }
}
