package cn.ac.fage.accessmesh.access.auth.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * 认证入口防爆破限流参数（{@code access.auth.rate-limit.*}，T-ACCESS-182）。
 * <p>
 * 每个维度是一个独立的滑动窗口配额：窗口内至多放行 {@code limit} 次，被拒请求不计入窗口。
 * 登录与令牌场景恒有 IP 与主体两个维度（任一超限即拒绝）；图形验证码只有 IP 维度。
 * 只覆盖一个叶子（如 {@code tenant-login.ip.limit}）时，同场景另一维度与其它场景保持默认——
 * 部分覆盖不得静默删掉一个维度。取值不合法（配额不在 1～20,000、窗口不在 1 秒～24 小时）或键名拼错时
 * 绑定失败，不留无限流的可运行形态；窗口有上限，毫秒值不可能溢出。
 * </p>
 */
@ConfigurationProperties(prefix = "access.auth.rate-limit", ignoreUnknownFields = false)
public record AuthRateLimitProperties(Quota captcha, Dimensions tenantLogin, Dimensions platformLogin,
                                      Dimensions oauth2Token) {

    /** 窗口下限：更短的窗口在毫秒级抖动下没有稳定的配额语义。 */
    static final Duration MIN_WINDOW = Duration.ofSeconds(1);

    /** 窗口上限：更长的窗口只会出自笔误（默认值最长 60 秒）。 */
    static final Duration MAX_WINDOW = Duration.ofHours(24);

    /**
     * 配额上限：配额即单键的元素上限——每次放行都往该维度的有序集合写入一个元素（约 115～145 字节），
     * 20,000 次约 2.5 MB；放到百万级就是 110 MB 的单键与上百毫秒的批量剔除，会拖慢承载会话的同一个 Redis。
     * 默认值最大 600 次，企业出口 NAT 放大几十倍仍在上限内。
     */
    static final long MAX_LIMIT = 20_000L;

    private static final Quota CAPTCHA_DEFAULT = new Quota(600L, Duration.ofSeconds(60));
    private static final Dimensions TENANT_LOGIN_DEFAULT = new Dimensions(
        new Quota(300L, Duration.ofSeconds(60)), new Quota(20L, Duration.ofSeconds(60)));
    private static final Dimensions PLATFORM_LOGIN_DEFAULT = new Dimensions(
        new Quota(60L, Duration.ofSeconds(60)), new Quota(20L, Duration.ofSeconds(60)));
    private static final Dimensions OAUTH2_TOKEN_DEFAULT = new Dimensions(
        new Quota(300L, Duration.ofSeconds(60)), new Quota(600L, Duration.ofSeconds(60)));

    public AuthRateLimitProperties {
        captcha = merge(captcha, CAPTCHA_DEFAULT, "captcha");
        tenantLogin = merge(tenantLogin, TENANT_LOGIN_DEFAULT, "tenant-login");
        platformLogin = merge(platformLogin, PLATFORM_LOGIN_DEFAULT, "platform-login");
        oauth2Token = merge(oauth2Token, OAUTH2_TOKEN_DEFAULT, "oauth2-token");
    }

    /** 值对象绑定时未覆盖的叶子为 null：逐叶子补默认，再校验。 */
    private static Quota merge(Quota configured, Quota fallback, String path) {
        long limit = configured == null || configured.limit() == null ? fallback.limit() : configured.limit();
        Duration window = configured == null || configured.window() == null ? fallback.window() : configured.window();
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new IllegalArgumentException(
                "access.auth.rate-limit." + path + ".limit 必须在 1 到 " + MAX_LIMIT + " 之间，当前值: " + limit);
        }
        if (window.compareTo(MIN_WINDOW) < 0 || window.compareTo(MAX_WINDOW) > 0) {
            throw new IllegalArgumentException(
                "access.auth.rate-limit." + path + ".window 必须在 1 秒到 24 小时之间，当前值: " + window);
        }
        return new Quota(limit, window);
    }

    private static Dimensions merge(Dimensions configured, Dimensions fallback, String scene) {
        if (configured == null) return fallback;
        return new Dimensions(merge(configured.ip(), fallback.ip(), scene + ".ip"),
            merge(configured.subject(), fallback.subject(), scene + ".subject"));
    }

    /**
     * 单维度滑动窗口配额。
     *
     * @param limit  窗口内放行的请求数上限
     * @param window 窗口长度
     */
    public record Quota(Long limit, Duration window) {
    }

    /**
     * 双维度场景配额：IP 维度与主体维度（账号，或租户加客户端）各自独立计数，任一超限即拒绝。
     */
    public record Dimensions(Quota ip, Quota subject) {
    }
}
