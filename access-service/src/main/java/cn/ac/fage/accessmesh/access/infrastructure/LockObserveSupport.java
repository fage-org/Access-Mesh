package cn.ac.fage.accessmesh.access.infrastructure;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * 事务锁耗时观测（T-ACCESS-166，承接原 T-PERM-127 的纯日志需求）。
 * <p>
 * 记录两类耗时：等待耗时（取锁调用的耗时，取到后立即输出）与持锁耗时（事务内首次取得该锁到
 * 事务结束）。同一事务对同一把锁的重复获取只记一次等待与一次持锁——去重只作用于日志，
 * 每次实际获取与释放仍由取锁方配平。事务结果取自 afterCompletion 状态
 * （COMMIT / ROLLBACK / 其余为 UNKNOWN）。日志只含锁名、租户、requestId 与耗时，不含业务数据；
 * 达到阈值输出 WARN，否则 DEBUG，0 表示不告警。观测自身的失败只告警，不改变事务结果。
 * </p>
 * <p>
 * 构造器为包私有，由 {@link LockConfiguration} 装配；单调时钟可注入以便测试控制耗时。
 * </p>
 */
public class LockObserveSupport {

    private static final Logger log = LoggerFactory.getLogger(LockObserveSupport.class);

    /** 事务级去重与持锁起点的承载体，随当前事务绑定，事务结束解绑。 */
    private static final Object SCOPE_KEY = LockObserveSupport.class;

    private final LockProperties.Observe thresholds;
    private final LongSupplier nanoTime;

    LockObserveSupport(LockProperties.Observe thresholds, LongSupplier nanoTime) {
        this.thresholds = thresholds;
        this.nanoTime = nanoTime;
    }

    /** 取锁前调用，记录单调时钟起点。 */
    public long start() {
        return nanoTime.getAsLong();
    }

    /**
     * 取得锁后调用：输出等待耗时，并为该事务内首次取得的锁登记事务结束时的持锁耗时。
     *
     * @param lock        锁名（{@code subject} 或 {@code tree:{key}}）
     * @param tenantId    租户 ID
     * @param startedNanos {@link #start()} 返回的起点
     * @return 是否为该事务对该锁的首次记录（重复获取返回 false 且不重复登记）
     */
    public boolean acquired(String lock, Long tenantId, long startedNanos) {
        try {
            Scope scope = (Scope) TransactionSynchronizationManager.getResource(SCOPE_KEY);
            if (scope != null && scope.holds.containsKey(lock)) {
                return false;
            }
            long acquiredAt = nanoTime.getAsLong();
            String requestId = AccessRequestContext.getRequestId();
            long waitMs = TimeUnit.NANOSECONDS.toMillis(acquiredAt - startedNanos);
            emit(warn(waitMs, thresholds.warnWaitMs()),
                "Transaction lock wait: lock={} tenantId={} requestId={} waitMs={}", lock, tenantId, requestId, waitMs);

            if (scope == null) {
                scope = new Scope();
                Scope bound = scope;
                try {
                    TransactionSynchronizationManager.bindResource(SCOPE_KEY, scope);
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override
                        public void afterCompletion(int status) {
                            complete(bound, status);
                        }

                        @Override
                        public void suspend() {
                            TransactionSynchronizationManager.unbindResource(SCOPE_KEY);
                        }

                        @Override
                        public void resume() {
                            TransactionSynchronizationManager.bindResource(SCOPE_KEY, bound);
                        }
                    });
                } catch (RuntimeException registrationFailure) {
                    // 线程池线程会复用：登记失败必须撤回已绑定的作用域，否则残留在本线程上的
                    // 去重记录会让后续事务对同一把锁的首次获取被误判为已记录
                    TransactionSynchronizationManager.unbindResourceIfPossible(SCOPE_KEY);
                    throw registrationFailure;
                }
            }
            scope.holds.put(lock, new Hold(tenantId, requestId, acquiredAt));
            return true;
        } catch (RuntimeException failure) {
            // 观测失败只告警：取锁结果与事务结果均已确定，不因日志改写
            log.warn("Transaction lock observation failed: lock={}", lock, failure);
            return false;
        }
    }

    private void complete(Scope scope, int status) {
        try {
            TransactionSynchronizationManager.unbindResourceIfPossible(SCOPE_KEY);
            long endedAt = nanoTime.getAsLong();
            String outcome = switch (status) {
                case TransactionSynchronization.STATUS_COMMITTED -> "COMMIT";
                case TransactionSynchronization.STATUS_ROLLED_BACK -> "ROLLBACK";
                default -> "UNKNOWN";
            };
            scope.holds.forEach((lock, hold) -> {
                long holdMs = TimeUnit.NANOSECONDS.toMillis(endedAt - hold.acquiredAt());
                emit(warn(holdMs, thresholds.warnHoldMs()),
                    "Transaction lock hold: lock={} tenantId={} requestId={} holdMs={} outcome={}",
                    lock, hold.tenantId(), hold.requestId(), holdMs, outcome);
            });
        } catch (RuntimeException failure) {
            log.warn("Transaction lock observation failed at transaction completion: {}", failure.toString());
        }
    }

    /** 阈值为 0 表示不告警；达到阈值告警，否则 DEBUG。 */
    private static boolean warn(long millis, long warnThresholdMs) {
        return warnThresholdMs > 0 && millis >= warnThresholdMs;
    }

    private static void emit(boolean warn, String format, Object... arguments) {
        if (warn) {
            log.warn(format, arguments);
        } else {
            log.debug(format, arguments);
        }
    }

    /** 单个事务已记录的锁（按首次取得顺序）。 */
    private static final class Scope {
        private final Map<String, Hold> holds = new LinkedHashMap<>();
    }

    private record Hold(Long tenantId, String requestId, long acquiredAt) {
    }
}
