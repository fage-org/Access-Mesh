package cn.ac.fage.accessmesh.common.lock;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.redisson.api.RFuture;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.redisson.misc.CompletableFutureWrapper;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 公共 Redis 事务锁回归锁（T-ACCESS-166 有界等待）。
 * <p>
 * 等待式 {@code lock} 经 {@code tryLockAsync(waitTime, -1, unit)} 有界获取：租约恒为 -1
 * （watchdog 续期），等待耗尽抛 {@link LockBusyException} 且不注册释放；Redis 技术失败不伪装成
 * 竞争；中断、事务结束释放与重入配平的既有契约保持。{@code tryLock} 仍为非等待。
 * </p>
 */
class RedisTransactionLocksTest {

    private static final String KEY = "accessmesh:tree-write-lock:3:1";
    private static final Duration WAIT = Duration.ofMillis(200);

    private final RedissonClient redis = mock(RedissonClient.class);
    private final RLock lock = mock(RLock.class);

    @AfterEach
    void clearTransaction() {
        TransactionSynchronizationManager.clear();
        Thread.interrupted();
    }

    private void transaction() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.initSynchronization();
    }

    private void redisReturnsLock() {
        when(redis.getLock(KEY)).thenReturn(lock);
    }

    private static RFuture<Boolean> result(Boolean value) {
        return new CompletableFutureWrapper<>(value);
    }

    private static RFuture<Void> released() {
        return CompletableFutureWrapper.completedNull();
    }

    private TransactionSynchronization soleSynchronization() {
        return TransactionSynchronizationManager.getSynchronizations().getFirst();
    }

    @Test
    void lockShouldAcquireWithBoundedTryLockAndWatchdogLease() {
        transaction();
        redisReturnsLock();
        when(lock.tryLockAsync(200L, -1L, TimeUnit.MILLISECONDS)).thenReturn(result(true));

        RedisTransactionLocks.lock(redis, KEY, WAIT);

        // 有界等待 + 租约 -1（不设固定租约，由 watchdog 续期）；不再走无限等待的 lockAsync
        verify(lock).tryLockAsync(200L, -1L, TimeUnit.MILLISECONDS);
        verify(lock, never()).lockAsync();
        verify(lock, never()).unlockAsync();
        assertThat(TransactionSynchronizationManager.getSynchronizations()).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2})
    void lockShouldReleaseOnlyAfterTransactionCompletion(int status) {
        transaction();
        redisReturnsLock();
        when(lock.tryLockAsync(200L, -1L, TimeUnit.MILLISECONDS)).thenReturn(result(true));
        when(lock.unlockAsync()).thenReturn(released());

        RedisTransactionLocks.lock(redis, KEY, WAIT);
        TransactionSynchronization synchronization = soleSynchronization();
        synchronization.beforeCompletion();
        verify(lock, never()).unlockAsync();

        synchronization.afterCompletion(status);
        verify(lock).unlockAsync();
    }

    @Test
    void lockShouldThrowBusyAndRegisterNothingWhenWaitElapses() {
        transaction();
        redisReturnsLock();
        when(lock.tryLockAsync(200L, -1L, TimeUnit.MILLISECONDS)).thenReturn(result(false));

        assertThatThrownBy(() -> RedisTransactionLocks.lock(redis, KEY, WAIT))
            .isInstanceOf(LockBusyException.class)
            .hasMessageContaining(KEY)
            .hasMessageContaining("waitedMs=200");
        // 等待耗尽：未取得锁，不得解锁他人的持有，也不得登记释放回调
        verify(lock, never()).unlockAsync();
        assertThat(TransactionSynchronizationManager.getSynchronizations()).isEmpty();
    }

    @Test
    void lockShouldRejectNonPositiveOrMissingWaitBeforeTouchingRedis() {
        transaction();
        assertThatThrownBy(() -> RedisTransactionLocks.lock(redis, KEY, Duration.ZERO))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RedisTransactionLocks.lock(redis, KEY, Duration.ofSeconds(-1)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RedisTransactionLocks.lock(redis, KEY, null))
            .isInstanceOf(NullPointerException.class);
        verifyNoInteractions(redis);
    }

    @Test
    void tryLockShouldStayNonWaitingAndReportContentionAsFalse() {
        transaction();
        redisReturnsLock();
        when(lock.tryLockAsync()).thenReturn(result(false));

        assertThat(RedisTransactionLocks.tryLock(redis, KEY)).isFalse();

        verify(lock).tryLockAsync();
        verify(lock, never()).tryLockAsync(anyLong(), anyLong(), any(TimeUnit.class));
        verify(lock, never()).unlockAsync();
        assertThat(TransactionSynchronizationManager.getSynchronizations()).isEmpty();
    }

    @Test
    void refusesAcquisitionWithoutTransactionOrSynchronization() {
        assertThatThrownBy(() -> RedisTransactionLocks.lock(redis, KEY, WAIT))
            .isInstanceOf(IllegalStateException.class);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        assertThatThrownBy(() -> RedisTransactionLocks.lock(redis, KEY, WAIT))
            .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> RedisTransactionLocks.tryLock(redis, KEY))
            .isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(redis);
    }

    @Test
    void alreadyInterruptedRequestDoesNotStartAnAcquisition() {
        transaction();
        Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(() -> RedisTransactionLocks.lock(redis, KEY, WAIT))
                .isInstanceOf(IllegalStateException.class);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            verifyNoInteractions(redis);
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void interruptedDuringWaitWithLateSuccessShouldReleaseThenFail() {
        transaction();
        redisReturnsLock();
        when(lock.tryLockAsync(200L, -1L, TimeUnit.MILLISECONDS)).thenAnswer(invocation -> {
            // 等待期间被中断：结果仍须等到确定，迟到取得的锁先释放再以技术异常退出
            Thread.currentThread().interrupt();
            return result(true);
        });
        when(lock.unlockAsync()).thenReturn(released());

        assertThatThrownBy(() -> RedisTransactionLocks.lock(redis, KEY, WAIT))
            .isInstanceOf(IllegalStateException.class)
            .isNotInstanceOf(LockBusyException.class);
        assertThat(Thread.currentThread().isInterrupted()).isTrue();
        verify(lock).unlockAsync();
        assertThat(TransactionSynchronizationManager.getSynchronizations()).isEmpty();
    }

    @Test
    void interruptedDuringWaitWithoutAcquisitionShouldFailWithoutRelease() {
        transaction();
        redisReturnsLock();
        when(lock.tryLockAsync(200L, -1L, TimeUnit.MILLISECONDS)).thenAnswer(invocation -> {
            Thread.currentThread().interrupt();
            return result(false);
        });

        assertThatThrownBy(() -> RedisTransactionLocks.lock(redis, KEY, WAIT))
            .isInstanceOf(IllegalStateException.class)
            .isNotInstanceOf(LockBusyException.class);
        verify(lock, never()).unlockAsync();
    }

    @Test
    void redisFailureDoesNotFallBackToAnUnlockedWrite() {
        transaction();
        redisReturnsLock();
        when(lock.tryLockAsync(200L, -1L, TimeUnit.MILLISECONDS))
            .thenReturn(new CompletableFutureWrapper<>(new IllegalStateException("Redis unavailable")));

        // 技术失败原样上抛（不是 LockBusyException），不登记释放
        assertThatThrownBy(() -> RedisTransactionLocks.lock(redis, KEY, WAIT))
            .isInstanceOf(CompletionException.class)
            .isNotInstanceOf(LockBusyException.class)
            .hasRootCauseMessage("Redis unavailable");
        verify(lock, never()).unlockAsync();
        assertThat(TransactionSynchronizationManager.getSynchronizations()).isEmpty();
    }

    @Test
    void failedCompletionRegistrationReleasesImmediately() {
        transaction();
        redisReturnsLock();
        when(lock.tryLockAsync(200L, -1L, TimeUnit.MILLISECONDS)).thenAnswer(invocation -> {
            // 取锁成功后事务同步被停用：登记释放回调失败
            TransactionSynchronizationManager.clearSynchronization();
            return result(true);
        });
        when(lock.unlockAsync()).thenReturn(released());

        assertThatThrownBy(() -> RedisTransactionLocks.lock(redis, KEY, WAIT))
            .isInstanceOf(IllegalStateException.class);
        verify(lock).unlockAsync();
    }

    @Test
    void releaseFailureDoesNotRewriteCommittedOutcome() {
        transaction();
        redisReturnsLock();
        when(lock.tryLockAsync(200L, -1L, TimeUnit.MILLISECONDS)).thenReturn(result(true));
        when(lock.unlockAsync()).thenReturn(new CompletableFutureWrapper<>(
            new IllegalStateException("Redis unavailable")));

        RedisTransactionLocks.lock(redis, KEY, WAIT);
        assertThatCode(() -> soleSynchronization().afterCompletion(0)).doesNotThrowAnyException();
    }

    @Test
    void reentrantAcquisitionsInOneTransactionShouldReleaseOnceEach() {
        transaction();
        redisReturnsLock();
        when(lock.tryLockAsync(200L, -1L, TimeUnit.MILLISECONDS)).thenReturn(result(true));
        when(lock.unlockAsync()).thenReturn(released());

        // 同事务同 key 重入：N 次加锁 N 次解锁，各自登记释放回调（配平不变）
        RedisTransactionLocks.lock(redis, KEY, WAIT);
        RedisTransactionLocks.lock(redis, KEY, WAIT);

        var synchronizations = TransactionSynchronizationManager.getSynchronizations();
        assertThat(synchronizations).hasSize(2);
        synchronizations.forEach(synchronization -> synchronization.afterCompletion(0));
        verify(lock, org.mockito.Mockito.times(2)).unlockAsync();
    }
}
