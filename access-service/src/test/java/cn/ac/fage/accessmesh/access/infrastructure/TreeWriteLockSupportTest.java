package cn.ac.fage.accessmesh.access.infrastructure;

import cn.ac.fage.accessmesh.common.lock.LockBusyException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.redisson.misc.CompletableFutureWrapper;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 树写锁门面回归锁（T-ACCESS-166）：等待式取锁受配置的有界等待保护，并在取得后登记耗时观测。
 */
class TreeWriteLockSupportTest {

    private static final Long TENANT = 1L;
    private static final String MENU_KEY = TreeWriteLockSupport.lockKey(TENANT,
        TreeWriteLockSupport.TreeLockTarget.SYS_MENU);

    private final RedissonClient redis = mock(RedissonClient.class);
    private final RLock lock = mock(RLock.class);
    private final LockObserveSupport observation = mock(LockObserveSupport.class);

    @AfterEach
    void clearTransaction() {
        TransactionSynchronizationManager.unbindResourceIfPossible(LockObserveSupport.class);
        TransactionSynchronizationManager.clear();
    }

    private void transaction() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.initSynchronization();
    }

    private TreeWriteLockSupport support(Duration waitTimeout) {
        when(observation.remainingWaitBudget(any(), any())).thenAnswer(inv -> inv.getArgument(1));
        return new TreeWriteLockSupport(redis, new LockProperties(waitTimeout, null), observation);
    }

    @Test
    void lockTreeWritesShouldWaitWithConfiguredTimeoutThenRecordObservation() {
        transaction();
        when(redis.getLock(MENU_KEY)).thenReturn(lock);
        when(lock.tryLockAsync(10_000L, -1L, TimeUnit.MILLISECONDS))
            .thenReturn(new CompletableFutureWrapper<>(true));
        when(lock.unlockAsync()).thenReturn(CompletableFutureWrapper.completedNull());
        when(observation.start()).thenReturn(7L);

        support(Duration.ofSeconds(10)).lockTreeWrites(TENANT, TreeWriteLockSupport.TreeLockTarget.SYS_MENU);

        // 等待上限=配置值，租约 -1（watchdog 续期）；取得后才以同一键（tree:{key}）登记观测
        verify(lock).tryLockAsync(10_000L, -1L, TimeUnit.MILLISECONDS);
        InOrder order = inOrder(observation, lock);
        order.verify(observation).start();
        order.verify(lock).tryLockAsync(10_000L, -1L, TimeUnit.MILLISECONDS);
        order.verify(observation).acquired("tree:" + MENU_KEY, TENANT, 7L);
    }

    @Test
    void lockTreeWritesShouldPassShorterConfiguredTimeoutToTheCommonLock() {
        transaction();
        when(redis.getLock(MENU_KEY)).thenReturn(lock);
        when(lock.tryLockAsync(300L, -1L, TimeUnit.MILLISECONDS))
            .thenReturn(new CompletableFutureWrapper<>(true));
        when(lock.unlockAsync()).thenReturn(CompletableFutureWrapper.completedNull());

        support(Duration.ofMillis(300)).lockTreeWrites(TENANT, TreeWriteLockSupport.TreeLockTarget.SYS_MENU);

        verify(lock).tryLockAsync(300L, -1L, TimeUnit.MILLISECONDS);
    }

    @Test
    void lockTreeWritesShouldPropagateBusyWithoutRecordingAHold() {
        transaction();
        when(redis.getLock(MENU_KEY)).thenReturn(lock);
        when(lock.tryLockAsync(10_000L, -1L, TimeUnit.MILLISECONDS))
            .thenReturn(new CompletableFutureWrapper<>(false));

        assertThatThrownBy(() -> support(Duration.ofSeconds(10))
            .lockTreeWrites(TENANT, TreeWriteLockSupport.TreeLockTarget.SYS_MENU))
            .isInstanceOf(LockBusyException.class);

        // 未取得锁：不登记持锁观测，也不触碰他人持有
        verify(observation, never()).acquired(any(), any(), anyLong());
        verify(lock, never()).unlockAsync();
    }

    @Test
    void lockTreeWritesShouldRefuseOutsideTransactionBeforeTouchingRedis() {
        assertThatThrownBy(() -> support(Duration.ofSeconds(10))
            .lockTreeWrites(TENANT, TreeWriteLockSupport.TreeLockTarget.SYS_MENU))
            .isInstanceOf(IllegalStateException.class);

        verifyNoInteractions(redis, lock);
    }

    @Test
    void consecutiveLocksInOneTransactionShouldShareTotalWaitBudget() {
        transaction();
        AtomicLong clock = new AtomicLong(0);
        LockProperties props = new LockProperties(Duration.ofSeconds(8), new LockProperties.Observe(0, 0));
        LockObserveSupport realObserve = new LockObserveSupport(props, clock::get);
        TreeWriteLockSupport realSupport = new TreeWriteLockSupport(redis, props, realObserve);

        String orgKey = TreeWriteLockSupport.lockKey(TENANT, TreeWriteLockSupport.TreeLockTarget.SYS_ORG);
        String roleKey = TreeWriteLockSupport.lockKey(TENANT, TreeWriteLockSupport.TreeLockTarget.ABSTRACT_ROLE);
        RLock orgLock = mock(RLock.class);
        RLock roleLock = mock(RLock.class);
        when(redis.getLock(orgKey)).thenReturn(orgLock);
        when(redis.getLock(roleKey)).thenReturn(roleLock);
        when(orgLock.tryLockAsync(8_000L, -1L, TimeUnit.MILLISECONDS)).thenAnswer(inv -> {
            clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(5_500L));
            return new CompletableFutureWrapper<>(true);
        });
        when(roleLock.tryLockAsync(2_500L, -1L, TimeUnit.MILLISECONDS))
            .thenReturn(new CompletableFutureWrapper<>(true));

        realSupport.lockTreeWrites(TENANT, TreeWriteLockSupport.TreeLockTarget.SYS_ORG);
        realSupport.lockTreeWrites(TENANT, TreeWriteLockSupport.TreeLockTarget.ABSTRACT_ROLE);

        verify(orgLock).tryLockAsync(8_000L, -1L, TimeUnit.MILLISECONDS);
        verify(roleLock).tryLockAsync(2_500L, -1L, TimeUnit.MILLISECONDS);
    }
}
