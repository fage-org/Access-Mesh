package cn.ac.fage.accessmesh.access.infrastructure;

import cn.ac.fage.accessmesh.access.auth.security.AuthRateLimitedException;
import cn.ac.fage.accessmesh.access.auth.security.AuthRateLimitUnavailableException;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.common.model.R;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 认证防爆破限流拒绝的 HTTP 映射（T-ACCESS-182）。
 * <p>
 * 两种拒绝都使用真实 HTTP 状态码（不走业务异常的 HTTP 200）：
 * </p>
 * <ul>
 *   <li>超限：HTTP 429 + {@code AUTH_RATE_LIMITED} + {@code Retry-After}（秒）。响应体只有固定文案，
 *       不披露限流阈值、窗口或命中的维度；</li>
 *   <li>限流器不可用：HTTP 503，信封码取 HTTP 状态——技术性拒绝没有业务码，与同入口
 *       {@code BrowserSessionFilter} 的 503 同形。没有放行分支：放行即防爆破空窗。</li>
 * </ul>
 * <p>
 * 本 advice 以高于 common {@code GlobalExceptionHandler} 的优先级挂载，否则被其 Exception 兜底吞成 500。
 * </p>
 */
@RestControllerAdvice
@Order(0)
public class AuthRateLimitExceptionHandler {

    /** 限流器不可用时的对外文案（登录、验证码与令牌入口共用）。 */
    public static final String UNAVAILABLE_MESSAGE = "认证服务暂不可用，请稍后重试";

    @ExceptionHandler(AuthRateLimitedException.class)
    public R<Void> handleRateLimited(AuthRateLimitedException exception, HttpServletResponse response) {
        response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(exception.retryAfterSeconds()));
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        return R.fail(AccessErrorCode.AUTH_RATE_LIMITED.getCode(), AccessErrorCode.AUTH_RATE_LIMITED.getMessage());
    }

    @ExceptionHandler(AuthRateLimitUnavailableException.class)
    @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
    public R<Void> handleRateUnavailable(AuthRateLimitUnavailableException exception) {
        return R.fail(HttpStatus.SERVICE_UNAVAILABLE.value(), UNAVAILABLE_MESSAGE);
    }
}
