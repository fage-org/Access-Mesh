package cn.ac.fage.accessmesh.access.infrastructure;

import cn.ac.fage.accessmesh.common.lock.LockBusyException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * 事务锁耗时观测与事务级共享等待预算（T-ACCESS-166，阶段一评审加固）。
 * <p>
 * 1. 记录两类耗时：等待耗时（取锁调用的耗时，取到后立即输出）与持锁耗时（事务内首次取得该锁到
 * 事务结束）。同一事务对同一把锁的重复获取只记一次等待与一次持锁——去重只作用于日志，
 * 每次实际获取与释放仍由取锁方配平。事务结果取自 afterCompletion 状态
 * （COMMIT / ROLLBACK / 其余为 UNKNOWN）。日志只含锁名、租户、requestId 与耗时，不含业务数据；
 * 达到阈值输出 WARN，否则 DEBUG，0 表示不告警。观测自身的失败只告警，不改变事务结果。
 * </p>
 * <p>
 * 2. 维护同一事务内所有事务锁（树写锁与主体锁）共享的等待总预算：首次取锁时按配置的
 * {@code accessmesh.lock.wait-timeout} 初始化预算，每次实际取锁后扣除已消耗等待时长；
 * 后续取锁只使用剩余预算，预算耗尽直接抛 {@link LockBusyException}，防止串行多锁把等待放大为 N 倍。
 * </p>
 * <p>
 * 构造器为包私有，由 {@link LockConfiguration} 装配；单调时钟可注入以便测试控制耗时。
 * </p>
 */
public class LockObserveSupport {

    private static final Logger log = LoggerFactory.getLogger(LockObserveSupport.class);

    /** 事务级去重、等待预算与持锁起点的承载体，随当前事务绑定，事务结束解绑。 */
    private static final Object SCOPE_KEY = LockObserveSupport.class;

    private final Duration waitTimeout;
    private final LockProperties.Observe thresholds;
    private final LongSupplier nanoTime;

    public LockObserveSupport(LockProperties properties, LongSupplier nanoTime) {
        this.waitTimeout = properties.waitTimeout();
        this.thresholds = properties.observe();
        this.nanoTime = nanoTime;
    }

    LockObserveSupport(LockProperties.Observe thresholds, LongSupplier nanoTime) {
        this(new LockProperties(Duration.ofSeconds(8), thresholds), nanoTime);
    }

    /** 取锁前调用，记录单调时钟起点。 */
    public long start() {
        return nanoTime.getAsLong();
    }

    /**
     * 获取当前事务本次取锁可用的剩余等待预算（同一事务内多把锁共享一份总预算）。
     * 剩余预算耗尽时直接抛 {@link LockBusyException}，不再进入下一把锁的等待。
     *
     * @param lockKey  锁名（用于异常信息）
     * @param fallback 调用方偏好的单次上限（可空，默认使用配置的 {@code wait-timeout}）
     * @return 本次取锁允许等待的正时长
     */
    public Duration remainingWaitBudget(String lockKey, Duration fallback) {
        Duration effective = fallback != null ? fallback : waitTimeout;
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return effective;
        }
        Scope scope = getOrCreateScope(effective);
        if (scope == null) {
            return effective;
        }
        long remainingNanos = scope.remainingWaitNanos;
        if (remainingNanos <= 0) {
            throw new LockBusyException(lockKey, effective);
        }
        long remainingMillis = TimeUnit.NANOSECONDS.toMillis(remainingNanos);
        if (remainingMillis <= 0) {
            remainingMillis = 1L;
        }
        return Duration.ofMillis(Math.min(remainingMillis, effective.toMillis()));
    }

    /**
     * 取得锁后调用：扣减事务级剩余等待预算、输出等待耗时，并为该事务内首次取得的锁登记事务结束时的持锁耗时。
     *
     * @param lock         锁名（{@code subject} 或 {@code tree:{key}}）
     * @param tenantId     租户 ID
     * @param startedNanos {@link #start()} 返回的起点
     * @return 是否为该事务对该锁的首次记录（重复获取返回 false 且不重复登记）
     */
    public boolean acquired(String lock, Long tenantId, long startedNanos) {
        try {
            long acquiredAt = nanoTime.getAsLong();
            long waitedNanos = Math.max(0L, acquiredAt - startedNanos);
            Scope scope = (Scope) TransactionSynchronizationManager.getResource(SCOPE_KEY);
            if (scope != null) {
                scope.remainingWaitNanos = Math.max(0L, scope.remainingWaitNanos - waitedNanos);
                if (scope.holds.containsKey(lock)) {
                    return false;
                }
            }
            String requestId = AccessRequestContext.getRequestId();
            long waitMs = TimeUnit.NANOSECONDS.toMillis(waitedNanos);
            emit(warn(waitMs, thresholds.warnWaitMs()),
                "Transaction lock wait: lock={} tenantId={} requestId={} waitMs={}", lock, tenantId, requestId, waitMs);

            if (scope == null) {
                scope = createScopeOrThrow(waitTimeout);
                scope.remainingWaitNanos = Math.max(0L, scope.remainingWaitNanos - waitedNanos);
            }
            scope.holds.put(lock, new Hold(tenantId, requestId, acquiredAt));
            return true;
        } catch (RuntimeException failure) {
            // 观测失败只告警：取锁结果与事务结果均已确定，不因日志改写
            log.warn("Transaction lock observation failed: lock={}", lock, failure);
            return false;
        }
    }

    private Scope getOrCreateScope(Duration budget) {
        Scope existing = (Scope) TransactionSynchronizationManager.getResource(SCOPE_KEY);
        if (existing != null) {
            return existing;
        }
        try {
            return createScopeOrThrow(budget);
        } catch (RuntimeException failure) {
            log.warn("Transaction lock scope registration failed: {}", failure.toString());
            return null;
        }
    }

    private Scope createScopeOrThrow(Duration budget) {
        Scope scope = new Scope(budget.toNanos());
        try {
            TransactionSynchronizationManager.bindResource(SCOPE_KEY, scope);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    complete(scope, status);
                }

                @Override
                public void suspend() {
                    TransactionSynchronizationManager.unbindResource(SCOPE_KEY);
                }

                @Override
                public void resume() {
                    TransactionSynchronizationManager.bindResource(SCOPE_KEY, scope);
                }
            });
            return scope;
        } catch (RuntimeException registrationFailure) {
            // 线程池线程会复用：登记失败必须撤回已绑定的作用域，否则残留在本线程上的
            // 去重记录会让后续事务对同一把锁的首次获取被误判为已记录
            TransactionSynchronizationManager.unbindResourceIfPossible(SCOPE_KEY);
            throw registrationFailure;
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

    /** 单个事务已记录的锁（按首次取得顺序）与共享剩余等待预算。 */
    private static final class Scope {
        private final Map<String, Hold> holds = new LinkedHashMap<>();
        private long remainingWaitNanos;

        private Scope(long initialWaitNanos) {
            this.remainingWaitNanos = initialWaitNanos;
        }
    }

    private record Hold(Long tenantId, String requestId, long acquiredAt) {
    }
}
