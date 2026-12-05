package cn.ac.fage.accessmesh.common.lock;

import java.time.Duration;

/**
 * 事务锁在有界等待内未取得（锁仍被其他事务持有）。
 * <p>
 * 非受检异常：在同步事务内抛出即触发完整回滚，受保护的写入不继续。调用方按并发繁忙处理，
 * 不降级为无锁执行，也不与 Redis 故障混同——取锁技术失败仍以原异常上抛。
 * common 不定义业务错误码，HTTP 状态与对外错误码由宿主服务的异常处理映射。
 * </p>
 */
public class LockBusyException extends RuntimeException {

    public LockBusyException(String lockKey, Duration waitTime) {
        super("Transaction lock busy: key=" + lockKey + ", waitedMs=" + waitTime.toMillis());
    }
}
