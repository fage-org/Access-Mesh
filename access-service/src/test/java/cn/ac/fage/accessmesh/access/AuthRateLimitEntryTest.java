package cn.ac.fage.accessmesh.access;

import cn.ac.fage.accessmesh.access.auth.security.AuthRateLimiter;
import cn.ac.fage.accessmesh.access.auth.security.AuthRateLimitedException;
import cn.ac.fage.accessmesh.access.auth.security.AuthRateLimitUnavailableException;
import cn.ac.fage.accessmesh.access.auth.service.domain.OAuth2ClientDomainService;
import cn.ac.fage.accessmesh.access.auth.service.impl.AuthAppServiceImpl;
import cn.ac.fage.accessmesh.access.audit.service.domain.PlatformAuditDomainService;
import cn.ac.fage.accessmesh.access.infrastructure.AuthRateLimitExceptionHandler;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.it.TenantTestSupport;
import cn.ac.fage.accessmesh.access.menu.service.UserMenuQueryAppService;
import cn.ac.fage.accessmesh.access.org.service.domain.UserOrgDomainService;
import cn.ac.fage.accessmesh.access.support.LogCapture;
import cn.ac.fage.accessmesh.access.tenant.service.TenantAccessGuard;
import cn.ac.fage.accessmesh.access.tenant.service.domain.TenantDomainService;
import cn.ac.fage.accessmesh.access.user.service.domain.UserDomainService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import cn.dev33.satoken.dao.SaTokenDao;
import cn.dev33.satoken.dao.SaTokenDaoDefaultImpl;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static cn.ac.fage.accessmesh.access.it.GatewayTestSignatures.PUBLIC_KEYS;
import cn.ac.fage.accessmesh.access.it.OAuth2TestSigningKeys;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 认证限流入口接线（T-ACCESS-182）：每个入口以正确的场景与主体调用限流器，且先于任何业务处理。
 * <p>
 * 限流器以 {@code @MockitoBean} 替身按需抛出两种拒绝，验证真实入口到真实
 * {@link AuthRateLimitExceptionHandler} 的 HTTP 形态（429 + 10912 + Retry-After / 503），
 * 以及被拒后验证码未被消费、租户与用户均未加载，也不输出 {@code LOGIN_FAILED}、不写平台失败审计。
 * 滑动窗口判定本身见 AuthRateLimiterTest 与容器测试。
 * </p>
 */
@SpringBootTest(
    classes = {AccessServiceApplication.class, AccessServiceApplicationTest.TestDataSourceConfig.class,
        AuthRateLimitEntryTest.InMemorySessionDaoConfig.class},
    webEnvironment = SpringBootTest.WebEnvironment.MOCK
)
@AutoConfigureMockMvc
@TestPropertySource(properties = {
    "spring.flyway.enabled=false",
    "spring.config.import=optional:classpath:/test-nacos-dummy.yml",
    "spring.cloud.nacos.config.enabled=false",
    "spring.cloud.nacos.config.import-check.enabled=false",
    "spring.cloud.nacos.discovery.enabled=false",
    "accessmesh.sync.scheduler.enabled=false", "access.tenant.gate-repair.enabled=false",
    "spring.autoconfigure.exclude=org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration,org.springframework.boot.data.redis.autoconfigure.DataRedisRepositoriesAutoConfiguration,org.redisson.spring.starter.RedissonAutoConfigurationV4,com.alibaba.cloud.nacos.NacosConfigAutoConfiguration,com.alibaba.cloud.nacos.NacosDiscoveryAutoConfiguration,com.alibaba.cloud.nacos.discovery.NacosDiscoveryClientConfiguration",
    "mybatis-flex.configuration.map-underscore-to-camel-case=true",
    "logging.level.cn.ac.fage.accessmesh=WARN",
    "JWT_SECRET_KEY=test-jwt-secret-for-rate-limit-0123456789",
    "ACCESSMESH_SIGNATURE_PUBLIC_KEYS=" + PUBLIC_KEYS,
    // 标准 OAuth2/OIDC 协议面（T-ACCESS-183）：对外地址与 RS256 签名密钥无默认值，未启用 test profile 的上下文须显式提供
    "ACCESS_OAUTH2_PUBLIC_BASE_URL=" + OAuth2TestSigningKeys.PUBLIC_BASE_URL,
    "ACCESS_OAUTH2_SIGNING_ACTIVE_KID=" + OAuth2TestSigningKeys.KID,
    "ACCESS_OAUTH2_SIGNING_KEYS=" + OAuth2TestSigningKeys.SIGNING_KEYS,
    "PERM_INTERNAL_SECRET=test-internal-secret-for-rate-limit"
})
class AuthRateLimitEntryTest {

    private static final ObjectMapper MAPPER = JsonMapper.builder().configureForJackson2().build();
    private static final String CODE = TenantTestSupport.CODE;
    /** 经网关转发时 XFF 是网关重建的单值；直连 MockMvc 用同一头形态给定客户端 IP。 */
    private static final String IP = "203.0.113.9";
    private static final String BROWSER_ORIGIN = "http://127.0.0.1:8848";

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
    @MockitoBean
    private StringRedisTemplate stringRedisTemplate;
    @MockitoBean
    private AuthRateLimiter rateLimiter;
    @MockitoBean
    private TenantDomainService tenants;
    @MockitoBean
    private TenantAccessGuard tenantAccess;
    /** 平台失败审计替身：被限流拒绝的请求不进入登录编排，也就不产生审计记录。 */
    @MockitoBean
    private PlatformAuditDomainService platformAudit;

    @TestConfiguration
    static class InMemorySessionDaoConfig {
        @Bean
        @Primary
        SaTokenDao saTokenDao() {
            return new SaTokenDaoDefaultImpl();
        }
    }

    private ResultActions postJson(String path, Map<String, String> body) throws Exception {
        var request = post(path).contentType(MediaType.APPLICATION_JSON).header("X-Forwarded-For", IP);
        if (path.endsWith("/browser-login")) {
            request = request.header("Origin", BROWSER_ORIGIN).header("X-AM-Browser-Request", "1");
        }
        return mockMvc.perform(request.content(MAPPER.writeValueAsString(body)));
    }

    private ResultActions tenantLogin(String path) throws Exception {
        return postJson(path, Map.of("tenantCode", CODE, "username", "bob", "password", "Pass@123",
            "captchaId", "cap-1", "captchaCode", "8888"));
    }

    private ResultActions platformLogin(String path) throws Exception {
        return postJson(path, Map.of("username", "root-op", "password", "Root-pass123",
            "captchaId", "cap-1", "captchaCode", "8888"));
    }

    private ResultActions captcha(String path) throws Exception {
        return postJson(path, Map.of());
    }

    private void assertRateLimited(ResultActions result) throws Exception {
        result.andExpect(status().isTooManyRequests())
            .andExpect(header().string("Retry-After", "30"))
            .andExpect(jsonPath("$.code").value(AccessErrorCode.AUTH_RATE_LIMITED.getCode()))
            .andExpect(jsonPath("$.message").value(AccessErrorCode.AUTH_RATE_LIMITED.getMessage()))
            .andExpect(jsonPath("$.data").doesNotExist());
    }

    private void assertNothingReachedTheLoginFlow() {
        // 验证码未被消费、租户与用户均未加载：超限请求不推进任何业务处理，更不会执行验密
        verify(stringRedisTemplate, never()).execute(any(DefaultRedisScript.class), anyList());
        verifyNoInteractions(tenants, userDomainService);
    }

    /** 两个登录页与两个验证码端点（网页登录入口带受信 Origin 与请求标记，经 Cookie 适配器到达同一业务入口）。 */
    private static final String[] ALL_ENTRIES = {"/api/access/auth/login", "/api/access/auth/browser-login",
        "/api/access/auth/captcha", "/api/access/platform-auth/login", "/api/access/platform-auth/browser-login",
        "/api/access/platform-auth/captcha"};

    private Map<String, String> bodyFor(String path) {
        if (path.endsWith("/captcha")) return Map.of();
        return path.startsWith("/api/access/platform-auth/")
            ? Map.of("username", "root-op", "password", "Root-pass123", "captchaId", "cap-1", "captchaCode", "8888")
            : Map.of("tenantCode", CODE, "username", "bob", "password", "Pass@123",
                "captchaId", "cap-1", "captchaCode", "8888");
    }

    @Test
    void tenantLoginMustBeRateLimitedByIpAndTenantUsernameBeforeAnyBusinessWork() throws Exception {
        doThrow(new AuthRateLimitedException(30)).when(rateLimiter)
            .check(eq(AuthRateLimiter.Scene.TENANT_LOGIN), eq(IP), eq(CODE + ":bob"));

        // 被限流拒绝的请求没有到达业务失败点：不输出 LOGIN_FAILED（留痕是限流器自己的限频告警）
        try (var logs = LogCapture.warn(AuthAppServiceImpl.class)) {
            assertRateLimited(tenantLogin("/api/access/auth/login"));

            assertThat(logs.linesStartingWith("LOGIN_FAILED")).isEmpty();
        }

        assertNothingReachedTheLoginFlow();
    }

    @Test
    void tenantBrowserLoginMustShareTheLoginScene() throws Exception {
        doThrow(new AuthRateLimitedException(30)).when(rateLimiter)
            .check(eq(AuthRateLimiter.Scene.TENANT_LOGIN), eq(IP), eq(CODE + ":bob"));

        assertRateLimited(tenantLogin("/api/access/auth/browser-login"));

        assertNothingReachedTheLoginFlow();
    }

    @Test
    void platformLoginAndBrowserLoginMustBeRateLimitedByIpAndUsername() throws Exception {
        doThrow(new AuthRateLimitedException(30)).when(rateLimiter)
            .check(eq(AuthRateLimiter.Scene.PLATFORM_LOGIN), eq(IP), eq("root-op"));

        assertRateLimited(platformLogin("/api/access/platform-auth/login"));
        assertRateLimited(platformLogin("/api/access/platform-auth/browser-login"));

        verify(stringRedisTemplate, never()).execute(any(DefaultRedisScript.class), anyList());
        verifyNoInteractions(platformAudit);
    }

    @Test
    void tenantAndPlatformCaptchaMustBeRateLimitedByIpOnly() throws Exception {
        doThrow(new AuthRateLimitedException(30)).when(rateLimiter)
            .check(eq(AuthRateLimiter.Scene.CAPTCHA), eq(IP), isNull());

        assertRateLimited(captcha("/api/access/auth/captcha"));
        assertRateLimited(captcha("/api/access/platform-auth/captcha"));

        verify(stringRedisTemplate, never()).execute(any(DefaultRedisScript.class), anyList());
        verify(stringRedisTemplate, never()).opsForValue();
    }

    @Test
    void clientIpMustFallBackToTheRemoteAddressWithoutForwardedFor() throws Exception {
        doThrow(new AuthRateLimitedException(30)).when(rateLimiter)
            .check(eq(AuthRateLimiter.Scene.CAPTCHA), eq("127.0.0.1"), isNull());

        mockMvc.perform(post("/api/access/auth/captcha").contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isTooManyRequests());
    }

    @Test
    void limiterOutageMustFailClosedWith503OnEveryEntry() throws Exception {
        doThrow(new AuthRateLimitUnavailableException(new IllegalStateException("redis down"))).when(rateLimiter)
            .check(any(), any(), any());

        for (String path : ALL_ENTRIES) {
            postJson(path, bodyFor(path))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().doesNotExist("Retry-After"))
                .andExpect(jsonPath("$.code").value(503))
                .andExpect(jsonPath("$.message").value(AuthRateLimitExceptionHandler.UNAVAILABLE_MESSAGE));
        }

        assertNothingReachedTheLoginFlow();
    }

    @Test
    void platformOutageMustFailClosedBeforeTheLoginOrchestration() throws Exception {
        doThrow(new AuthRateLimitUnavailableException(new IllegalStateException("redis down"))).when(rateLimiter)
            .check(eq(AuthRateLimiter.Scene.PLATFORM_LOGIN), anyString(), eq("root-op"));

        for (String path : new String[]{"/api/access/platform-auth/login", "/api/access/platform-auth/browser-login"}) {
            postJson(path, bodyFor(path)).andExpect(status().isServiceUnavailable());
        }

        // 超限与不可用的请求没有进入登录编排：不写平台失败审计
        verifyNoInteractions(platformAudit);
        verify(stringRedisTemplate, never()).execute(any(DefaultRedisScript.class), anyList());
    }
}
