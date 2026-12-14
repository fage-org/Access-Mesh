package cn.ac.fage.accessmesh.access.auth.security;

import cn.ac.fage.accessmesh.access.it.SharedPgItBase;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 登录失败计数键的生命周期（T-ACCESS-182，真实 Redis）。
 * <p>
 * 计数键即锁：首次失败开统计窗口；未达阈值的失败不延长窗口；达到阈值时把过期时间重置为完整锁定窗口
 * （窗口末尾才触锁的账号不再只锁一两分钟）；判定只读，不延长锁定。租户与平台两条计数通道共用同一脚本，
 * 同一组断言逐通道执行。
 * </p>
 */
class LoginFailureStorePgIT extends SharedPgItBase {

    private static final long TENANT_ID = 1L;
    private static final long WINDOW_SECONDS = LoginFailureStore.LOCK_WINDOW_MINUTES * 60;

    @Autowired
    private StringRedisTemplate redis;
    @Autowired
    private LoginFailureStore store;

    /** 两条计数通道：键前缀与写入/判定入口不同，脚本相同。 */
    enum Channel {
        TENANT {
            String key(String user) { return LoginFailureStore.tenantKey(TENANT_ID, user); }
            void record(LoginFailureStore store, String user) { store.recordTenantFailure(TENANT_ID, user); }
            boolean locked(LoginFailureStore store, String user) { return store.isTenantLocked(TENANT_ID, user); }
        },
        PLATFORM {
            String key(String user) { return LoginFailureStore.platformKey(user); }
            void record(LoginFailureStore store, String user) { store.recordPlatformFailure(user); }
            boolean locked(LoginFailureStore store, String user) { return store.isPlatformLocked(user); }
        };

        abstract String key(String user);
        abstract void record(LoginFailureStore store, String user);
        abstract boolean locked(LoginFailureStore store, String user);
    }

    private String user;

    @org.junit.jupiter.api.BeforeEach
    void freshAccount() {
        user = "ttl_" + UUID.randomUUID().toString().substring(0, 8);
    }

    /** 按给定计数与剩余存活时间预置计数键，模拟「窗口已走过一段时间」。 */
    private void plant(Channel channel, String count, long ttlSeconds) {
        redis.opsForValue().set(channel.key(user), count, Duration.ofSeconds(ttlSeconds));
    }

    private long ttlSeconds(Channel channel) {
        Long ttl = redis.getExpire(channel.key(user), TimeUnit.SECONDS);
        assertThat(ttl).as("计数键必须带过期时间").isNotNull().isPositive();
        return ttl;
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Channel.class)
    void firstFailureOpensTheStatisticsWindow(Channel channel) {
        channel.record(store, user);

        assertThat(redis.opsForValue().get(channel.key(user))).isEqualTo("1");
        assertThat(channel.locked(store, user)).isFalse();
        assertThat(ttlSeconds(channel)).isLessThanOrEqualTo(WINDOW_SECONDS).isGreaterThan(WINDOW_SECONDS - 30);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Channel.class)
    void failuresBelowThresholdDoNotExtendTheWindow(Channel channel) {
        plant(channel, "1", 30);

        channel.record(store, user);

        assertThat(redis.opsForValue().get(channel.key(user))).isEqualTo("2");
        assertThat(channel.locked(store, user)).isFalse();
        assertThat(ttlSeconds(channel)).isLessThanOrEqualTo(30);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Channel.class)
    void reachingThresholdAtTheWindowEndRefreshesTheFullLockWindow(Channel channel) {
        // 统计窗口只剩 30 秒时才第 5 次失败：原脚本只在首次失败时设过期时间，锁 30 秒后自动解除
        plant(channel, String.valueOf(LoginFailureStore.LOCK_THRESHOLD - 1), 30);

        channel.record(store, user);

        assertThat(redis.opsForValue().get(channel.key(user))).isEqualTo(String.valueOf(LoginFailureStore.LOCK_THRESHOLD));
        assertThat(channel.locked(store, user)).isTrue();
        assertThat(ttlSeconds(channel)).isGreaterThan(WINDOW_SECONDS - 60);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Channel.class)
    void lockChecksAreReadOnlyAndNeverExtendTheLock(Channel channel) {
        plant(channel, String.valueOf(LoginFailureStore.LOCK_THRESHOLD), 300);

        assertThat(channel.locked(store, user)).isTrue();
        assertThat(channel.locked(store, user)).isTrue();
        assertThat(channel.locked(store, user)).isTrue();

        assertThat(redis.opsForValue().get(channel.key(user))).isEqualTo(String.valueOf(LoginFailureStore.LOCK_THRESHOLD));
        assertThat(ttlSeconds(channel)).isLessThanOrEqualTo(300);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Channel.class)
    void expiredKeyReleasesTheLock(Channel channel) {
        plant(channel, String.valueOf(LoginFailureStore.LOCK_THRESHOLD), 60);
        redis.delete(channel.key(user));

        assertThat(channel.locked(store, user)).isFalse();
    }
}
