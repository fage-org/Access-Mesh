package cn.ac.fage.accessmesh.access;

import tools.jackson.databind.json.JsonMapper;

import cn.ac.fage.accessmesh.access.user.entity.SysUser;
import cn.ac.fage.accessmesh.access.auth.service.domain.OAuth2ClientDomainService;
import cn.ac.fage.accessmesh.access.auth.security.AuthRateLimiter;
import cn.ac.fage.accessmesh.access.auth.service.impl.AuthAppServiceImpl;
import cn.ac.fage.accessmesh.access.user.service.domain.UserDomainService;
import cn.ac.fage.accessmesh.access.org.service.domain.UserOrgDomainService;
import cn.ac.fage.accessmesh.access.support.LogCapture;
import cn.ac.fage.accessmesh.access.menu.service.UserMenuQueryAppService;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import cn.dev33.satoken.dao.SaTokenDao;
import cn.dev33.satoken.dao.SaTokenDaoDefaultImpl;
import cn.dev33.satoken.secure.BCrypt;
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
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static cn.ac.fage.accessmesh.access.it.GatewayTestSignatures.PUBLIC_KEYS;
import cn.ac.fage.accessmesh.access.it.OAuth2TestSigningKeys;

/**
 * 登录临时锁定语义单测（T-ADMIN-022：计数键即锁，不落库）。
 * <p>
 * 固化以下不变量（内存 SaTokenDao + mock 领域服务，同
 * {@link PlatformSessionIdleTimeoutTest} 模式；真实 PG/Redis 两侧由
 * LoginLockTemporaryPgIT 覆盖）：
 * <ol>
 *   <li>计数达阈值（≥5）→ 拒绝登录（10004），不写 sys_user.status（锁定不再落库），
 *       且输出登录失败日志（reason=临时锁定）</li>
 *   <li>先判锁再验密（T-ACCESS-182）：锁定期内不加载用户、不执行 BCrypt，错误密码同样返回 10004
 *       且不再累加计数——锁定判定与账号是否存在、密码是否正确、账号是否停用均无关</li>
 *   <li>计数键过期（GET null）→ 可正常登录，登录成功清除计数键</li>
 *   <li>锁定检查只读（GET）：任何路径都不经 increment(key, 0) 产生无 TTL 零值键</li>
 *   <li>阈值未达（计数&lt;5）→ 不拦截，正常走密码校验；停用提示仍只在密码正确后披露</li>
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
    "ACCESSMESH_SIGNATURE_PUBLIC_KEYS=" + PUBLIC_KEYS,
    // 标准 OAuth2/OIDC 协议面（T-ACCESS-183）：对外地址与 RS256 签名密钥无默认值，未启用 test profile 的上下文须显式提供
    "ACCESS_OAUTH2_PUBLIC_BASE_URL=" + OAuth2TestSigningKeys.PUBLIC_BASE_URL,
    "ACCESS_OAUTH2_SIGNING_ACTIVE_KID=" + OAuth2TestSigningKeys.KID,
    "ACCESS_OAUTH2_SIGNING_KEYS=" + OAuth2TestSigningKeys.SIGNING_KEYS,
    "PERM_INTERNAL_SECRET=test-internal-secret-for-login-lock",
    "sa-token.timeout=300",
    "sa-token.active-timeout=300"
})
class AuthLoginLockTest {

    @Test
    void failedLoginIsLoggedAndLockReadStaysInsideTheLoginTransaction() throws Exception {
        stubRedis();
        var lockInTransaction = new java.util.concurrent.atomic.AtomicBoolean();
        when(userDomainService.lockValidByUsername(1L, USERNAME)).thenAnswer(invocation -> {
            lockInTransaction.set(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            return enabledUser();
        });
        try (var logs = LogCapture.warn(AuthAppServiceImpl.class)) {
            assertThat(login("WrongPassword9").path("code").asInt()).isEqualTo(10005);
            // 每次密码拒绝输出一条 LOGIN_FAILED WARN（T-ACCESS-164）
            assertThat(logs.linesStartingWith("LOGIN_FAILED")).singleElement().asString()
                .startsWith("LOGIN_FAILED tenantId=1 clientId=console username=bob reason=密码错误 clientIp=");
        }
        assertThat(lockInTransaction).isTrue();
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
    private UserMenuQueryAppService userMenuQueryService;
    @MockitoBean
    private StringRedisTemplate stringRedisTemplate;
    /** 认证限流器另有专项测试；本类的 StringRedisTemplate 是 mock，真实限流器无法判定，故一并替换为放行。 */
    @MockitoBean
    private AuthRateLimiter rateLimiter;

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
        user.setCredentialVersion(1L);
        return user;
    }

    /** captcha Lua（无 ARGV 的 execute）返回 "8888"；锁定检查走 opsForValue.get。 */
    @SuppressWarnings("unchecked")
    private ValueOperations<String, String> stubRedis() {
        when(stringRedisTemplate.execute(any(DefaultRedisScript.class), anyList())).thenReturn("8888");
        ValueOperations<String, String> valueOperations = mock(ValueOperations.class);
        lenient().when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        return valueOperations;
    }

    /**
     * 失败计数脚本的调用次数。验证码消费脚本不带 ARGV，计数脚本带 ARGV（窗口秒数与阈值）：按「execute(script,
     * keys, args...) 是否带 ARGV」区分，不依赖可变参数匹配——never 断言写死参数个数时，脚本一改入参就会空转。
     */
    private long failureCountScriptCalls() {
        return org.mockito.Mockito.mockingDetails(stringRedisTemplate).getInvocations().stream()
            .filter(call -> call.getMethod().getName().equals("execute") && call.getArguments().length > 3)
            .count();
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
        try (var logs = LogCapture.warn(AuthAppServiceImpl.class)) {
            JsonNode body = login(PASSWORD + "x");
            assertThat(body.path("code").asInt()).isEqualTo(10005);
            // 失败日志 reason 为密码错误：停用状态不再经错误码/日志双面披露
            assertThat(logs.linesStartingWith("LOGIN_FAILED")).singleElement().asString()
                .contains("username=bob reason=密码错误 clientIp=");
        }
        // 密码失败照常推进计数（旧实现此形态返回 10003 且不计数——红跑实证差异点）；
        // 计数脚本携带统计窗口秒数与锁定阈值（触锁按阈值刷新完整锁定 TTL，T-ACCESS-182）
        verify(stringRedisTemplate, times(1)).execute(any(DefaultRedisScript.class),
            eq(List.of(LOCK_KEY)), eq("1800"), eq("5"));
    }

    @Test
    @DisplayName("先判锁再验密（T-ACCESS-182）：锁定期错误密码 → 10004，不加载用户、不执行验密、不累加计数")
    void lockedAccountWithWrongPassword_isRejectedBeforeAnyPasswordWork() throws Exception {
        when(userDomainService.lockValidByUsername(1L, USERNAME)).thenReturn(enabledUser());
        ValueOperations<String, String> valueOperations = stubRedis();
        when(valueOperations.get(LOCK_KEY)).thenReturn("5");
        // 与平台侧同款直接断言：锁定期内没有任何 BCrypt 调用（含等成本 dummy 比对）
        try (var bcrypt = mockStatic(BCrypt.class); var logs = LogCapture.warn(AuthAppServiceImpl.class)) {
            assertThat(login("wrong-password").path("code").asInt()).isEqualTo(10004);
            bcrypt.verifyNoInteractions();
            assertThat(logs.linesStartingWith("LOGIN_FAILED")).singleElement().asString()
                .contains("username=bob reason=登录失败次数过多，账号临时锁定 clientIp=");
        }
        // 用户行未加载即无从取哈希验密（dummy 比对也在加载之后）：对已锁定账号不再消耗 BCrypt
        verify(userDomainService, never()).lockValidByUsername(anyLong(), anyString());
        // 锁定期内被前置拦截的请求不累加计数（旧实现在此返回 10005 并继续计数——红跑实证差异点）
        assertThat(failureCountScriptCalls()).isZero();
    }

    @Test
    @DisplayName("验证码失败不计入失败锁（免验证码零成本锁号回退）：拒绝前置+留日志、不动计数键")
    void invalidCaptchaRejectsWithoutLockCountingBeforeUserLookup() throws Exception {
        stubRedis();
        when(stringRedisTemplate.execute(any(DefaultRedisScript.class), anyList())).thenReturn(null);
        try (var logs = LogCapture.warn(AuthAppServiceImpl.class)) {
            assertThat(login(PASSWORD).path("code").asInt()).isEqualTo(10901);
            // 留痕不变：验证码失败仍输出登录失败日志
            assertThat(logs.linesStartingWith("LOGIN_FAILED")).singleElement().asString()
                .startsWith("LOGIN_FAILED tenantId=1 clientId=console username=bob reason=验证码错误 clientIp=");
        }
        // 失败计数 Lua 不得被触发——验证码失败不推进锁号（2026-10-06 拍板恢复改前语义）
        assertThat(failureCountScriptCalls()).isZero();
        verify(userDomainService, never()).lockValidByUsername(anyLong(), anyString());
    }

    @Test
    @DisplayName("锁定判定不区分账号是否存在：阈值计数下不存在的用户同样 10004，与存在账号同码")
    void missingUserIsRejectedLikeAnExistingOneWhileLocked() throws Exception {
        ValueOperations<String, String> values = stubRedis();
        when(values.get(LOCK_KEY)).thenReturn("5");
        when(userDomainService.lockValidByUsername(1L, USERNAME)).thenReturn(null);
        try (var bcrypt = mockStatic(BCrypt.class)) {
            assertThat(login("wrong-password").path("code").asInt()).isEqualTo(10004);
            bcrypt.verifyNoInteractions();
        }
        verify(userDomainService, never()).lockValidByUsername(anyLong(), anyString());
        assertThat(failureCountScriptCalls()).isZero();
    }

    @Test
    @DisplayName("计数达阈值：正确密码也拒绝（10004），status 不被修改，输出临时锁定失败日志")
    void lockedThresholdRejectsWithoutPersisting() throws Exception {
        SysUser user = enabledUser();
        when(userDomainService.lockValidByUsername(1L, USERNAME)).thenReturn(user);
        ValueOperations<String, String> valueOperations = stubRedis();
        when(valueOperations.get(LOCK_KEY)).thenReturn("5");

        try (var logs = LogCapture.warn(AuthAppServiceImpl.class)) {
            JsonNode body = login(PASSWORD);

            assertThat(body.get("code").asInt()).isEqualTo(10004);
            assertThat(body.get("message").asText()).contains("30分钟").contains("临时锁定");
            // 失败日志 reason 表达临时锁定
            assertThat(logs.linesStartingWith("LOGIN_FAILED")).singleElement().asString()
                .contains("username=bob reason=登录失败次数过多，账号临时锁定 clientIp=");
        }
        // 锁定不再落库：sys_user.status 不被任何路径修改
        verify(userDomainService, never()).update(any(SysUser.class));
        verify(userDomainService, never()).batchUpdateStatus(anyLong(), anyList(), anyInt());
        // 拒绝发生前置，失败计数 Lua 不应再累加
        assertThat(failureCountScriptCalls()).isZero();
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
        // GET 只读不建键；失败计数经 Lua INCR+EXPIRE（带窗口秒数与阈值的 execute）恰好一次
        verify(valueOperations, never()).increment(anyString(), anyLong());
        verify(stringRedisTemplate, times(1)).execute(any(DefaultRedisScript.class),
            eq(List.of(LOCK_KEY)), eq("1800"), eq("5"));
        // 同一次调用按重载也数得到：各用例的「计数脚本零调用」断言不是空转
        assertThat(failureCountScriptCalls()).isEqualTo(1);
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
    @DisplayName("停用与临时锁定重叠：先判锁，返回 10004（原停用优先的 10003 由 T-ACCESS-182 取代），不加载用户")
    void temporaryLockIsReportedBeforeDisabledStatus() throws Exception {
        when(userDomainService.lockValidByUsername(1L, USERNAME)).thenReturn(enabledUser());
        ValueOperations<String, String> valueOperations = stubRedis();
        when(valueOperations.get(LOCK_KEY)).thenReturn("5");

        try (var logs = LogCapture.warn(AuthAppServiceImpl.class)) {
            JsonNode body = login(PASSWORD);

            assertThat(body.path("code").asInt()).isEqualTo(10004);
            assertThat(logs.linesStartingWith("LOGIN_FAILED")).singleElement().asString()
                .contains("username=bob reason=登录失败次数过多，账号临时锁定 clientIp=");
        }
        verify(userDomainService, never()).lockValidByUsername(anyLong(), anyString());
    }

    @Test
    @DisplayName("停用检查仍在密码校验通过后：未锁定的停用账号密码正确 → 10003，密码错误 → 10005")
    void disabledStatusIsDisclosedOnlyAfterCorrectPassword() throws Exception {
        SysUser user = enabledUser();
        user.setStatus(0);
        when(userDomainService.lockValidByUsername(1L, USERNAME)).thenReturn(user);
        ValueOperations<String, String> valueOperations = stubRedis();
        when(valueOperations.get(LOCK_KEY)).thenReturn(null);

        assertThat(login(PASSWORD + "x").path("code").asInt()).isEqualTo(10005);
        assertThat(login(PASSWORD).path("code").asInt()).isEqualTo(10003);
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
