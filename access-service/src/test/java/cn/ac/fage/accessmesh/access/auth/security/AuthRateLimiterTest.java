package cn.ac.fage.accessmesh.access.auth.security;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import cn.ac.fage.accessmesh.access.support.LogCapture;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 认证滑动窗口限流器的维度编排与 fail-closed（T-ACCESS-182）。
 * <p>
 * Redis 以 mock 替身：脚本按首个键返回预置判定（0=放行，正数=建议重试秒数）。窗口语义本身
 * （滑动、配额边界、Retry-After 计算、自清理）由真实 Redis 的容器测试覆盖，本类只锁：
 * 键按「场景 × 维度 × 标识」隔离、双维度场景的三步顺序（IP 只读预检 → 主体 → IP 记录）及每步是否写窗口、
 * 主体实参接线缺陷在任何 Redis 调用之前报错、脚本入参形态、拒绝与故障告警按来源限频，
 * 以及任何无法得出判定的情况（Redis 异常、脚本结果缺失或非法）一律按不可用拒绝。
 * </p>
 */
class AuthRateLimiterTest {

    private static final String IP = "203.0.113.7";
    private static final String PREFIX = "access:auth-rate:";
    private static final long NOW = 1_700_000_000_000L;

    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final AuthRateLimiter limiter =
        new AuthRateLimiter(redis, new AuthRateLimitProperties(null, null, null, null));

    /** 记录每次脚本调用的键与五个 ARGV。 */
    private record Call(String key, List<Object> args) {
        long limit() { return Long.parseLong((String) args.get(2)); }
        long windowMillis() { return Long.parseLong((String) args.get(1)); }
        String member() { return (String) args.get(3); }
        /** 本次调用是否把放行写入窗口；false 为只读预检。 */
        boolean records() { return "1".equals(args.get(4)); }
    }

    private final List<Call> calls = new ArrayList<>();

    /** 脚本按键返回给定判定；未列出的键返回 -99 使漏配的键立刻表现为「结果非法」。 */
    private void scriptAnswers(Map<String, Long> answers) {
        when(redis.execute(any(DefaultRedisScript.class), anyList(), any(), any(), any(), any(), any()))
            .thenAnswer(invocation -> {
                List<?> keys = invocation.getArgument(1);
                Object[] args = new Object[]{invocation.getArgument(2), invocation.getArgument(3),
                    invocation.getArgument(4), invocation.getArgument(5), invocation.getArgument(6)};
                calls.add(new Call((String) keys.get(0), List.of(args)));
                return answers.getOrDefault((String) keys.get(0), -99L);
            });
    }

    private static Map<String, Long> allowed(String... keys) {
        Map<String, Long> answers = new HashMap<>();
        for (String key : keys) answers.put(key, 0L);
        return answers;
    }

    private void assertRejectedWithRetryAfter(long retryAfterSeconds) {
        assertThatThrownBy(() -> limiter.checkAt(AuthRateLimiter.Scene.TENANT_LOGIN, IP, "acme:bob", NOW))
            .isInstanceOfSatisfying(AuthRateLimitedException.class,
                rejected -> assertThat(rejected.retryAfterSeconds()).isEqualTo(retryAfterSeconds));
    }

    @Test
    void shouldRecordTheIpDimensionOnly_whenTheSceneHasNoSubject() {
        String ipKey = PREFIX + "captcha:ip:" + IP;
        scriptAnswers(allowed(ipKey));

        assertThatCode(() -> limiter.checkAt(AuthRateLimiter.Scene.CAPTCHA, IP, null, NOW))
            .doesNotThrowAnyException();

        assertThat(calls).singleElement().satisfies(call -> {
            assertThat(call.key()).isEqualTo(ipKey);
            assertThat(call.records()).isTrue();
            assertThat(call.limit()).isEqualTo(600);
            assertThat(call.windowMillis()).isEqualTo(60_000);
            assertThat(Long.parseLong((String) call.args().get(0))).isEqualTo(NOW);
        });
    }

    @Test
    void shouldPrecheckIpThenRecordSubjectAndIp_whenBothDimensionsPass() {
        String ipKey = PREFIX + "tenant-login:ip:" + IP;
        String subjectKey = PREFIX + "tenant-login:subject:acme:bob";
        scriptAnswers(allowed(ipKey, subjectKey));

        limiter.checkAt(AuthRateLimiter.Scene.TENANT_LOGIN, IP, "acme:bob", NOW);

        assertThat(calls).extracting(Call::key).containsExactly(ipKey, subjectKey, ipKey);
        // 第一步只读预检不写窗口；主体通过后才记录主体与 IP 两次放行
        assertThat(calls).extracting(Call::records).containsExactly(false, true, true);
        assertThat(calls.get(0).limit()).isEqualTo(300);
        assertThat(calls.get(1).limit()).isEqualTo(20);
    }

    @Test
    void shouldRejectByIpBeforeTouchingTheSubject_whenTheIpPrecheckIsAlreadyFull() {
        scriptAnswers(Map.of(PREFIX + "platform-login:ip:" + IP, 42L));

        assertThatThrownBy(() -> limiter.checkAt(AuthRateLimiter.Scene.PLATFORM_LOGIN, IP, "root", NOW))
            .isInstanceOfSatisfying(AuthRateLimitedException.class,
                rejected -> assertThat(rejected.retryAfterSeconds()).isEqualTo(42));

        // 出口已超限：只做一次只读预检，不为主体建键，也不写 IP 窗口
        assertThat(calls).singleElement().satisfies(call -> assertThat(call.records()).isFalse());
    }

    @Test
    void shouldRejectBySubjectWithoutConsumingIpQuota_whenTheSubjectIsExhausted() {
        String ipKey = PREFIX + "tenant-login:ip:" + IP;
        String subjectKey = PREFIX + "tenant-login:subject:acme:bob";
        scriptAnswers(Map.of(ipKey, 0L, subjectKey, 7L));

        assertRejectedWithRetryAfter(7);

        // 同一出口下单个账号的冲击止于主体维度：IP 配额不被占用，不连坐该出口的其他账号
        assertThat(calls).extracting(Call::key).containsExactly(ipKey, subjectKey);
        assertThat(calls.get(0).records()).isFalse();
    }

    @Test
    void shouldRejectByIp_whenTheIpQuotaIsTakenBetweenPrecheckAndRecord() {
        // 预检与记录之间配额被并发占满：以记录时的原子结果为准
        when(redis.execute(any(DefaultRedisScript.class), anyList(), any(), any(), any(), any(), any()))
            .thenReturn(0L, 0L, 42L);

        assertRejectedWithRetryAfter(42);

        verify(redis, times(3)).execute(any(DefaultRedisScript.class), anyList(), any(), any(), any(), any(), any());
    }

    @Test
    void shouldIsolateScenesAndSubjectsUnderTheSameClientIp() {
        String tokenIpKey = PREFIX + "oauth2-token:ip:" + IP;
        String loginIpKey = PREFIX + "tenant-login:ip:" + IP;
        scriptAnswers(allowed(tokenIpKey, PREFIX + "oauth2-token:subject:acme:web-app",
            loginIpKey, PREFIX + "tenant-login:subject:acme:carol"));

        limiter.checkAt(AuthRateLimiter.Scene.OAUTH2_TOKEN, IP, "acme:web-app", NOW);
        limiter.checkAt(AuthRateLimiter.Scene.TENANT_LOGIN, IP, "acme:carol", NOW);

        assertThat(calls).extracting(Call::key).containsExactly(
            tokenIpKey, PREFIX + "oauth2-token:subject:acme:web-app", tokenIpKey,
            loginIpKey, PREFIX + "tenant-login:subject:acme:carol", loginIpKey);
        // 令牌端点入口（T-ACCESS-183 接入）：IP 与「租户+客户端」双维度各自的默认配额
        assertThat(calls.get(0).limit()).isEqualTo(300);
        assertThat(calls.get(1).limit()).isEqualTo(600);
    }

    @Test
    void shouldUseOneSharedBucket_whenTheClientIpIsMissing() {
        scriptAnswers(allowed(PREFIX + "tenant-login:ip:unknown", PREFIX + "tenant-login:subject:acme:bob"));

        limiter.checkAt(AuthRateLimiter.Scene.TENANT_LOGIN, " ", "acme:bob", NOW);

        assertThat(calls).extracting(Call::key).containsExactly(
            PREFIX + "tenant-login:ip:unknown", PREFIX + "tenant-login:subject:acme:bob",
            PREFIX + "tenant-login:ip:unknown");
    }

    @Test
    void shouldUseDistinctWindowMembers_forTwoRecordedCallsAtTheSameInstant() {
        String key = PREFIX + "tenant-login:subject:acme:bob";
        String ipKey = PREFIX + "tenant-login:ip:" + IP;
        scriptAnswers(allowed(key, ipKey));

        limiter.checkAt(AuthRateLimiter.Scene.TENANT_LOGIN, IP, "acme:bob", NOW);
        limiter.checkAt(AuthRateLimiter.Scene.TENANT_LOGIN, IP, "acme:bob", NOW);

        // 同一毫秒的两次放行必须是不同的 ZSET 成员，否则第二次不计数（主体记录与 IP 记录同理）
        assertThat(calls.get(1).member()).isNotEqualTo(calls.get(4).member());
        assertThat(calls.get(2).member()).isNotEqualTo(calls.get(5).member());
    }

    @Test
    void shouldFailClosed_whenRedisIsUnavailable() {
        RedisConnectionFailureException outage = new RedisConnectionFailureException("redis down");
        when(redis.execute(any(DefaultRedisScript.class), anyList(), any(), any(), any(), any(), any())).thenThrow(outage);

        assertThatThrownBy(() -> limiter.checkAt(AuthRateLimiter.Scene.TENANT_LOGIN, IP, "acme:bob", NOW))
            .isInstanceOf(AuthRateLimitUnavailableException.class).hasCause(outage);
    }

    @Test
    void shouldLogTheCauseOncePerSceneWithinAMinute_whenRedisIsUnavailable() {
        when(redis.execute(any(DefaultRedisScript.class), anyList(), any(), any(), any(), any(), any()))
            .thenThrow(new RedisConnectionFailureException("redis down\nforged line"));

        try (var logs = LogCapture.warn(AuthRateLimiter.class)) {
            for (int attempt = 0; attempt < 3; attempt++) {
                assertThatThrownBy(() -> limiter.checkAt(AuthRateLimiter.Scene.TENANT_LOGIN, IP, "acme:bob", NOW))
                    .isInstanceOf(AuthRateLimitUnavailableException.class);
            }
            assertThatThrownBy(() -> limiter.checkAt(AuthRateLimiter.Scene.PLATFORM_LOGIN, IP, "root-op", NOW))
                .isInstanceOf(AuthRateLimitUnavailableException.class);

            List<String> warnings = logs.linesStartingWith("AUTH_RATE_LIMIT_UNAVAILABLE");
            // 故障期间每次请求都会走到这里，逐条打日志可被用来刷盘：同一场景每分钟至多一条，另一个场景各记一条
            assertThat(warnings).hasSize(2);
            // 503 响应不带堆栈，排查只靠这一行：异常类名与 message 都在，且被压成单行
            assertThat(warnings.get(0)).isEqualTo("AUTH_RATE_LIMIT_UNAVAILABLE scene=tenant-login "
                + "cause=RedisConnectionFailureException: redis down forged line");
            assertThat(warnings.get(1)).startsWith("AUTH_RATE_LIMIT_UNAVAILABLE scene=platform-login cause=");
        }
    }

    @Test
    void shouldLogRejectionsOncePerSourceWithinAMinute() {
        scriptAnswers(Map.of(PREFIX + "captcha:ip:" + IP, 7L));

        try (var logs = LogCapture.warn(AuthRateLimiter.class)) {
            for (int attempt = 0; attempt < 3; attempt++) {
                assertThatThrownBy(() -> limiter.checkAt(AuthRateLimiter.Scene.CAPTCHA, IP, null, NOW))
                    .isInstanceOf(AuthRateLimitedException.class);
            }

            assertThat(logs.linesStartingWith("AUTH_RATE_LIMITED")).singleElement().asString()
                .isEqualTo("AUTH_RATE_LIMITED scene=captcha dimension=ip identity=" + IP + " retryAfterSeconds=7");
        }
    }

    @Test
    void shouldFailClosed_whenTheScriptReturnsNoVerdict() {
        when(redis.execute(any(DefaultRedisScript.class), anyList(), any(), any(), any(), any(), any())).thenReturn(null);

        assertThatThrownBy(() -> limiter.checkAt(AuthRateLimiter.Scene.TENANT_LOGIN, IP, "acme:bob", NOW))
            .isInstanceOf(AuthRateLimitUnavailableException.class);
        verify(redis, times(1)).execute(any(DefaultRedisScript.class), anyList(), any(), any(), any(), any(), any());
    }

    @Test
    void shouldFailClosed_whenTheScriptReturnsANegativeVerdict() {
        scriptAnswers(Map.of(PREFIX + "tenant-login:ip:" + IP, -1L));

        assertThatThrownBy(() -> limiter.checkAt(AuthRateLimiter.Scene.TENANT_LOGIN, IP, "acme:bob", NOW))
            .isInstanceOf(AuthRateLimitUnavailableException.class);
        verify(redis, times(1)).execute(any(DefaultRedisScript.class), anyList(), any(), any(), any(), any(), any());
    }

    @Test
    void shouldRejectASubjectForASceneWithoutThatDimension_beforeAnyRedisCall() {
        // 验证码场景没有主体维度：调用方误传主体属于接线缺陷，不得静默只按 IP 放行，
        // 也不得先消耗掉该 IP 的配额再报错
        assertThatThrownBy(() -> limiter.checkAt(AuthRateLimiter.Scene.CAPTCHA, IP, "acme:bob", NOW))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("CAPTCHA");

        verifyNoInteractions(redis);
    }

    @Test
    void shouldRejectAMissingOrBlankSubjectForASceneWithThatDimension_beforeAnyRedisCall() {
        // 登录与令牌场景恒有主体维度：漏传主体若静默只判 IP，防爆破退化为单维度；空白主体若被当成键的一部分，
        // 所有这类请求会归进同一个空主体桶。两种接线缺陷都在任何 Redis 调用之前报错
        for (AuthRateLimiter.Scene scene : List.of(AuthRateLimiter.Scene.TENANT_LOGIN,
            AuthRateLimiter.Scene.PLATFORM_LOGIN, AuthRateLimiter.Scene.OAUTH2_TOKEN)) {
            for (String subject : Arrays.asList((String) null, "", " \t")) {
                assertThatThrownBy(() -> limiter.checkAt(scene, IP, subject, NOW))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining(scene.name());
            }
        }

        verifyNoInteractions(redis);
    }
}
