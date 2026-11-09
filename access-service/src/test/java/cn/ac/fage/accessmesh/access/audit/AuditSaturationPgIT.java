package cn.ac.fage.accessmesh.access.audit;

import cn.ac.fage.accessmesh.access.audit.entity.OperationLog;
import cn.ac.fage.accessmesh.access.audit.mapper.OperationLogMapper;
import cn.ac.fage.accessmesh.access.audit.service.domain.AuditDomainService;
import cn.ac.fage.accessmesh.access.infrastructure.config.AsyncConfig;
import cn.ac.fage.accessmesh.access.it.ItInfra;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * 审计饱和与事务连接占用实测（T-ACCESS-151，真实 PG + ItInfra）。
 * <p>
 * 单元层已有证据（AsyncConfigTest 池满降级、QueryAuditAndTraceTest 提交失败隔离/请求关联）
 * 不重复；本类补真实连接池下的实测，对应任务卡验收：
 * </p>
 * <ul>
 * <li>A 异步正常路径：外层业务事务占连接期间，证据经池线程以 REQUIRES_NEW 第二连接独立提交；
 *     外层回滚不吞证据（验收①外层资源保留＋实际提交线程）。</li>
 * <li>B CallerRuns 事务内降级：唯一 worker 被闸门占住后，拒绝处理器在调用者线程同步执行，
 *     同线程在持有外层连接时再取第二连接；WARN 告警（验收①＋②失败告警）。
 *     （T-ACCESS-152 后此形态仅属共享池普通操作日志；查询证据不再走此路径。）</li>
 * <li>C 第二连接有界等待与恢复：占满池后调用者线程确定性阻塞，释放可释放闸门后恢复提交
 *     （验收③等待与恢复结果；阻塞判据=记录器观测 getConnection 进入未返回，非 sleep 余量）。</li>
 * <li>D 全饱和超时：异步路径 2000ms（connection-timeout）获取失败，AsyncUncaughtExceptionHandler
 *     ERROR 告警、证据不落库（尽力而为，不宣称必达）、业务事务不受影响（验收②异常隔离）。</li>
 * </ul>
 * <p>
 * T-ACCESS-152 专属池场景（冲突判定证据改走 queryEvidenceExecutor，消除 CallerRuns 形态）：
 * </p>
 * <ul>
 * <li>E 专属池正常路径：证据经 access-query-evidence-* worker 以 REQUIRES_NEW 第二连接独立提交，
 *     外层回滚不吞证据、requestId 落库（与 A 场景同断言形态，验证专属通道交付）。</li>
 * <li>F 专属池饱和（核心回归锁）：唯一专属 worker 被占住后提交，拒绝异常立即同步抛回
 *     （TaskRejectedException）——调用线程毫秒级返回、无第二连接获取、无同步落库、
 *     证据不落库＋ERROR 告警（对照 B 场景 CallerRuns 同线程双连接，验收②最小口径）。</li>
 * <li>G 停机拒绝：executor 关闭后提交同样抛回＋告警（拒绝处理器无静默丢弃分支，
 *     停机丢弃不得静默——提交方需可计失败指标）。</li>
 * </ul>
 * <p>
 * 观测手段：测试侧 BeanPostProcessor 包装 DataSource，记录「线程×连接获取/释放」时序
 * （用户确认 2026-11-04）；证据行断言走 ItInfra 直连（不占 Hikari 池）。池参数特化：
 * hikari max=2 / connection-timeout=2000ms、异步池 1 线程 0 队列。
 * </p>
 * <p>
 * 事务语义前提（javap 实证 mybatis-flex-spring 1.11.8）：{@code FlexTransactionManager}
 * 直接继承 AbstractPlatformTransactionManager，doBegin 只登记 ThreadLocal 事务 xid，
 * 连接由 mapper 语句惰性获取（与 DataSourceUtils 绑定无关）——因此业务标记行必须走
 * {@code OperationLogMapper}（生产同型路径）才能占用外层事务连接；JdbcTemplate 写入
 * 不参与 flex 事务（自动提交独立落库），不得用作事务内业务写探针。
 * </p>
 */
@Tag("testcontainers")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest
@ActiveProfiles("test")
// G 场景（停机拒绝）shutdown 容器管理的专属池 bean，固定顺序放最后；其余场景互相独立
// （RECORDER 每场景重置、闸门均等待退出），顺序仅约束 G 最后执行
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@Testcontainers(disabledWithoutDocker = true)
@Import(AuditSaturationPgIT.RecordingDataSourceConfig.class)
@TestPropertySource(properties = {
    "spring.config.import=optional:classpath:/test-nacos-dummy.yml",
    "spring.cloud.nacos.config.enabled=false",
    "spring.cloud.nacos.config.import-check.enabled=false",
    "spring.cloud.nacos.discovery.enabled=false",
    "accessmesh.sync.scheduler.enabled=false", "access.tenant.gate-repair.enabled=false",
    "mybatis-flex.configuration.map-underscore-to-camel-case=true",
    "logging.level.cn.ac.fage.accessmesh=WARN",
    // 本类特化：连接池 2（外层事务 1 + 第二连接 1 即饱和）；获取超时 2000ms
    // （场景 C 释放闸门窗口余量：阻塞检测 20ms 轮询 + 释放须显著早于超时；场景 D 超时实测约 2s）
    "spring.datasource.hikari.maximum-pool-size=2",
    "spring.datasource.hikari.minimum-idle=1",
    "spring.datasource.hikari.connection-timeout=2000",
    // 本类特化：异步审计池 1 线程 + 0 队列（提交第二个任务即触发拒绝→CallerRuns 降级，饱和可控）
    "spring.task.execution.pool.core-size=1",
    "spring.task.execution.pool.max-size=1",
    "spring.task.execution.pool.queue-capacity=0",
    // 本类特化：证据专属池 1 线程 + 0 队列（占住唯一 worker 即饱和，F/G 场景可控）
    "access.query-evidence.executor.core-size=1",
    "access.query-evidence.executor.max-size=1",
    "access.query-evidence.executor.queue-capacity=0",
})
class AuditSaturationPgIT {

    private static final String PROBE_THREAD = "t151-tx-probe";

    /** 全类共享记录器：BeanPostProcessor 与测试断言的桥（仅本类上下文/本类静态，无跨类污染）。 */
    static final ConnectionRecorder RECORDER = new ConnectionRecorder();

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        ItInfra.register(registry, AuditSaturationPgIT.class);
    }

    @Autowired private AuditDomainService auditDomainService;
    @Autowired private OperationLogMapper operationLogMapper;
    @Autowired private PlatformTransactionManager txManager;
    @Autowired private DataSource dataSource;
    @Autowired @Qualifier("accessAsyncExecutor") private Executor asyncExecutor;
    @Autowired @Qualifier("queryEvidenceExecutor") private Executor queryEvidenceExecutor;

    private TransactionTemplate tx;
    private RecordingAppender appender;

    @BeforeEach
    void setUp() {
        RECORDER.reset();
        tx = new TransactionTemplate(txManager);
        appender = attachAppender();
    }

    @AfterEach
    void tearDown(TestInfo info) {
        // 实测数据面：每场景完整连接事件时序（验证证据文档引用；surefire 捕获 stdout）
        var events = RECORDER.snapshot();
        long base = events.isEmpty() ? 0 : events.getFirst().nanoTime();
        System.out.printf("[T-ACCESS-151] connection events: %s%n", info.getDisplayName());
        for (ConnEvent e : events) {
            System.out.printf("[T-ACCESS-151]   +%6dms %-15s thread=%-16s seq=%-4s acquireMs=%.0f overlap=%s error=%s%n",
                (e.nanoTime() - base) / 1_000_000, e.kind(), e.thread(), e.connectionSeq(),
                e.elapsedNanos() < 0 ? -1 : e.elapsedNanos() / 1e6,
                e.sameThreadOverlap(), e.errorType());
        }
        detachAppender(appender);
    }

    // ===== 场景 A：异步正常路径——独立短事务提交，外层回滚不吞证据 =====

    @Test
    @Timeout(60)
    @Order(1)
    void should_commitEvidenceOnPoolThreadWithSecondConnection_whenOuterTransactionRollsBack() {
        String requestId = "t151-a-" + UUID.randomUUID();
        String evidenceSummary = "T-ACCESS-151 scenario=A evidence " + requestId;
        String markerSummary = "T-ACCESS-151 scenario=A marker " + requestId;

        tx.executeWithoutResult(status -> {
            // 业务写：走外层事务连接（doBegin 已取得连接A）
            insertMarker(markerSummary);
            // 模拟引擎证据提交形态（同一 sink：module=PERMISSION action=CONFLICT_DETECTED，requestId 显式传递）
            auditDomainService.asyncRecordLog(evidence(evidenceSummary, requestId));
            assertThat(awaitSummary(evidenceSummary, 10_000))
                .as("REQUIRES_NEW 独立短事务：外层提交前证据行已可见（验收①实际提交线程独立事务）")
                .isTrue();
            status.setRollbackOnly();
        });

        assertThat(countBySummary(markerSummary)).as("外层回滚：业务标记行不存在").isZero();
        assertThat(countBySummary(evidenceSummary)).as("证据行独立提交，不随外层回滚丢失").isEqualTo(1);
        assertThat(requestIdOf(evidenceSummary)).as("请求关联：request_id 落库为提交时传入值（验收②）").isEqualTo(requestId);

        var events = RECORDER.snapshot();
        var evidenceAcquired = events.stream()
            .filter(e -> e.kind() == ConnEventKind.ACQUIRED && e.thread().startsWith("access-async-"))
            .findFirst().orElseThrow(() -> new IllegalStateException("未观测到异步线程的连接获取事件"));
        assertThat(evidenceAcquired.elapsedNanos())
            .as("异步池空闲时第二连接应立即可得").isLessThan(TimeUnit.SECONDS.toNanos(5));
        assertThat(otherThreadConnectionOpenAt(events, evidenceAcquired))
            .as("证据提交线程取第二连接时，外层事务连接A仍被业务线程持有（验收①外层资源保留）")
            .isTrue();
        assertThat(evidenceAcquired.sameThreadOverlap()).as("异步线程自身只持一条连接").isFalse();
        System.out.printf("[T-ACCESS-151][A] evidence acquire thread=%s, waitMs=%.0f, outerConnThread=%s%n",
            evidenceAcquired.thread(), evidenceAcquired.elapsedNanos() / 1e6, Thread.currentThread().getName());
    }

    // ===== 场景 B：CallerRuns 事务内降级——同线程持有外层连接时再取第二连接 =====

    @Test
    @Timeout(60)
    @Order(2)
    void should_degradeToCallerThreadInsideTransaction_acquiringSecondConnectionWhileHoldingOuter() throws Exception {
        WorkerGate worker = holdAsyncWorker();
        try {
            String requestId = "t151-b-" + UUID.randomUUID();
            String evidenceSummary = "T-ACCESS-151 scenario=B evidence " + requestId;
            String markerSummary = "T-ACCESS-151 scenario=B marker " + requestId;
            String main = Thread.currentThread().getName();

            tx.executeWithoutResult(status -> {
                insertMarker(markerSummary);
                // 唯一 worker 被占住 + 队列 0 → 拒绝处理器在调用者线程（外层事务内）同步执行
                auditDomainService.asyncRecordLog(evidence(evidenceSummary, requestId));
            });

            assertThat(countBySummary(evidenceSummary)).as("CallerRuns 降级：证据在调用者线程同步落库").isEqualTo(1);
            assertThat(countBySummary(markerSummary)).as("降级提交不影响外层事务提交").isEqualTo(1);

            var events = RECORDER.snapshot();
            var degraded = events.stream()
                .filter(e -> e.kind() == ConnEventKind.ACQUIRED && e.thread().equals(main)
                    && Boolean.TRUE.equals(e.sameThreadOverlap()))
                .findFirst().orElseThrow(() -> new IllegalStateException("未观测到调用者线程的重叠连接获取事件"));
            System.out.printf("[T-ACCESS-151][B] degraded acquire on thread=%s, acquireWaitMs=%.0f (第二连接获取等待；同线程双连接持有至内层提交)%n",
                degraded.thread(), degraded.elapsedNanos() / 1e6);
            assertThat(awaitLogEvent(org.apache.logging.log4j.Level.WARN, "降级为同步执行", 10_000))
                .as("降级告警：AsyncConfig 拒绝处理器输出 WARN（验收②失败告警）").isTrue();
        } finally {
            worker.releaseAndAwait();
        }
    }

    // ===== 场景 C：第二连接有界等待与恢复（可释放闸门，确定性阻塞判据） =====

    @Test
    @Timeout(60)
    @Order(3)
    void should_recoverSecondConnectionAfterBoundedWait_whenPoolExhaustedThenReleased() throws Exception {
        WorkerGate worker = holdAsyncWorker();
        ExecutorService probe = Executors.newSingleThreadExecutor(r -> new Thread(r, PROBE_THREAD));
        Connection pinned = null;
        try {
            // 预占剩余容量：池=2（外层事务连接A + 本连接即饱和）；本连接为「可释放闸门」
            pinned = dataSource.getConnection();
            String requestId = "t151-c-" + UUID.randomUUID();
            String evidenceSummary = "T-ACCESS-151 scenario=C evidence " + requestId;
            String markerSummary = "T-ACCESS-151 scenario=C marker " + requestId;

            Future<?> done = probe.submit(() -> tx.executeWithoutResult(status -> {
                insertMarker(markerSummary);
                // CallerRuns 降级在探测线程执行：REQUIRES_NEW 需第二连接 → 池饱和 → 阻塞等待
                auditDomainService.asyncRecordLog(evidence(evidenceSummary, requestId));
            }));

            assertThat(awaitSecondAcquireBlocked(PROBE_THREAD, 10_000))
                .as("池饱和：外层连接已持有时第二次获取已进入且未返回（区分首次借连接的确定性判据，非 sleep 余量）")
                .isTrue();
            pinned.close();
            pinned = null;
            done.get(10, TimeUnit.SECONDS);

            assertThat(countBySummary(evidenceSummary)).as("释放后恢复：证据行落库").isEqualTo(1);
            assertThat(countBySummary(markerSummary)).as("外层事务不受等待影响，正常提交").isEqualTo(1);

            var events = RECORDER.snapshot();
            var recovered = events.stream()
                .filter(e -> e.kind() == ConnEventKind.ACQUIRED && e.thread().equals(PROBE_THREAD)
                    && Boolean.TRUE.equals(e.sameThreadOverlap()))
                .findFirst().orElseThrow(() -> new IllegalStateException("未观测到探测线程恢复后的第二连接获取事件"));
            System.out.printf("[T-ACCESS-151][C] bounded wait then recovered: acquireWaitMs=%.0f（阻塞主要在释放前，释放后即时获得）%n",
                recovered.elapsedNanos() / 1e6);
            assertThat(recovered.elapsedNanos()).as("获取等待有界（上界 10s 兜底）")
                .isLessThan(TimeUnit.SECONDS.toNanos(10));
        } finally {
            if (pinned != null) {
                try { pinned.close(); } catch (SQLException ignored) { /* 闸门兜底释放 */ }
            }
            worker.releaseAndAwait();
            shutdownAndAwait(probe);
        }
    }

    // ===== 场景 D：全饱和超时——异步路径有界失败、告警、异常隔离（区分可达风险与实测故障） =====

    @Test
    @Timeout(60)
    @Order(4)
    void should_failEvidenceBoundedAndIsolateBusiness_whenConnectionStarvedUntilTimeout() throws Exception {
        ExecutorService probe = Executors.newSingleThreadExecutor(r -> new Thread(r, PROBE_THREAD));
        var txHold = new CountDownLatch(1);
        Connection pinned = null;
        try {
            pinned = dataSource.getConnection();
            String requestId = "t151-d-" + UUID.randomUUID();
            String evidenceSummary = "T-ACCESS-151 scenario=D evidence " + requestId;
            String markerSummary = "T-ACCESS-151 scenario=D marker " + requestId;

            Future<?> done = probe.submit(() -> tx.executeWithoutResult(status -> {
                insertMarker(markerSummary);
                // worker 空闲：异步提交立即返回；外层事务保持连接A占用直至主线程观测到超时
                auditDomainService.asyncRecordLog(evidence(evidenceSummary, requestId));
                try {
                    txHold.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));

            assertThat(awaitAcquireFailed("access-async-", 10_000))
                .as("池饱和 2000ms（connection-timeout）：异步线程第二连接获取超时失败").isTrue();
            assertThat(awaitLogEvent(org.apache.logging.log4j.Level.ERROR, "asyncRecordLog", 10_000))
                .as("AsyncUncaughtExceptionHandler 输出 ERROR 告警（验收②失败告警）").isTrue();

            txHold.countDown();
            done.get(10, TimeUnit.SECONDS);

            assertThat(countBySummary(evidenceSummary))
                .as("尽力而为证据：超时后不落库（不宣称持久必达）").isZero();
            assertThat(countBySummary(markerSummary))
                .as("异常隔离：业务事务不受证据提交失败影响，正常提交（验收②）").isEqualTo(1);

            var failed = RECORDER.snapshot().stream()
                .filter(e -> e.kind() == ConnEventKind.ACQUIRE_FAILED && e.thread().startsWith("access-async-"))
                .findFirst().orElseThrow();
            System.out.printf("[T-ACCESS-151][D] async acquire failed on thread=%s after waitMs=%.0f, error=%s%n",
                failed.thread(), failed.elapsedNanos() / 1e6, failed.errorType());
            assertThat(failed.elapsedNanos())
                .as("失败时延有界（connection-timeout=2000ms 量级，上界兜底）")
                .isLessThan(TimeUnit.SECONDS.toNanos(5));
        } finally {
            if (pinned != null) {
                try { pinned.close(); } catch (SQLException ignored) { /* 闸门兜底释放 */ }
            }
            shutdownAndAwait(probe);
        }
    }

    // ===== 场景 E（T-ACCESS-152）：专属池正常路径——worker 独立事务提交，外层回滚不吞证据 =====

    @Test
    @Timeout(60)
    @Order(5)
    void should_commitEvidenceOnDedicatedPoolThread_withIndependentTransaction_whenOuterRollsBack() {
        String requestId = "t152-e-" + UUID.randomUUID();
        String evidenceSummary = "T-ACCESS-152 scenario=E evidence " + requestId;
        String markerSummary = "T-ACCESS-152 scenario=E marker " + requestId;

        tx.executeWithoutResult(status -> {
            insertMarker(markerSummary);
            // 冲突判定证据真实入口（专属池；module=PERMISSION、action=CONFLICT_DETECTED 与引擎同构）
            auditDomainService.asyncRecordQueryEvidence(evidence(evidenceSummary, requestId));
            assertThat(awaitSummary(evidenceSummary, 10_000))
                .as("专属池 REQUIRES_NEW 独立短事务：外层提交前证据行已可见").isTrue();
            status.setRollbackOnly();
        });

        assertThat(countBySummary(markerSummary)).as("外层回滚：业务标记行不存在").isZero();
        assertThat(countBySummary(evidenceSummary)).as("证据行独立提交，不随外层回滚丢失").isEqualTo(1);
        assertThat(requestIdOf(evidenceSummary)).as("请求关联：request_id 落库为提交时传入值").isEqualTo(requestId);

        var events = RECORDER.snapshot();
        var evidenceAcquired = events.stream()
            .filter(e -> e.kind() == ConnEventKind.ACQUIRED && e.thread().startsWith("access-query-evidence-"))
            .findFirst().orElseThrow(() -> new IllegalStateException("未观测到专属池 worker 的连接获取事件"));
        assertThat(evidenceAcquired.elapsedNanos())
            .as("专属池空闲时第二连接应立即可得").isLessThan(TimeUnit.SECONDS.toNanos(5));
        assertThat(otherThreadConnectionOpenAt(events, evidenceAcquired))
            .as("专属池 worker 取第二连接时，外层事务连接A仍被业务线程持有").isTrue();
        assertThat(evidenceAcquired.sameThreadOverlap()).as("专属池 worker 自身只持一条连接").isFalse();
        System.out.printf("[T-ACCESS-152][E] dedicated-pool evidence acquire thread=%s, waitMs=%.0f%n",
            evidenceAcquired.thread(), evidenceAcquired.elapsedNanos() / 1e6);
    }

    // ===== 场景 F（T-ACCESS-152 核心回归锁）：专属池饱和——拒绝立即抛回，鉴权线程不同步落库 =====

    @Test
    @Timeout(60)
    @Order(6)
    void should_rejectImmediatelyWithoutCallerThreadSinking_whenDedicatedPoolSaturated() throws Exception {
        WorkerGate worker = holdQueryEvidenceWorker();
        try {
            String requestId = "t152-f-" + UUID.randomUUID();
            String evidenceSummary = "T-ACCESS-152 scenario=F evidence " + requestId;
            String markerSummary = "T-ACCESS-152 scenario=F marker " + requestId;
            String main = Thread.currentThread().getName();

            // 唯一专属 worker 被占住 + 队列 0 → 拒绝异常同步抛回（无 CallerRuns）。
            // 直调 service 验证池行为：真实调用方 QueryAuditCollector 在 catch 承接（单测轨已锁），
            // 此处异常自然导致事务回滚（marker 不落库），与引擎路径「catch 后业务照常」互补。
            long startNanos = System.nanoTime();
            assertThatCode(() -> tx.executeWithoutResult(status -> {
                insertMarker(markerSummary);
                auditDomainService.asyncRecordQueryEvidence(evidence(evidenceSummary, requestId));
            })).isInstanceOf(org.springframework.core.task.TaskRejectedException.class)
                // 顶层消息是 @Async 切面包装（ExecutorService ... did not accept task），
                // 根因才携带本仓拒绝处理器的语义——锁根因防「拒绝来自别处」的假绿
                .hasRootCauseMessage("query evidence executor rejected: pool full or shutdown");
            long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000;

            System.out.printf("[T-ACCESS-152][F] rejection elapsedMs=%d（对照 151-B CallerRuns 需同线程取第二连接同步落库）%n", elapsedMs);
            assertThat(elapsedMs).as("拒绝立即返回，鉴权线程不被同步落库阻塞（最小口径验收）").isLessThan(1_000);
            assertThat(countBySummary(evidenceSummary)).as("放弃本次提交：证据不落库（尽力而为）").isZero();
            assertThat(countBySummary(markerSummary)).as("直调路径事务回滚：业务标记行不存在").isZero();
            long callerAcquires = RECORDER.snapshot().stream()
                .filter(e -> e.thread().equals(main) && e.kind() == ConnEventKind.ACQUIRED).count();
            assertThat(callerAcquires)
                .as("调用线程仅有外层事务连接一次获取，无第二连接（对照 151-B 同线程双连接）").isEqualTo(1);
            assertThat(awaitLogEvent(org.apache.logging.log4j.Level.ERROR, "证据提交线程池已满", 10_000))
                .as("拒绝告警：QueryEvidenceExecutorConfig 拒绝处理器输出 ERROR").isTrue();
        } finally {
            worker.releaseAndAwait();
        }
    }

    // ===== 场景 G（T-ACCESS-152）：停机阶段提交同样拒绝并告警（无静默丢弃分支） =====

    @Test
    @Timeout(60)
    @Order(7)
    void should_rejectAndAlarmOnShutdown_whenDedicatedPoolClosed() {
        // 类内最后一个场景（@Order）：shutdown 容器管理的专属池 bean 后 DirtiesContext 兜底销毁
        ((org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor) queryEvidenceExecutor).shutdown();
        String requestId = "t152-g-" + UUID.randomUUID();
        String evidenceSummary = "T-ACCESS-152 scenario=G evidence " + requestId;

        assertThatCode(() -> auditDomainService.asyncRecordQueryEvidence(evidence(evidenceSummary, requestId)))
            .isInstanceOf(org.springframework.core.task.TaskRejectedException.class)
            .hasRootCauseMessage("query evidence executor rejected: pool full or shutdown");
        assertThat(countBySummary(evidenceSummary)).as("停机放弃：证据不落库（尽力而为）").isZero();
        assertThat(awaitLogEvent(org.apache.logging.log4j.Level.ERROR, "证据提交线程池已满或已关闭", 10_000))
            .as("停机拒绝同样告警（无静默丢弃分支，提交方可计失败指标）").isTrue();
    }

    // ===== 夹具与记录器 =====

    /** 有界轮询等 AsyncConfig 日志事件（失败告警经异常上抛/处理器输出，与事件记录存在毫秒级先后）。 */
    private boolean awaitLogEvent(org.apache.logging.log4j.Level level, String contains, long timeoutMillis) {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (appender.events().stream().anyMatch(e -> e.getLevel() == level
                && e.getMessage().getFormattedMessage().contains(contains))) {
                return true;
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return appender.events().stream().anyMatch(e -> e.getLevel() == level
            && e.getMessage().getFormattedMessage().contains(contains));
    }

    /**
     * 占住唯一异步 worker 的可释放闸门：started 信号后阻塞至 release；
     * {@code releaseAndAwait()} 放行并有界等待闸门任务真正退出（外评 P2：countDown 不等待
     * 被唤醒线程完成，场景间共享执行器时未退出的 worker 会串扰下一场景）。
     */
    private record WorkerGate(CountDownLatch release, CountDownLatch finished) {
        void releaseAndAwait() throws InterruptedException {
            release.countDown();
            assertThat(finished.await(10, TimeUnit.SECONDS)).as("worker 闸门任务已退出").isTrue();
        }
    }

    private WorkerGate holdAsyncWorker() throws InterruptedException {
        return holdWorkerOn(asyncExecutor, "唯一 worker 已被闸门占住");
    }

    /** T-ACCESS-152：占住唯一专属池 worker 的可释放闸门（与 holdAsyncWorker 同形态）。 */
    private WorkerGate holdQueryEvidenceWorker() throws InterruptedException {
        return holdWorkerOn(queryEvidenceExecutor, "唯一专属 worker 已被闸门占住");
    }

    private WorkerGate holdWorkerOn(Executor executor, String startedDescription) throws InterruptedException {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        executor.execute(() -> {
            started.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                finished.countDown();
            }
        });
        assertThat(started.await(10, TimeUnit.SECONDS)).as(startedDescription).isTrue();
        return new WorkerGate(release, finished);
    }

    /** 有界等待探针执行器终止（外评 P2：shutdownNow 不等待任务终止，未退出线程会在记录器重置后追加旧事件）。 */
    private static void shutdownAndAwait(ExecutorService probe) throws InterruptedException {
        probe.shutdownNow();
        assertThat(probe.awaitTermination(10, TimeUnit.SECONDS)).as("探针执行器已终止").isTrue();
    }

    /** 模拟引擎证据提交形态（与 QueryAuditCollector.submit 同构：module=PERMISSION、action=CONFLICT_DETECTED）。 */
    private static AuditDomainService.OperationLogEntry evidence(String summary, String requestId) {
        return new AuditDomainService.OperationLogEntry(1L, "PERMISSION", "CONFLICT_DETECTED",
            "permission_conflict_rule", null, summary, null, null, null, requestId, null, null, null);
    }

    /**
     * 外层事务业务写：经 {@code OperationLogMapper}（生产同型路径，flex 事务内 mapper 语句
     * 才占用/持有事务连接；回滚即消失，无残留清理负担）。
     */
    private void insertMarker(String summary) {
        OperationLog marker = new OperationLog();
        marker.setTenantId(1L);
        marker.setModule("ADMIN");
        marker.setAction("T151-BUSINESS");
        marker.setSummary(summary);
        marker.setRequestId("t151-marker");
        marker.setCreatedAt(java.time.LocalDateTime.now());
        operationLogMapper.insert(marker);
    }

    /** ItInfra 直连计数（不占 Hikari 池，不受被测饱和影响）。 */
    private int countBySummary(String summary) {
        try (Connection c = directConnection();
             var ps = c.prepareStatement("SELECT count(*) FROM operation_log WHERE summary = ?")) {
            ps.setString(1, summary);
            try (var rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("direct count failed: " + summary, e);
        }
    }

    private String requestIdOf(String summary) {
        try (Connection c = directConnection();
             var ps = c.prepareStatement("SELECT request_id FROM operation_log WHERE summary = ?")) {
            ps.setString(1, summary);
            try (var rs = ps.executeQuery()) {
                rs.next();
                return rs.getString(1);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("direct select failed: " + summary, e);
        }
    }

    private static Connection directConnection() throws SQLException {
        return DriverManager.getConnection(ItInfra.jdbcUrl(AuditSaturationPgIT.class), ItInfra.username(), ItInfra.password());
    }

    /** 有界轮询等摘要行可见（50ms 间隔，deadline 兜底；非裸 sleep 时序）。 */
    private boolean awaitSummary(String summary, long timeoutMillis) {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (countBySummary(summary) > 0) return true;
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return countBySummary(summary) > 0;
    }

    /**
     * 确定性阻塞判据（外评 P2 加严）：目标线程已有 ≥1 个未释放的 ACQUIRED（外层事务连接），
     * 且最后一条事件是仍挂起的 ACQUIRE_START——区分外层首次借连接（无未释放 ACQUIRED 时）
     * 与审计第二次获取，避免首次获取的瞬时窗口被判为阻塞造成假绿。
     */
    private boolean awaitSecondAcquireBlocked(String thread, long timeoutMillis) {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (secondAcquireBlocked(RECORDER.snapshot(), thread)) return true;
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return secondAcquireBlocked(RECORDER.snapshot(), thread);
    }

    private static boolean secondAcquireBlocked(List<ConnEvent> events, String thread) {
        boolean lastIsPendingStart = false;
        int openAcquired = 0;
        for (ConnEvent e : events) {
            if (!e.thread().equals(thread)) continue;
            lastIsPendingStart = e.kind() == ConnEventKind.ACQUIRE_START;
            if (e.kind() == ConnEventKind.ACQUIRED) openAcquired++;
            else if (e.kind() == ConnEventKind.RELEASED) openAcquired--;
        }
        return lastIsPendingStart && openAcquired >= 1;
    }

    /** 有界轮询等目标线程前缀出现 ACQUIRE_FAILED（获取超时）。 */
    private boolean awaitAcquireFailed(String threadPrefix, long timeoutMillis) {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (RECORDER.snapshot().stream().anyMatch(
                e -> e.kind() == ConnEventKind.ACQUIRE_FAILED && e.thread().startsWith(threadPrefix))) {
                return true;
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return RECORDER.snapshot().stream().anyMatch(
            e -> e.kind() == ConnEventKind.ACQUIRE_FAILED && e.thread().startsWith(threadPrefix));
    }

    /** 给定获取事件时点，其他线程是否仍有未释放连接（验收①跨线程重叠判据）。 */
    private static boolean otherThreadConnectionOpenAt(List<ConnEvent> events, ConnEvent at) {
        int idx = events.indexOf(at);
        for (int i = 0; i < idx; i++) {
            ConnEvent e = events.get(i);
            if (e.kind() != ConnEventKind.ACQUIRED || e.thread().equals(at.thread())) continue;
            boolean released = false;
            for (int j = i + 1; j < idx; j++) {
                ConnEvent r = events.get(j);
                if (r.kind() == ConnEventKind.RELEASED && at.connectionSeq() != null
                    && r.connectionSeq() != null && r.connectionSeq().equals(e.connectionSeq())) {
                    released = true;
                }
            }
            if (!released) return true;
        }
        return false;
    }

    /** 告警观测挂载的 logger 面：共享池降级（AsyncConfig）＋专属池拒绝（QueryEvidenceExecutorConfig，T-ACCESS-152）。 */
    private static final org.apache.logging.log4j.Logger[] RECORDED_LOGGERS = {
        org.apache.logging.log4j.LogManager.getLogger(AsyncConfig.class),
        org.apache.logging.log4j.LogManager.getLogger(
            cn.ac.fage.accessmesh.access.infrastructure.config.QueryEvidenceExecutorConfig.class)
    };

    private static RecordingAppender attachAppender() {
        var appender = new RecordingAppender();
        appender.start();
        for (var l : RECORDED_LOGGERS) {
            var logger = (org.apache.logging.log4j.core.Logger) l;
            logger.addAppender(appender);
            logger.setLevel(org.apache.logging.log4j.Level.WARN);
        }
        return appender;
    }

    private static void detachAppender(RecordingAppender appender) {
        for (var l : RECORDED_LOGGERS) {
            var logger = (org.apache.logging.log4j.core.Logger) l;
            logger.removeAppender(appender);
            logger.setLevel(null);
        }
        appender.stop();
    }

    /** 轻量事件收集 appender（log4j-core test 工件不在 classpath，自持最小实现；QueryAuditAndTraceTest 同款）。
     * 事件由异步 worker 线程追加、断言线程并发读取，必须用并发安全容器（外评 P2）。 */
    static final class RecordingAppender extends org.apache.logging.log4j.core.appender.AbstractAppender {
        private final List<org.apache.logging.log4j.core.LogEvent> events =
            new java.util.concurrent.CopyOnWriteArrayList<>();

        RecordingAppender() {
            super("t151-async-recorder", null, null, true, org.apache.logging.log4j.core.config.Property.EMPTY_ARRAY);
        }

        @Override
        public void append(org.apache.logging.log4j.core.LogEvent event) {
            events.add(event.toImmutable());
        }

        List<org.apache.logging.log4j.core.LogEvent> events() {
            return events;
        }
    }

    enum ConnEventKind { ACQUIRE_START, ACQUIRED, ACQUIRE_FAILED, RELEASED }

    /** 连接事件：线程、类型、时刻；ACQUIRED 带「获取耗时 + 获取时本线程是否已持连接（同线程重叠）」。 */
    record ConnEvent(String thread, ConnEventKind kind, long nanoTime, long elapsedNanos,
                     Integer connectionSeq, Boolean sameThreadOverlap, String errorType) {}

    /** 线程×连接时序记录器（synchronized 单锁保序；snapshot 返回一致切片供测试侧重放）。 */
    static final class ConnectionRecorder {
        private final List<ConnEvent> events = new ArrayList<>();
        private final AtomicInteger seq = new AtomicInteger();

    synchronized void acquireStart(String thread) {
        events.add(new ConnEvent(thread, ConnEventKind.ACQUIRE_START, System.nanoTime(), -1, null, null, null));
    }

        synchronized int acquired(String thread, long elapsedNanos) {
            int id = seq.incrementAndGet();
            boolean overlap = openCountOn(thread) > 0;
            events.add(new ConnEvent(thread, ConnEventKind.ACQUIRED, System.nanoTime(), elapsedNanos, id, overlap, null));
            return id;
        }

        synchronized void acquireFailed(String thread, long elapsedNanos, Throwable error) {
            events.add(new ConnEvent(thread, ConnEventKind.ACQUIRE_FAILED, System.nanoTime(), elapsedNanos,
                null, null, error.getClass().getSimpleName()));
        }

        synchronized void released(int connectionSeq, String thread) {
            events.add(new ConnEvent(thread, ConnEventKind.RELEASED, System.nanoTime(), -1, connectionSeq, null, null));
        }

        synchronized List<ConnEvent> snapshot() {
            return List.copyOf(events);
        }

        synchronized void reset() {
            events.clear();
        }

        private int openCountOn(String thread) {
            int open = 0;
            for (ConnEvent e : events) {
                if (!e.thread().equals(thread)) continue;
                if (e.kind() == ConnEventKind.ACQUIRED) open++;
                else if (e.kind() == ConnEventKind.RELEASED) open--;
            }
            return open;
        }
    }

    /** 包装 DataSource：记录 getConnection 时序，close 经 Connection 动态代理记录释放。 */
    static final class RecordingDataSource implements DataSource {
        private final DataSource delegate;

        RecordingDataSource(DataSource delegate) {
            this.delegate = delegate;
        }

        @Override
        public Connection getConnection() throws SQLException {
            String thread = Thread.currentThread().getName();
            long start = System.nanoTime();
            RECORDER.acquireStart(thread);
            try {
                Connection raw = delegate.getConnection();
                int seq = RECORDER.acquired(thread, System.nanoTime() - start);
                return (Connection) Proxy.newProxyInstance(RecordingDataSource.class.getClassLoader(),
                    new Class<?>[]{Connection.class},
                    (proxy, method, args) -> {
                        if ("close".equals(method.getName()) && (args == null || args.length == 0)) {
                            RECORDER.released(seq, Thread.currentThread().getName());
                        }
                        try {
                            return method.invoke(raw, args);
                        } catch (InvocationTargetException e) {
                            throw e.getCause();
                        }
                    });
            } catch (SQLException | RuntimeException e) {
                RECORDER.acquireFailed(thread, System.nanoTime() - start, e);
                throw e;
            }
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            return delegate.getConnection(username, password);
        }

        @Override
        public <T> T unwrap(Class<T> iface) throws SQLException {
            if (iface.isInstance(this)) return iface.cast(this);
            return delegate.unwrap(iface);
        }

        @Override
        public boolean isWrapperFor(Class<?> iface) throws SQLException {
            return iface.isInstance(this) || delegate.isWrapperFor(iface);
        }

        @Override
        public java.io.PrintWriter getLogWriter() throws SQLException { return delegate.getLogWriter(); }

        @Override
        public void setLogWriter(java.io.PrintWriter out) throws SQLException { delegate.setLogWriter(out); }

        @Override
        public void setLoginTimeout(int seconds) throws SQLException { delegate.setLoginTimeout(seconds); }

        @Override
        public int getLoginTimeout() throws SQLException { return delegate.getLoginTimeout(); }

        @Override
        public java.util.logging.Logger getParentLogger() throws java.sql.SQLFeatureNotSupportedException {
            return delegate.getParentLogger();
        }
    }

    /** 仅包装主 DataSource bean（AutoConfiguration 产 HikariDataSource；BPP 先于依赖方注入生效）。 */
    @TestConfiguration(proxyBeanMethods = false)
    static class RecordingDataSourceConfig {
        @Bean
        static BeanPostProcessor recordingDataSourcePostProcessor() {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName) {
                    if ("dataSource".equals(beanName) && bean instanceof DataSource ds
                        && !(bean instanceof RecordingDataSource)) {
                        return new RecordingDataSource(ds);
                    }
                    return bean;
                }
            };
        }
    }
}
