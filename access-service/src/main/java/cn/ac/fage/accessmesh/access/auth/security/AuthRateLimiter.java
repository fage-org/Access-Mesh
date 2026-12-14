package cn.ac.fage.accessmesh.access.auth.security;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

/**
 * 认证入口防爆破滑动窗口限流（T-ACCESS-182）。
 * <p>
 * 每个维度一个 Redis 键（有序集合：成员=窗口内每次放行，分值=放行时刻毫秒），由单键 Lua 原子完成
 * 「剔除窗口外记录 → 判额 → 记录放行」：窗口内至多放行 {@code limit} 次；被拒请求不写入窗口，
 * 所以持续冲击只能得到配额速率，不会把同键的其他调用方越拒越久；键随最后一次放行按窗口长度过期。
 * 脚本只操作单个 {@code KEYS[1]}，不读 {@code INFO}，不依赖随机数或服务端时间——兼容单机、哨兵、
 * Redis Cluster 与禁用部分命令的托管 Redis。
 * </p>
 * <p>
 * 场景与维度见 {@link Scene} 与 {@link AuthRateLimitProperties}。只有 IP 维度的场景一次调用完成；
 * 双维度场景分三步：IP 维度只读预检（出口已超限直接拒绝，不为主体建键）→ 主体维度（单个主体的冲击
 * 在这里被挡住，不占出口的 IP 配额，同一出口下的其他用户不被连坐）→ IP 维度记录放行（以这一次的
 * 原子结果为准）。任一步超限即抛 {@link AuthRateLimitedException}；无法得出判定（Redis 异常、
 * 脚本结果缺失或非法）一律抛 {@link AuthRateLimitUnavailableException} fail-closed，不按未超限放行。
 * </p>
 * <p>
 * 键构造与判定的唯一来源是本类：登录、验证码与令牌入口只调用 {@link #check}，不得在调用方自拼键或
 * 绕过本类读写计数。
 * </p>
 */
@Component
public class AuthRateLimiter {

    private static final Logger log = LoggerFactory.getLogger(AuthRateLimiter.class);

    /** 限流键格式：{@code access:auth-rate:{场景}:{维度}:{标识}}。 */
    static final String KEY_PREFIX = "access:auth-rate:";

    /** 取不到客户端 IP 时的归并标识：无请求上下文的调用全部共用同一个 IP 维度窗口。 */
    static final String UNKNOWN_IP = "unknown";

    /** 日志里标识与故障摘要字段的长度上限（用户名入键长度受请求 DTO 约束，此上限只防超长日志行）。 */
    private static final int LOG_MAX_LEN = 128;

    /**
     * 返回 0 表示放行；正数表示拒绝，值为距窗口内最早一次放行滑出窗口的秒数（不小于 1）。
     * ARGV 依次为：当前毫秒、窗口毫秒、配额、本次成员、是否记录本次放行（1 记录；0 为只读预检，不写窗口）。
     */
    private static final DefaultRedisScript<Long> SLIDING_WINDOW = new DefaultRedisScript<>("""
        local key = KEYS[1]
        local now = tonumber(ARGV[1])
        local window = tonumber(ARGV[2])
        local limit = tonumber(ARGV[3])
        redis.call('ZREMRANGEBYSCORE', key, '-inf', now - window)
        if redis.call('ZCARD', key) < limit then
          if ARGV[5] == '1' then
            redis.call('ZADD', key, now, ARGV[4])
            redis.call('PEXPIRE', key, window)
          end
          return 0
        end
        local oldest = redis.call('ZRANGE', key, 0, 0, 'WITHSCORES')
        return math.max(1, math.ceil((tonumber(oldest[2]) + window - now) / 1000))
        """, Long.class);

    /**
     * 告警去重（沿 QueryAuditCollector 先例：有界 + 按写入时间过期）。被拒请求与存储故障期间的请求
     * 对发起方几乎零成本，逐条打日志可被用来刷盘；同一来源每分钟只留一条，足以看到哪个场景、哪个来源。
     */
    private final Cache<String, Boolean> warnLogged = Caffeine.newBuilder()
        .maximumSize(10_000).expireAfterWrite(Duration.ofMinutes(1)).build();

    private final StringRedisTemplate redis;
    private final AuthRateLimitProperties properties;

    public AuthRateLimiter(StringRedisTemplate redis, AuthRateLimitProperties properties) {
        this.redis = redis;
        this.properties = properties;
    }

    /** 限流场景；配置键与键名中的场景段取 {@link #path}。 */
    public enum Scene {
        /** 图形验证码：只有 IP 维度，租户与平台端点共用同一窗口。 */
        CAPTCHA("captcha"),
        /** 租户登录：IP + 租户编码与用户名。 */
        TENANT_LOGIN("tenant-login"),
        /** 平台登录：IP + 平台账号名。 */
        PLATFORM_LOGIN("platform-login"),
        /** OAuth2 令牌端点：IP + 租户编码与客户端标识（T-ACCESS-183 接入）。 */
        OAUTH2_TOKEN("oauth2-token");

        private final String path;

        Scene(String path) {
            this.path = path;
        }
    }

    /**
     * 判定一次认证入口请求；放行时记录本次请求，超限或无法判定时抛异常。
     * 必须先于该入口的任何业务处理（验证码签发与消费、用户加载、口令比对）调用。
     *
     * @param scene    限流场景
     * @param clientIp 客户端 IP（经网关时为网关重建的可信地址）；为空时归并到未知来源窗口
     * @param subject  主体标识（账号，或租户编码加客户端标识）：登录与令牌场景必传非空值，
     *                只按 IP 限流的验证码场景传 null
     * @throws AuthRateLimitedException          任一维度超限
     * @throws IllegalStateException            场景的主体维度与实参不符（漏传、传空白或误传主体）
     * @throws AuthRateLimitUnavailableException 无法建立限流状态，调用方必须拒绝
     */
    public void check(Scene scene, String clientIp, String subject) {
        checkAt(scene, clientIp, subject, System.currentTimeMillis());
    }

    /** 以给定时刻判定的同一入口，供滑动窗口语义的确定性测试使用。 */
    void checkAt(Scene scene, String clientIp, String subject, long nowMillis) {
        AuthRateLimitProperties.Dimensions dimensions = dimensionsOf(scene);
        // 两个方向的守卫对称，且先于任何 Redis 调用：有主体维度的场景漏传主体或传空白若静默只判 IP
        // （或归进同一个空主体桶），双维度防爆破会退化且测试与日志都不会提示；
        // 接线缺陷也不得先消耗 IP 配额再报错
        if (dimensions.subject() == null && subject != null) {
            throw new IllegalStateException("认证限流场景没有主体维度，调用方不得传入主体: " + scene);
        }
        if (dimensions.subject() != null && (subject == null || subject.isBlank())) {
            throw new IllegalStateException("认证限流场景有主体维度，调用方必须传入非空主体: " + scene);
        }
        String ip = clientIp == null || clientIp.isBlank() ? UNKNOWN_IP : clientIp;
        if (subject == null) {
            checkDimension(scene, "ip", ip, dimensions.ip(), nowMillis, true);
            return;
        }
        // ① IP 维度只读预检：出口已超限直接拒绝，不为被封来源创建主体键，也不写它的窗口
        checkDimension(scene, "ip", ip, dimensions.ip(), nowMillis, false);
        // ② 主体维度：单个主体的冲击止于这里，不占出口的 IP 配额——否则同一出口（企业 NAT）下
        //    一个账号的重试风暴会连坐该出口的其他所有人
        checkDimension(scene, "subject", subject, dimensions.subject(), nowMillis, true);
        // ③ IP 维度记录放行：预检与记录之间配额可能被并发占满，以这一次的原子结果为准
        checkDimension(scene, "ip", ip, dimensions.ip(), nowMillis, true);
    }

    private AuthRateLimitProperties.Dimensions dimensionsOf(Scene scene) {
        // switch 表达式按枚举穷举：新增场景未接线时编译失败，不会落到无配额分支
        return switch (scene) {
            case CAPTCHA -> new AuthRateLimitProperties.Dimensions(properties.captcha(), null);
            case TENANT_LOGIN -> properties.tenantLogin();
            case PLATFORM_LOGIN -> properties.platformLogin();
            case OAUTH2_TOKEN -> properties.oauth2Token();
        };
    }

    /** 判定一个维度；超限即按该维度的建议重试秒数拒绝。 */
    private void checkDimension(Scene scene, String dimension, String identity, AuthRateLimitProperties.Quota quota,
                                long nowMillis, boolean record) {
        long retryAfter = acquire(scene, dimension, identity, quota, nowMillis, record);
        if (retryAfter > 0) {
            reject(scene, dimension, identity, retryAfter);
        }
    }

    /**
     * 执行单键脚本并折算判定；返回 0 表示放行，正数为建议重试秒数。
     * {@code record} 为 false 时只读预检（剔除窗口外记录、判额，但不写入本次放行）。
     */
    private long acquire(Scene scene, String dimension, String identity, AuthRateLimitProperties.Quota quota,
                         long nowMillis, boolean record) {
        Long verdict;
        try {
            verdict = redis.execute(SLIDING_WINDOW, List.of(KEY_PREFIX + scene.path + ':' + dimension + ':' + identity),
                String.valueOf(nowMillis), String.valueOf(quota.window().toMillis()), String.valueOf(quota.limit()),
                record ? UUID.randomUUID().toString() : "", record ? "1" : "0");
        } catch (RuntimeException unavailable) {
            unavailable(scene, describe(unavailable));
            throw new AuthRateLimitUnavailableException(unavailable);
        }
        if (verdict == null || verdict < 0) {
            unavailable(scene, "脚本未给出合法判定(" + verdict + ")");
            throw new AuthRateLimitUnavailableException(
                new IllegalStateException("auth rate limit script verdict: " + verdict));
        }
        return verdict;
    }

    /** 故障摘要=异常类名加 message：503 响应不带堆栈，排查只靠这一行限频告警。 */
    private static String describe(RuntimeException failure) {
        String message = failure.getMessage();
        return message == null || message.isBlank() ? failure.getClass().getSimpleName()
            : failure.getClass().getSimpleName() + ": " + message;
    }

    private void reject(Scene scene, String dimension, String identity, long retryAfterSeconds) {
        String source = scene.path + ':' + dimension + ':' + identity;
        if (firstWithinMinute("limited:" + source)) {
            log.warn("AUTH_RATE_LIMITED scene={} dimension={} identity={} retryAfterSeconds={}",
                scene.path, dimension, AuthFailureLog.safe(identity, LOG_MAX_LEN), retryAfterSeconds);
        }
        throw new AuthRateLimitedException(retryAfterSeconds);
    }

    private void unavailable(Scene scene, String cause) {
        // 不输出堆栈：故障期间每次认证入口请求都会到达这里，逐条堆栈同样可被用来刷盘
        if (firstWithinMinute("unavailable:" + scene.path)) {
            log.warn("AUTH_RATE_LIMIT_UNAVAILABLE scene={} cause={}", scene.path, AuthFailureLog.safe(cause, LOG_MAX_LEN));
        }
    }

    /** 该来源在本实例一分钟内是否首次告警；登记一步完成，并发冲击的同一瞬只放一条。 */
    private boolean firstWithinMinute(String source) {
        return warnLogged.asMap().putIfAbsent(source, Boolean.TRUE) == null;
    }
}
