package cn.ac.fage.accessmesh.access.engine.kernel;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.LocalDateTime;

/**
 * 共享内核组件⑥：执行观测——单一时钟、耗时与规模观测、冲突证据与指标输出。
 * <p>
 * 时钟：一次执行只有一个评估时刻（{@link #now()}），全部判定与条件评估共用。
 * 耗时与规模：每次执行结束时输出一行结构化摘要（成功与失败各一行；任一观测线被跨越时
 * 同次只输出一条 WARN 并列出触发项）。证据：根级在执行结束时一次受控输出互斥证据日志。
 * 打点、计数或日志失败都不改变查询结果，也不覆盖主异常。
 * </p>
 */
public final class ExecutionObserver {
    private static final Logger log = LoggerFactory.getLogger(ExecutionObserver.class);

    private final Clock clock;
    private final QueryEngineMetrics metrics;
    private final QueryAuditCollector evidence;

    public ExecutionObserver(Clock clock, QueryEngineMetrics metrics, QueryAuditCollector evidence) {
        this.clock = clock;
        this.metrics = GuardedQueryEngineMetrics.guard(metrics);
        this.evidence = evidence;
    }

    /** 固定评估时刻的服务端时钟（进程本地时钟语义，UTC 由环境强制）。 */
    public LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    /** 阶段终态打点：维度全部为固定枚举，无任何目标标识进入标签。 */
    public void stage(QueryEngineMetrics.SelectionKind selection, Stage stage,
                      QueryEngineMetrics.StageOutcome outcome) {
        metrics.itemStage(selection, stage, outcome);
    }

    /** 执行收尾：先输出证据，再输出观测摘要与终态指标；在运行态释放之前调用。 */
    void completed(RunContext run, long startedNanos) {
        QueryEngineMetrics.ExecutionOutcome outcome = executionOutcome(run);
        try {
            evidence.submitConfirmedEvidenceOnce(run);
        } catch (RuntimeException evidenceFailure) {
            // 不得跳过终态上报与运行态释放
            log.error("Query evidence output failed: executionId={}", run.executionId(), evidenceFailure);
        }
        logExecutionSummary(run, outcome);
        metrics.executionCompleted(outcome, System.nanoTime() - startedNanos);
    }

    /**
     * 执行观测摘要（T-PERM-115，口径见服务架构·查询观测边界）：成功与失败各一条结构化单行；
     * 任一观测线跨越时同次仅一条 WARN（含触发项清单）替代 DEBUG。整块防御吞掉，不放大为查询故障。
     */
    private static void logExecutionSummary(RunContext run, QueryEngineMetrics.ExecutionOutcome outcome) {
        try {
            EngineLimits.Budget.Summary summary = run.budget().summary();
            String line = "executionId={} tenantId={} items={} selections={} grantRows={} closureEntries={}"
                + " candidatePairs={} outputEntries={} evidence={} elapsedMillis={} outcome={}";
            if (summary.triggered().isEmpty()) {
                log.debug("query execution summary: " + line, run.executionId(), run.tenantId(),
                    summary.items(), summary.selections(), summary.grants(), summary.closures(),
                    summary.candidates(), summary.outputs(), summary.evidence(), summary.elapsedMillis(), outcome);
            } else {
                log.warn("query execution exceeded observation thresholds: " + line + " triggered={}",
                    run.executionId(), run.tenantId(), summary.items(), summary.selections(),
                    summary.grants(), summary.closures(),
                    summary.candidates(), summary.outputs(),
                    summary.evidence(), summary.elapsedMillis(), outcome, summary.triggered());
            }
        } catch (RuntimeException loggingFailure) {
            log.warn("query execution summary logging failed", loggingFailure);
        }
    }

    /** 执行终态：保留边界（上下文/准入快照）超限单列为容量信号，其余失败为技术故障。 */
    private static QueryEngineMetrics.ExecutionOutcome executionOutcome(RunContext run) {
        if (!run.executionFailed()) {
            return QueryEngineMetrics.ExecutionOutcome.SUCCESS;
        }
        return run.executionFailure() instanceof QueryBudgetExceededException
            ? QueryEngineMetrics.ExecutionOutcome.BUDGET_EXCEEDED
            : QueryEngineMetrics.ExecutionOutcome.TECHNICAL_FAILURE;
    }
}
