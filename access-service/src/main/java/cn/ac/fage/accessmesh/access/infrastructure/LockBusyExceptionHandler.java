package cn.ac.fage.accessmesh.access.infrastructure;

import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.common.lock.LockBusyException;
import cn.ac.fage.accessmesh.common.model.R;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 事务锁等待超时的 HTTP 映射（T-ACCESS-166）。
 * <p>
 * {@code LockBusyException} 表示树写锁在有界等待内未取得：锁仍被其他事务持有，本事务已回滚、
 * 未写入任何数据。映射为 HTTP 409 + 并发繁忙业务码——锁竞争是调用方稍后重试即可恢复的并发
 * 冲突，不是服务故障，不落 5xx（不计入服务错误率告警）。
 * Redis 取锁的技术失败不走本映射，仍按 500 系统异常处理。本 advice 以高于 common
 * {@code GlobalExceptionHandler} 的优先级挂载，否则被其 Exception 兜底吞成 500。
 * 对外只回友好提示，锁键等内部信息只进日志。
 * </p>
 */
@RestControllerAdvice
@Order(0)
public class LockBusyExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(LockBusyExceptionHandler.class);

    @ExceptionHandler(LockBusyException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public R<Void> handleLockBusy(LockBusyException e) {
        log.warn("LockBusyException: {}", e.getMessage());
        return R.fail(AccessErrorCode.LOCK_BUSY.getCode(), AccessErrorCode.LOCK_BUSY.getMessage());
    }
}
