package cn.ac.fage.accessmesh.access.auth.security;

import cn.ac.fage.accessmesh.access.infrastructure.AuthRateLimitExceptionHandler;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.it.ItInfra;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * 认证滑动窗口限流（T-ACCESS-182，真实 Redis + 真实限流器 + 真实异常映射）。
 * <p>
 * 独立上下文把配额调小（验证码 3、租户登录 IP 4 / 账号 2、平台登录账号 2，窗口均为 60 秒）。
 * HTTP 用例以「验证码错误 10901」表示请求进入了业务处理，以 429 + 10912 + Retry-After 表示被拒；
 * 双维度场景的顺序为 IP 只读预检 → 主体 → IP 记录（被主体拒绝的请求不占出口 IP 配额）；
 * 滑动窗口语义经 {@code checkAt} 以给定时刻驱动，不依赖真实等待。
 * </p>
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Tag("testcontainers")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Testcontainers(disabledWithoutDocker = true)
@TestPropertySource(properties = {
    "spring.config.import=optional:classpath:/test-nacos-dummy.yml",
    "spring.cloud.nacos.config.enabled=false", "spring.cloud.nacos.config.import-check.enabled=false",
    "spring.cloud.nacos.discovery.enabled=false", "accessmesh.sync.scheduler.enabled=false",
    "access.platform.bootstrap.enabled=false", "access.tenant.gate-repair.enabled=false",
    "access.auth.rate-limit.captcha.limit=3", "access.auth.rate-limit.captcha.window=60s",
    "access.auth.rate-limit.tenant-login.ip.limit=4",
    "access.auth.rate-limit.tenant-login.subject.limit=2",
    "access.auth.rate-limit.platform-login.subject.limit=2"})
class AuthRateLimitPgIT {

    private static final String TENANT_CODE = cn.ac.fage.accessmesh.access.it.TenantTestSupport.CODE;
    private static final ObjectMapper JSON = tools.jackson.databind.json.JsonMapper.builder()
        .configureForJackson2().build();

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        ItInfra.register(registry, AuthRateLimitPgIT.class);
    }

    @Autowired
    private MockMvc mvc;
    /** 限流器与验证码共用同一个模板：替身只打在「带 ARGV 的 execute」上，即可单独模拟限流存储故障。 */
    @MockitoSpyBean
    private StringRedisTemplate redis;
    @Autowired
    private AuthRateLimiter limiter;

    @BeforeEach
    void clearAuthState() {
        // 本类的 Redis 逻辑库由同类全部用例共享：每个用例自备独立的 IP 与账号，这里只清上一用例留下的窗口与验证码
        for (String pattern : new String[]{AuthRateLimiter.KEY_PREFIX + "*", "captcha:*"}) {
            try (var cursor = redis.scan(ScanOptions.scanOptions().match(pattern).count(500).build())) {
                while (cursor.hasNext()) redis.delete(cursor.next());
            }
        }
    }

    private MvcResult call(String path, String clientIp, Map<String, ?> body) throws Exception {
        var request = post(path).contentType(MediaType.APPLICATION_JSON).header("X-Forwarded-For", clientIp);
        if (path.endsWith("/browser-login")) {
            // 网页登录入口带受信 Origin 与请求标记，经 Cookie 适配器到达同一业务入口
            request = request.header("Origin", "http://127.0.0.1:8848").header("X-AM-Browser-Request", "1");
        }
        return mvc.perform(request.content(JSON.writeValueAsString(body))).andReturn();
    }

    private Map<String, Object> tenantLogin(String username) {
        return Map.of("tenantCode", TENANT_CODE, "username", username, "password", "Pass@123",
            "captchaId", "unknown-captcha", "captchaCode", "0000");
    }

    private Map<String, Object> platformLogin(String username) {
        return Map.of("username", username, "password", "Root-pass123",
            "captchaId", "unknown-captcha", "captchaCode", "0000");
    }

    private static JsonNode body(MvcResult result) throws Exception {
        return JSON.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    /** 请求进入了业务处理并停在验证码校验（验证码一次性消费，此处给定不存在的验证码）。 */
    private static int captchaRejected(MvcResult result) throws Exception {
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(200);
        return body(result).path("code").asInt();
    }

    private static void assertRateLimited(MvcResult result) throws Exception {
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(429);
        JsonNode envelope = body(result);
        assertThat(envelope.path("code").asInt()).isEqualTo(AccessErrorCode.AUTH_RATE_LIMITED.getCode());
        assertThat(envelope.path("message").asText()).isEqualTo(AccessErrorCode.AUTH_RATE_LIMITED.getMessage());
        assertThat(envelope.path("data").isMissingNode() || envelope.path("data").isNull()).isTrue();
        long retryAfter = Long.parseLong(result.getResponse().getHeader("Retry-After"));
        assertThat(retryAfter).isGreaterThanOrEqualTo(1).isLessThanOrEqualTo(60);
    }

    private long captchaKeys() {
        long count = 0;
        try (var cursor = redis.scan(ScanOptions.scanOptions().match("captcha:*").count(500).build())) {
            while (cursor.hasNext()) {
                cursor.next();
                count++;
            }
        }
        return count;
    }

    /** 捕获被拒时的建议重试秒数；请求被放行则让用例失败。 */
    private long retryAfter(String ip, long at) {
        AuthRateLimitedException rejected = catchThrowableOfType(AuthRateLimitedException.class,
            () -> limiter.checkAt(AuthRateLimiter.Scene.CAPTCHA, ip, null, at));
        assertThat(rejected).as("此刻应被限流").isNotNull();
        return rejected.retryAfterSeconds();
    }

    private void admitted(String ip, long at) {
        assertThat(catchThrowableOfType(AuthRateLimitedException.class,
            () -> limiter.checkAt(AuthRateLimiter.Scene.CAPTCHA, ip, null, at))).as("此刻应放行").isNull();
    }

    @Test
    void tenantLoginKeepsTheIpQuotaForOtherAccounts_whenOneAccountIsExhausted() throws Exception {
        String ipA = "198.51.100.10";
        String ipB = "198.51.100.11";
        String ipKeyA = AuthRateLimiter.KEY_PREFIX + "tenant-login:ip:" + ipA;
        String ipKeyB = AuthRateLimiter.KEY_PREFIX + "tenant-login:ip:" + ipB;
        String subjectKey = AuthRateLimiter.KEY_PREFIX + "tenant-login:subject:" + TENANT_CODE + ":";

        // 账号维度配额 2：bob 第三次被拒
        assertThat(captchaRejected(call("/api/access/auth/login", ipA, tenantLogin("bob")))).isEqualTo(10901);
        assertThat(captchaRejected(call("/api/access/auth/login", ipA, tenantLogin("bob")))).isEqualTo(10901);
        assertRateLimited(call("/api/access/auth/login", ipA, tenantLogin("bob")));
        // 被主体维度拒绝的请求不占用出口的 IP 配额：IP 窗口只记 bob 的两次放行
        assertThat(redis.opsForZSet().zCard(ipKeyA)).isEqualTo(2);
        assertThat(redis.opsForZSet().zCard(subjectKey + "bob")).isEqualTo(2);

        // 账号维度按账号计数、与来源 IP 无关：bob 换 IP 仍被拒，新出口的 IP 窗口也不被写入
        assertRateLimited(call("/api/access/auth/login", ipB, tenantLogin("bob")));
        assertThat(redis.hasKey(ipKeyB)).isFalse();

        // 同一出口下 bob 的冲击不连坐其他账号：alice 仍可用完 IP 维度的 4 次配额（bob 两次、alice 两次）
        assertThat(captchaRejected(call("/api/access/auth/login", ipA, tenantLogin("alice")))).isEqualTo(10901);
        assertThat(captchaRejected(call("/api/access/auth/login", ipA, tenantLogin("alice")))).isEqualTo(10901);
        assertThat(redis.opsForZSet().zCard(ipKeyA)).isEqualTo(4);

        // IP 维度配额用尽：该 IP 下任何账号在 IP 预检即被拒，不为主体建键；同一账号换 IP 即可进入业务处理
        assertRateLimited(call("/api/access/auth/login", ipA, tenantLogin("carol")));
        assertThat(redis.hasKey(subjectKey + "carol")).isFalse();
        assertThat(captchaRejected(call("/api/access/auth/login", ipB, tenantLogin("carol")))).isEqualTo(10901);
    }

    @Test
    void captchaIsLimitedPerIpAcrossTenantAndPlatformEndpoints() throws Exception {
        String ip = "198.51.100.20";

        assertThat(call("/api/access/auth/captcha", ip, Map.of()).getResponse().getStatus()).isEqualTo(200);
        assertThat(call("/api/access/platform-auth/captcha", ip, Map.of()).getResponse().getStatus()).isEqualTo(200);
        assertThat(call("/api/access/auth/captcha", ip, Map.of()).getResponse().getStatus()).isEqualTo(200);
        long issued = captchaKeys();

        assertRateLimited(call("/api/access/platform-auth/captcha", ip, Map.of()));

        // 被拒请求不签发验证码
        assertThat(captchaKeys()).isEqualTo(issued);
    }

    @Test
    void platformLoginIsLimitedPerAccount() throws Exception {
        String ip = "198.51.100.30";

        assertThat(captchaRejected(call("/api/access/platform-auth/login", ip, platformLogin("root-op")))).isEqualTo(10901);
        assertThat(captchaRejected(call("/api/access/platform-auth/login", ip, platformLogin("root-op")))).isEqualTo(10901);
        assertRateLimited(call("/api/access/platform-auth/login", ip, platformLogin("root-op")));
    }

    @Test
    void slidingWindowCountsOnlyAdmittedRequestsAndRecoversOnSchedule() {
        String ip = "198.51.100.77";
        String key = AuthRateLimiter.KEY_PREFIX + "captcha:ip:" + ip;
        long t0 = 1_700_000_000_000L;

        admitted(ip, t0);
        admitted(ip, t0 + 1);
        admitted(ip, t0 + 2);
        // Retry-After = 窗口内最早一次放行滑出窗口的秒数（向上取整、不小于 1）
        assertThat(retryAfter(ip, t0 + 3)).isEqualTo(60);
        assertThat(retryAfter(ip, t0 + 30_000)).isEqualTo(30);
        assertThat(retryAfter(ip, t0 + 59_999)).isEqualTo(1);
        assertThat(redis.opsForZSet().zCard(key)).isEqualTo(3);
        assertThat(redis.getExpire(key, TimeUnit.MILLISECONDS)).isPositive().isLessThanOrEqualTo(60_000);

        // 最早一次放行恰好滑出窗口（记录时刻 ≤ now − 窗口 即出窗）后恢复放行
        admitted(ip, t0 + 60_000);
        admitted(ip, t0 + 60_001);
        admitted(ip, t0 + 60_002);
        assertThat(retryAfter(ip, t0 + 60_003)).isEqualTo(60);

        // 持续冲击不会把恢复时刻往后推：被拒请求不占窗口，恢复时刻仍是最早放行时刻 + 窗口
        assertThat(retryAfter(ip, t0 + 70_000)).isEqualTo(50);
        assertThat(retryAfter(ip, t0 + 90_000)).isEqualTo(30);
        assertThat(retryAfter(ip, t0 + 119_999)).isEqualTo(1);
        assertThat(redis.opsForZSet().zCard(key)).isEqualTo(3);
        admitted(ip, t0 + 120_000);
    }

    @Test
    void limiterOutageMustFailClosedOnEveryEntry() throws Exception {
        doThrow(new RedisConnectionFailureException("redis down")).when(redis)
            .execute(any(DefaultRedisScript.class), anyList(), any(), any(), any(), any(), any());

        record Entry(String path, Map<String, Object> body) {
        }
        for (Entry entry : java.util.List.of(
            new Entry("/api/access/auth/login", tenantLogin("bob")),
            new Entry("/api/access/auth/browser-login", tenantLogin("bob")),
            new Entry("/api/access/auth/captcha", Map.of()),
            new Entry("/api/access/platform-auth/login", platformLogin("root-op")),
            new Entry("/api/access/platform-auth/browser-login", platformLogin("root-op")),
            new Entry("/api/access/platform-auth/captcha", Map.of()))) {
            MvcResult result = call(entry.path(), "198.51.100.40", entry.body());
            assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(503);
            assertThat(result.getResponse().getHeader("Retry-After")).isNull();
            JsonNode envelope = body(result);
            assertThat(envelope.path("code").asInt()).isEqualTo(503);
            assertThat(envelope.path("message").asText()).isEqualTo(AuthRateLimitExceptionHandler.UNAVAILABLE_MESSAGE);
            // 原因不外泄
            assertThat(result.getResponse().getContentAsString()).doesNotContain("redis down");
        }
        // 限流不可用时验证码不签发：没有留下无防护的入口
        assertThat(captchaKeys()).isZero();
    }
}
