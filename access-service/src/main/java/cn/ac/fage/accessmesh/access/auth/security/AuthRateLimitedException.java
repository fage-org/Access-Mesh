package cn.ac.fage.accessmesh.access.auth.security;

/**
 * 认证入口在滑动窗口内的请求数超过配额。
 * <p>
 * 非受检异常：由 {@code AuthRateLimitExceptionHandler} 映射为 HTTP 429 + {@code AUTH_RATE_LIMITED(10912)}
 * + {@code Retry-After} 响应头。调用方不得吞掉后继续认证；对外文案不披露限流阈值。
 * </p>
 */
public class AuthRateLimitedException extends RuntimeException {

    private final long retryAfterSeconds;

    public AuthRateLimitedException(long retryAfterSeconds) {
        super("auth rate limited, retryAfterSeconds=" + retryAfterSeconds);
        this.retryAfterSeconds = retryAfterSeconds;
    }

    /** 距窗口内最早一次放行滑出窗口的秒数（不小于 1），即建议调用方重试的等待时间。 */
    public long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
