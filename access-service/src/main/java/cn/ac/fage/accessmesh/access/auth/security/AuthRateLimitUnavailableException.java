package cn.ac.fage.accessmesh.access.auth.security;

/**
 * 无法建立可信的限流状态（限流存储不可用、脚本未给出判定）：调用方必须拒绝，不得按未超限放行。
 * <p>
 * 非受检异常：由 {@code AuthRateLimitExceptionHandler} 映射为 HTTP 503。放行会留下防爆破空窗——
 * 攻击者只需让限流存储不可用即可无限次尝试口令，因此不设降级开关。
 * </p>
 */
public class AuthRateLimitUnavailableException extends RuntimeException {

    public AuthRateLimitUnavailableException(Throwable cause) {
        super("auth rate limit state unavailable", cause);
    }
}
