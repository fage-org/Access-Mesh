package cn.ac.fage.accessmesh.access.infrastructure;

import cn.ac.fage.accessmesh.common.lock.LockBusyException;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 事务锁耗时观测回归锁（T-ACCESS-166，承接原 T-PERM-127）。
 * <p>
 * 可控单调时钟 + 日志事件收集：等待耗时取到即输出、持锁耗时事务结束才输出；同事务同锁只记一次；
 * 达到阈值 WARN、否则 DEBUG、阈值 0 不告警；观测失败不向调用方抛出。
 * </p>
 */
class LockObserveSupportTest {

    private final AtomicLong nanos = new AtomicLong();
    private RecordingAppender appender;
    private LockObserveSupport support;

    @BeforeEach
    void setUp() {
        appender = attach();
        support = new LockObserveSupport(new LockProperties.Observe(1000, 5000), nanos::get);
    }

    @AfterEach
    void tearDown() {
        // clear() 不解绑事务资源：显式撤掉本线程上可能残留的观测作用域，避免串扰后续用例
        TransactionSynchronizationManager.unbindResourceIfPossible(LockObserveSupport.class);
        TransactionSynchronizationManager.clear();
        AccessRequestContext.clear();
        detach(appender);
    }

    private void transaction() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.initSynchronization();
    }

    /** 以给定等待耗时取得一把锁（时钟推进 waitMs）。 */
    private void acquire(String lock, long waitMs) {
        long started = nanos.get();
        nanos.addAndGet(waitMs * 1_000_000L);
        assertThat(support.acquired(lock, 1L, started)).isTrue();
    }

    private void advanceMs(long millis) {
        nanos.addAndGet(millis * 1_000_000L);
    }

    private TransactionSynchronization completion() {
        return TransactionSynchronizationManager.getSynchronizations().getFirst();
    }

    private List<LogEvent> events(String prefix) {
        return appender.events().stream()
            .filter(event -> event.getMessage().getFormattedMessage().startsWith(prefix))
            .toList();
    }

    private static String message(LogEvent event) {
        return event.getMessage().getFormattedMessage();
    }

    @Test
    void waitShouldLogDebugBelowThresholdAndWarnAtThreshold() {
        transaction();
        acquire("tree:below", 999);
        acquire("tree:at", 1000);

        assertThat(events("Transaction lock wait: lock=tree:below")).singleElement()
            .satisfies(event -> {
                assertThat(event.getLevel()).isEqualTo(Level.DEBUG);
                assertThat(message(event)).contains("tenantId=1").contains("waitMs=999");
            });
        assertThat(events("Transaction lock wait: lock=tree:at")).singleElement()
            .satisfies(event -> {
                assertThat(event.getLevel()).isEqualTo(Level.WARN);
                assertThat(message(event)).contains("waitMs=1000");
            });
        // 等待事件不含事务结果与业务数据，持锁事件在事务结束前不输出
        assertThat(events("Transaction lock hold:")).isEmpty();
    }

    @Test
    void holdShouldBeLoggedOnlyAfterTransactionCompletion() {
        transaction();
        acquire("subject", 10);
        advanceMs(5_000);

        // 事务未结束：持锁耗时未定，不输出
        assertThat(events("Transaction lock hold:")).isEmpty();

        completion().afterCompletion(TransactionSynchronization.STATUS_COMMITTED);

        assertThat(events("Transaction lock hold: lock=subject")).singleElement()
            .satisfies(event -> {
                // 持锁耗时=首次取得到事务结束（5000ms），达到 warn-hold-ms 输出 WARN
                assertThat(event.getLevel()).isEqualTo(Level.WARN);
                assertThat(message(event)).contains("holdMs=5000").contains("outcome=COMMIT");
            });
        // 作用域随事务结束解绑：后续事务重新计数
        assertThat(TransactionSynchronizationManager.getResource(LockObserveSupport.class)).isNull();
    }

    @Test
    void holdBelowThresholdShouldLogDebug() {
        transaction();
        acquire("subject", 0);
        advanceMs(4_999);

        completion().afterCompletion(TransactionSynchronization.STATUS_COMMITTED);

        assertThat(events("Transaction lock hold:")).singleElement()
            .satisfies(event -> assertThat(event.getLevel()).isEqualTo(Level.DEBUG));
    }

    @ParameterizedTest
    @ValueSource(ints = {TransactionSynchronization.STATUS_ROLLED_BACK, TransactionSynchronization.STATUS_UNKNOWN})
    void holdOutcomeShouldFollowCompletionStatus(int status) {
        transaction();
        acquire("subject", 0);

        completion().afterCompletion(status);

        String expected = status == TransactionSynchronization.STATUS_ROLLED_BACK ? "ROLLBACK" : "UNKNOWN";
        assertThat(events("Transaction lock hold:")).singleElement()
            .satisfies(event -> assertThat(message(event)).contains("outcome=" + expected));
    }

    @Test
    void sameLockAcquiredTwiceInOneTransactionShouldLogOnce() {
        transaction();
        acquire("tree:menu", 20);
        advanceMs(50);

        // 同事务同锁重复获取：不重复记录等待，也不重复登记事务结束回调
        assertThat(support.acquired("tree:menu", 1L, nanos.get())).isFalse();

        assertThat(events("Transaction lock wait: lock=tree:menu")).hasSize(1);
        assertThat(TransactionSynchronizationManager.getSynchronizations()).hasSize(1);
        completion().afterCompletion(TransactionSynchronization.STATUS_COMMITTED);
        assertThat(events("Transaction lock hold: lock=tree:menu")).hasSize(1);
    }

    @Test
    void differentLocksInOneTransactionShouldEachBeLogged() {
        transaction();
        acquire("tree:menu", 20);
        acquire("tree:org", 30);

        assertThat(events("Transaction lock wait:")).hasSize(2);
        // 一个事务只登记一个结束回调，多把锁的持锁耗时在该回调内一并输出
        assertThat(TransactionSynchronizationManager.getSynchronizations()).hasSize(1);
        completion().afterCompletion(TransactionSynchronization.STATUS_COMMITTED);
        assertThat(events("Transaction lock hold: lock=tree:menu")).hasSize(1);
        assertThat(events("Transaction lock hold: lock=tree:org")).hasSize(1);
    }

    @Test
    void requestIdShouldFollowTheBoundRequestContext() {
        transaction();
        AccessRequestContext.bind(RequestContext.user(1L, 9L).withRequestId("req-42"));
        acquire("subject", 5);

        assertThat(events("Transaction lock wait: lock=subject")).singleElement()
            .satisfies(event -> assertThat(message(event)).contains("requestId=req-42"));

        // 非 HTTP 线程（无请求上下文）：requestId 如实为 null，不合成
        AccessRequestContext.clear();
        acquire("tree:menu", 5);
        assertThat(events("Transaction lock wait: lock=tree:menu")).singleElement()
            .satisfies(event -> assertThat(message(event)).contains("requestId=null"));
    }

    @Test
    void zeroThresholdShouldNeverWarn() {
        support = new LockObserveSupport(new LockProperties.Observe(0, 0), nanos::get);
        transaction();
        acquire("subject", 60_000);
        advanceMs(60_000);
        completion().afterCompletion(TransactionSynchronization.STATUS_COMMITTED);

        assertThat(appender.events()).extracting(LogEvent::getLevel)
            .containsOnly(Level.DEBUG);
    }

    @Test
    void observationFailureShouldNotPropagateToTheCallerNorLeakTheScope() {
        // 事务标记在位但同步回调未启用：登记结束回调必然失败——观测只告警，取锁结果不受影响
        TransactionSynchronizationManager.setActualTransactionActive(true);

        assertThatCode(() -> assertThat(support.acquired("tree:menu", 1L, nanos.get())).isFalse())
            .doesNotThrowAnyException();

        // 线程池线程会复用：失败的作用域不得残留，否则本线程的后续事务对同一把锁不再记录
        assertThat(TransactionSynchronizationManager.getResource(LockObserveSupport.class)).isNull();
        transaction();
        assertThat(support.acquired("tree:menu", 1L, nanos.get())).isTrue();
    }

    /**
     * REQUIRES_NEW 嵌套：外层挂起时作用域随同步解绑，内层事务独立计数；外层恢复后继续按
     * 外层首次取得的时刻计算持锁耗时。
     */
    @Test
    void nestedTransactionShouldKeepOuterScopeIsolatedAcrossSuspendAndResume() {
        transaction();
        acquire("tree:menu", 10);
        TransactionSynchronization outer = completion();

        // 外层挂起：同步先解绑自身资源，同步集合由事务管理器另存
        outer.suspend();
        List<TransactionSynchronization> suspended = List.copyOf(
            TransactionSynchronizationManager.getSynchronizations());
        TransactionSynchronizationManager.clearSynchronization();
        TransactionSynchronizationManager.initSynchronization();

        assertThat(support.acquired("tree:menu", 1L, nanos.get())).isTrue();
        completion().afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
        assertThat(events("Transaction lock hold: lock=tree:menu")).singleElement()
            .satisfies(event -> assertThat(message(event)).contains("outcome=ROLLBACK"));

        // 外层恢复：同步集合还原，作用域资源随 resume 重新绑定
        TransactionSynchronizationManager.clearSynchronization();
        TransactionSynchronizationManager.initSynchronization();
        suspended.forEach(TransactionSynchronizationManager::registerSynchronization);
        outer.resume();
        assertThat(support.acquired("tree:menu", 1L, nanos.get()))
            .as("外层已记录过该锁，恢复后重复获取仍去重").isFalse();

        advanceMs(2_000);
        outer.afterCompletion(TransactionSynchronization.STATUS_COMMITTED);
        List<LogEvent> holds = events("Transaction lock hold: lock=tree:menu");
        assertThat(holds).hasSize(2);
        // 持锁耗时仍自外层首次取得（时钟 10ms）起算，到外层事务结束（时钟 2010ms）止
        assertThat(message(holds.get(1))).contains("outcome=COMMIT").contains("holdMs=2000");
    }

    @Test
    void sharedWaitBudgetShouldDeductElapsedWaitAcrossLocksAndThrowWhenExhausted() {
        support = new LockObserveSupport(
            new LockProperties(Duration.ofSeconds(8), new LockProperties.Observe(1000, 5000)), nanos::get);
        transaction();

        assertThat(support.remainingWaitBudget("tree:org", null)).isEqualTo(Duration.ofSeconds(8));
        acquire("tree:org", 5_000);
        // 消耗 5s 后，同一事务下一把锁仅剩 3s 预算
        assertThat(support.remainingWaitBudget("tree:role", null)).isEqualTo(Duration.ofSeconds(3));
        acquire("tree:role", 3_000);
        // 预算耗尽后，第三把锁立即抛出 LockBusyException，不再放大等待
        assertThatThrownBy(() -> support.remainingWaitBudget("tree:res", null))
            .isInstanceOf(LockBusyException.class);
    }

    private static RecordingAppender attach() {
        var logger = (org.apache.logging.log4j.core.Logger) LogManager.getLogger(LockObserveSupport.class);
        var recorder = new RecordingAppender();
        recorder.start();
        logger.addAppender(recorder);
        logger.setLevel(Level.DEBUG);
        return recorder;
    }

    private static void detach(RecordingAppender recorder) {
        var logger = (org.apache.logging.log4j.core.Logger) LogManager.getLogger(LockObserveSupport.class);
        logger.removeAppender(recorder);
        logger.setLevel(null);
        recorder.stop();
    }

    /** 轻量事件收集 appender（log4j-core test 工件不在 classpath，自持最小实现）。 */
    static final class RecordingAppender extends org.apache.logging.log4j.core.appender.AbstractAppender {
        private final List<LogEvent> events = new ArrayList<>();

        RecordingAppender() {
            super("lock-observe-recorder", null, null, true, Property.EMPTY_ARRAY);
        }

        @Override
        public void append(LogEvent event) {
            events.add(event.toImmutable());
        }

        List<LogEvent> events() {
            return events;
        }
    }
}
