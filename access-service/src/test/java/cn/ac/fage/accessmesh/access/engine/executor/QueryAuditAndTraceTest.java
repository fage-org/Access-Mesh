package cn.ac.fage.accessmesh.access.engine.executor;

import cn.ac.fage.accessmesh.access.engine.core.BatchPermMutexEvaluator;
import cn.ac.fage.accessmesh.access.engine.kernel.ByEntityId;
import cn.ac.fage.accessmesh.access.engine.kernel.CallerContext;
import cn.ac.fage.accessmesh.access.engine.kernel.DenyReason;
import cn.ac.fage.accessmesh.access.engine.kernel.EngineLimits;
import cn.ac.fage.accessmesh.access.engine.kernel.EngineTestHarness;
import cn.ac.fage.accessmesh.access.engine.kernel.ExecutionObserver;
import cn.ac.fage.accessmesh.access.engine.kernel.GrantFact;
import cn.ac.fage.accessmesh.access.engine.kernel.ParentRequirement;
import cn.ac.fage.accessmesh.access.engine.kernel.PresentationExpansion;
import cn.ac.fage.accessmesh.access.engine.kernel.QueryAuditCollector;
import cn.ac.fage.accessmesh.access.engine.kernel.QueryBudgetExceededException;
import cn.ac.fage.accessmesh.access.engine.kernel.QueryEngineMetrics;
import cn.ac.fage.accessmesh.access.engine.kernel.QueryEngineMetrics.ExecutionOutcome;
import cn.ac.fage.accessmesh.access.engine.kernel.QueryEngineMetrics.SelectionKind;
import cn.ac.fage.accessmesh.access.engine.kernel.QueryEngineMetrics.StageOutcome;
import cn.ac.fage.accessmesh.access.engine.kernel.QueryExecutionException;
import cn.ac.fage.accessmesh.access.engine.kernel.Roles;
import cn.ac.fage.accessmesh.access.engine.kernel.RunContext;
import cn.ac.fage.accessmesh.access.engine.kernel.Stage;
import cn.ac.fage.accessmesh.access.engine.kernel.Subject;
import cn.ac.fage.accessmesh.access.engine.kernel.TargetClause;
import cn.ac.fage.accessmesh.access.engine.kernel.TypeOperation;
import cn.ac.fage.accessmesh.access.engine.kernel.User;
import cn.ac.fage.accessmesh.access.engine.vo.RolePermEntry;
import cn.ac.fage.accessmesh.access.rule.entity.PermissionConflictRule;
import cn.ac.fage.accessmesh.access.rule.service.domain.impl.PermissionConflictDomainServiceImpl;
import cn.ac.fage.accessmesh.access.support.FailingAppender;
import cn.ac.fage.accessmesh.access.support.LogCapture;
import org.apache.logging.log4j.Level;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 根级受控冲突证据输出、技术故障边界与执行摘要（T-PERM-088，A01~A05/X01/X02；T-ACCESS-164 后证据
 * 不落库，改为 {@code CONFLICT_DETECTED} WARN 日志，本类以 logger appender 捕获）。
 * <p>
 * 真实内核与判定执行器 + 读取/条件/互斥部件（域服务真实现），只有存储边界被替换：引擎直用
 * computeRoleMutex 纯计算——所有 CONFLICT_DETECTED 行均来自内核根级受控输出（A03 不重复输出的判定基础）。
 * </p>
 */
class QueryAuditAndTraceTest {

    private static final TypeOperation REPORT_VIEW = new TypeOperation("REPORT", "VIEW");

    private final RecordingMetrics metrics = new RecordingMetrics();
    private EngineTestHarness harness = new EngineTestHarness(EngineLimits.unlimited(), EngineTestHarness.FIXED_CLOCK, metrics);

    @AfterEach
    void close() {
        harness.close();
    }

    /** 换用另一组限额/指标实现（同一批 mock 部件之外的回归锁用）；旧夹具的证据捕获器随替换释放。 */
    private void replace(EngineLimits limits, QueryEngineMetrics metricsImpl) {
        harness.close();
        harness = new EngineTestHarness(limits, EngineTestHarness.FIXED_CLOCK, metricsImpl);
    }

    private static DecisionTarget self(String key, long entityId) {
        return DecisionTarget.target(key, REPORT_VIEW, new ByEntityId(entityId), false);
    }

    private static DecisionTarget explain(String key, long entityId) {
        return new DecisionTarget(key, List.of(new TargetClause(REPORT_VIEW, new ByEntityId(entityId))), false, null, true);
    }

    private DecisionBatchResult check(Subject subject, DecisionTarget... targets) {
        return harness.decisions().check(new DecisionRequest(1L, subject, CallerContext.of("127.0.0.1"), List.of(targets)));
    }

    private DecisionBatchResult check(DecisionTarget... targets) {
        return check(new Roles(Set.of(10L)), targets);
    }

    static PermissionConflictRule permRule(long ruleId, long firstOp, long secondOp) {
        PermissionConflictRule rule = new PermissionConflictRule();
        rule.setId(ruleId); rule.setFirstOperationPermissionId(firstOp); rule.setSecondOperationPermissionId(secondOp);
        return rule;
    }

    void permMutexRules(PermissionConflictRule... perms) {
        when(harness.rules.selectByConflictType(1L, "PERM_MUTEX")).thenReturn(List.of(perms));
    }

    static PermissionConflictRule roleRule(long ruleId, long firstRole, long secondRole) {
        PermissionConflictRule rule = new PermissionConflictRule();
        rule.setId(ruleId); rule.setFirstAbstractRoleId(firstRole); rule.setSecondAbstractRoleId(secondRole);
        return rule;
    }

    void roleMutexRules(PermissionConflictRule... roleRules) {
        when(harness.rules.selectByConflictType(1L, "ROLE_MUTEX")).thenReturn(List.of(roleRules));
    }

    /** 一次执行与其输出的 CONFLICT_DETECTED 日志行（证据不落库，T-ACCESS-164）。 */
    private record Evidence(DecisionBatchResult result, List<String> lines) { }

    private Evidence executeWithEvidence(Supplier<DecisionBatchResult> execution) {
        try (var logs = LogCapture.warn(QueryAuditCollector.class)) {
            return new Evidence(execution.get(), logs.linesStartingWith("CONFLICT_DETECTED"));
        }
    }

    /** 记录式指标 fake：维度值全部来自固定枚举（低基数结构性锁定的消费面）。 */
    static final class RecordingMetrics implements QueryEngineMetrics {
        final List<String> events = new ArrayList<>();
        final List<Long> executionNanos = new ArrayList<>();
        @Override public void itemStage(SelectionKind selection, Stage stage, StageOutcome outcome) {
            events.add("stage:" + selection + ":" + stage + ":" + outcome);
        }
        @Override public void executionCompleted(ExecutionOutcome outcome, long durationNanos) {
            events.add("execution:" + outcome);
            executionNanos.add(durationNanos);
        }
    }

    // ===== A01：未触发规则不进证据 =====

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void should_logJudgementSubjectInEvidenceLine(boolean userSubject) {
        permMutexRules(permRule(90L, 11L, 12L));
        harness.instanceRows.add(harness.grant(101, 1, 100L, "VIEW"));
        harness.instanceRows.add(harness.grant(102, 1, 100L, "UPDATE"));
        if (userSubject) when(harness.subjects.resolveEffectiveRoles(1L, 500L)).thenReturn(Set.of(10L));
        var evidence = executeWithEvidence(() -> userSubject ? check(new User(500L), self("a", 100)) : check(self("a", 100)));
        assertThat(evidence.lines()).singleElement().asString()
            .startsWith("CONFLICT_DETECTED tenantId=1 " + (userSubject ? "subjectUserId=500" : "subject=ROLES")
                + ", Perm conflict evidence: ");
    }

    @Test
    void should_collectOnlyTriggeredRules_whenMultipleRulesLoadedButOneEndAbsent() {
        permMutexRules(permRule(90L, 11L, 12L), permRule(91L, 11L, 21L));
        harness.instanceRows.add(harness.grant(101, 1, 100L, "VIEW"));
        harness.instanceRows.add(harness.grant(102, 1, 100L, "UPDATE"));
        var evidence = executeWithEvidence(() -> check(self("a", 100)));
        assertThat(evidence.result().outcome("a").allowed()).isFalse();
        assertThat(evidence.lines()).singleElement().satisfies(summary -> {
            assertThat(summary).contains("rule=90").contains("stage=INSTANCE").contains("item=a");
            assertThat(summary).doesNotContain("rule=91").as("A-C 未触发不进证据（A01）");
        });
    }

    // ===== A02：同一规则按目标与阶段分别成证 =====

    @Test
    void should_keepItemAndStageDimensions_whenTwoTargetsHitSameRuleInBothStages() {
        permMutexRules(permRule(90L, 11L, 12L));
        harness.scopeRows.add(harness.grant(103, 1, null, "VIEW"));
        harness.scopeRows.add(harness.grant(104, 1, null, "UPDATE"));
        harness.instanceRows.add(harness.grant(101, 1, 100L, "VIEW"));
        harness.instanceRows.add(harness.grant(102, 1, 100L, "UPDATE"));
        var evidence = executeWithEvidence(() -> check(self("key-a", 100), self("key-b", 100)));
        assertThat(evidence.result().outcomes().values()).allSatisfy(outcome -> assertThat(outcome.allowed()).isFalse());
        assertThat(evidence.lines()).as("两个目标各自成证、类型级/实例同规则按 stage 分列（A02，不按目标去重）")
            .hasSize(4)
            .anySatisfy(s -> assertThat(s).contains("item=key-a").contains("stage=TYPE_GRANT"))
            .anySatisfy(s -> assertThat(s).contains("item=key-a").contains("stage=INSTANCE"))
            .anySatisfy(s -> assertThat(s).contains("item=key-b").contains("stage=TYPE_GRANT"))
            .anySatisfy(s -> assertThat(s).contains("item=key-b").contains("stage=INSTANCE"))
            .allSatisfy(s -> assertThat(s).contains("rule=90").contains("ops=[11, 12]"));
    }

    // ===== A03：父、角色、主阶段证据一次受控输出，无重复 =====

    @Test
    void should_outputRoleMainStageAndParentEvidenceInOneControlledSubmission() {
        permMutexRules(permRule(90L, 11L, 12L));
        roleMutexRules(roleRule(80L, 10L, 20L));
        when(harness.subjects.resolveEffectiveRoles(1L, 500L)).thenReturn(Set.of(10L, 20L, 30L));
        // 父 900 行授 MANAGE（经蕴含边覆盖 VIEW 与 UPDATE；不是互斥规则端点）＝父判定幸存者；
        // 102/103 为父场景互斥两端 → 父 INSTANCE 阶段命中规则 90（一条父证据关联根项）。
        harness.resetCatalog();
        harness.op(11, 1, "VIEW");
        harness.op(12, 1, "UPDATE", 11L);
        harness.op(13, 1, "MANAGE", 12L); // MANAGE → UPDATE → VIEW
        harness.instanceRows.add(harness.grant(900, 1, 900L, "MANAGE"));
        harness.instanceRows.add(harness.grant(102, 1, 900L, "VIEW"));
        harness.instanceRows.add(harness.grant(103, 1, 900L, "UPDATE"));
        // 子：101 依赖父命中权限 900（绑定保留）、105 独立主行 → 子阶段两端同场命中规则 90。
        var dependent = harness.dependent(101, 100L, 900L);
        harness.instanceRows.add(dependent);
        harness.instanceRows.add(harness.grant(105, 1, 100L, "UPDATE"));
        var parent = new ParentRequirement("REPORT", new ByEntityId(900L), Set.of("VIEW", "UPDATE"));
        var evidence = executeWithEvidence(() -> check(new User(500L),
            new DecisionTarget("root", List.of(new TargetClause(REPORT_VIEW, new ByEntityId(100L))), false, parent, false)));
        assertThat(evidence.result().outcomes()).hasSize(1);
        var summaries = evidence.lines();
        assertThat(summaries).as("角色对＋根项阶段＋共享父各一条，全部来自根级一次输出（A03）").hasSize(3);
        assertThat(summaries).anySatisfy(s -> assertThat(s).contains("Role mutex evidence")
            .contains("pair=10 vs 20").contains("affected=[root]").contains("completion=COMPLETE"));
        assertThat(summaries).anySatisfy(s -> assertThat(s).contains("Perm conflict evidence")
            .contains("item=parent#1").contains("affected=[root]").contains("stage=INSTANCE"));
        assertThat(summaries).anySatisfy(s -> assertThat(s).contains("Perm conflict evidence")
            .contains("item=root").contains("stage=INSTANCE"));
    }

    // ===== A04：后续装载故障保留技术失败，已确认阶段证据标未完成执行 =====

    @Test
    void should_keepTechnicalFailureAndMarkEvidenceIncomplete_whenLaterLoadFails() {
        permMutexRules(permRule(90L, 11L, 12L));
        harness.scopeRows.add(harness.grant(103, 1, null, "VIEW"));
        harness.scopeRows.add(harness.grant(104, 1, null, "UPDATE"));
        harness.instanceRows.add(harness.grant(101, 1, 100L, "VIEW"));
        when(harness.grants.selectInstancePermsByOperationsBatch(eq(1L), anySet(), anySet(), any()))
            .thenThrow(new IllegalStateException("instance database down"));
        try (var logs = LogCapture.warn(QueryAuditCollector.class)) {
            assertThatThrownBy(() -> check(self("a", 100)))
                .isInstanceOf(QueryExecutionException.class)
                .hasRootCauseMessage("instance database down");
            assertThat(logs.linesStartingWith("CONFLICT_DETECTED")).singleElement().satisfies(summary -> {
                assertThat(summary).contains("item=a").contains("stage=TYPE_GRANT").contains("rule=90");
                assertThat(summary).as("已确认阶段证据标执行未完成（A04）")
                    .contains("completion=EXECUTION_ERROR_AFTER_CONFIRMED_STAGE");
            });
        }
        assertThat(metrics.events).contains("execution:TECHNICAL_FAILURE");
    }

    // ===== X01：DB/规则装载故障为技术异常，不当 DENY/空清单 =====

    @Test
    void should_wrapRuleLoadingFailureAsTechnicalException_notPlainDenyOrEmptyList() {
        when(harness.rules.selectByConflictType(eq(1L), eq("PERM_MUTEX"))).thenThrow(new IllegalStateException("rule db down"));
        harness.instanceRows.add(harness.grant(101, 1, 100L, "VIEW"));
        try (var logs = LogCapture.warn(QueryAuditCollector.class)) {
            assertThatThrownBy(() -> check(self("a", 100)))
                .as("X01：规则装载故障=技术异常，不是 DENY")
                .isInstanceOf(QueryExecutionException.class)
                .hasRootCauseMessage("rule db down");
            assertThat(logs.linesStartingWith("CONFLICT_DETECTED")).isEmpty();
        }
        assertThat(metrics.events).contains("execution:TECHNICAL_FAILURE");
    }

    // ===== X02：中途装载类故障不返回半份清单 =====

    @Test
    void should_notReturnPartialList_whenLateDescriptionLoadFails() {
        harness.listRows.add(harness.grant(101, 1, 100L, "VIEW"));
        when(harness.resources.selectValidByIds(eq(1L), anySet())).thenThrow(new IllegalStateException("budget exceeded"));
        assertThatThrownBy(() -> harness.scopes().listAccessibleResources(new ResourceListRequest(1L,
            new Roles(Set.of(10L)), CallerContext.of(null), PresentationExpansion.NONE)))
            .as("X02：描述装载故障=整体技术失败，不返回没有描述的半份清单")
            .isInstanceOf(QueryExecutionException.class)
            .hasRootCauseMessage("budget exceeded");
    }

    // ===== T-PERM-094 容量信号终态；T-PERM-115 收窄为保留边界超限（内部预算退役为观测） =====

    @Test
    void should_reportRetainedBoundaryExceededAsCapacityOutcome_withMeasuredDuration() {
        // 上下文深度属保留边界（32/10000/262144 输入保护），超限仍整批技术失败并单列容量信号
        replace(new EngineLimits(0, 0, 0, 0, 0, 2, 0, 0, 0, 0, 0, Duration.ZERO), metrics);
        var nested = Map.of("child", Map.of("leaf", "v"));
        var context = new CallerContext(null, Map.of("deep", nested));
        when(harness.subjects.resolveEffectiveRoles(1L, 500L)).thenReturn(Set.of(10L));
        assertThatThrownBy(() -> harness.decisions().check(new DecisionRequest(1L, new User(500L), context, List.of(self("a", 100)))))
            .isInstanceOf(QueryBudgetExceededException.class)
            .hasMessageContaining("CONTEXT_DEPTH");
        assertThat(metrics.events)
            .as("保留边界超限=BUDGET_EXCEEDED（容量信号），不与装载/DB 类技术故障合并告警（T-PERM-115 收窄语义）")
            .contains("execution:BUDGET_EXCEEDED")
            .doesNotContain("execution:TECHNICAL_FAILURE");
        assertThat(metrics.executionNanos.getFirst()).isGreaterThanOrEqualTo(0L);
    }

    // ===== T-PERM-115：执行观测摘要——正常一条 DEBUG、超阈同次仅一条 WARN（含触发项），无敏感载荷 =====

    @Test
    void should_emitSingleDebugSummaryPerExecution_whenNoThresholdCrossed() {
        var appender = attachSummaryAppender();
        try {
            harness.scopeRows.add(harness.grant(101, 1, null, "VIEW"));
            check(self("a", 100));
            var summaries = appender.events().stream().filter(e -> e.getLevel() == Level.DEBUG
                && e.getMessage().getFormattedMessage().contains("query execution summary")).toList();
            assertThat(summaries).hasSize(1);
            var text = summaries.getFirst().getMessage().getFormattedMessage();
            assertThat(text).contains("executionId=").contains("tenantId=").contains("outcome=SUCCESS")
                .contains("items=1").contains("elapsedMillis=");
            assertThat(text).doesNotContain("resourceCode").doesNotContain("permissionId=101");
        } finally {
            detachSummaryAppender(appender);
        }
    }

    @Test
    void should_emitSingleWarnWithTriggeredKinds_whenObservationLineCrossed() {
        replace(new EngineLimits(0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, Duration.ZERO), metrics);
        var appender = attachSummaryAppender();
        try {
            harness.scopeRows.add(harness.grant(101, 1, null, "VIEW"));
            harness.scopeRows.add(harness.grant(102, 1, null, "UPDATE"));
            // 授权读取量 2 跨过观测线 1：继续完整执行，同次仅一条 WARN（不再 DEBUG、不再失败）
            check(self("a", 100));
            var warns = appender.events().stream().filter(e -> e.getLevel() == Level.WARN
                && e.getMessage().getFormattedMessage().contains("exceeded observation thresholds")).toList();
            assertThat(warns).hasSize(1);
            assertThat(warns.getFirst().getMessage().getFormattedMessage()).contains("triggered=[GRANT_ROWS]")
                .contains("grantRows=2").contains("outcome=SUCCESS");
            var debugs = appender.events().stream().filter(e -> e.getLevel() == Level.DEBUG
                && e.getMessage().getFormattedMessage().contains("query execution summary")).toList();
            assertThat(debugs).isEmpty();
        } finally {
            detachSummaryAppender(appender);
        }
    }

    /** 输入规模观测：一个带主资源上下文的目标＝子句数＋父操作数（父要求按值只计一次），跨观测线只记录不拒绝。 */
    @Test
    void should_countSharedParentOperationsOnceInInputObservation() {
        var appender = attachSummaryAppender();
        try {
            harness.instanceRows.add(harness.grant(101, 1, 100L, "EXPORT"));
            var parent = new ParentRequirement("REPORT", new ByEntityId(900L), Set.of("VIEW", "UPDATE"));
            check(new DecisionTarget("child", List.of(new TargetClause(REPORT_VIEW, new ByEntityId(100L))), false, parent, false));
            var text = appender.events().stream()
                .map(e -> e.getMessage().getFormattedMessage())
                .filter(message -> message.contains("query execution summary")).findFirst().orElseThrow();
            assertThat(text).contains("items=1").contains("selections=3").contains("outcome=SUCCESS");
        } finally {
            detachSummaryAppender(appender);
        }
    }

    private static org.apache.logging.log4j.core.Logger summaryLogger() {
        return (org.apache.logging.log4j.core.Logger) org.apache.logging.log4j.LogManager.getLogger(ExecutionObserver.class);
    }

    /** 轻量事件收集 appender（log4j-core test 工件不在 classpath，自持最小实现）。 */
    static final class RecordingAppender extends org.apache.logging.log4j.core.appender.AbstractAppender {
        private final List<org.apache.logging.log4j.core.LogEvent> events = new ArrayList<>();
        RecordingAppender() {
            super("query-summary-recorder", null, null, true, org.apache.logging.log4j.core.config.Property.EMPTY_ARRAY);
        }
        @Override public void append(org.apache.logging.log4j.core.LogEvent event) {
            events.add(event.toImmutable());
        }
        List<org.apache.logging.log4j.core.LogEvent> events() { return events; }
    }

    private static RecordingAppender attachSummaryAppender() {
        var logger = summaryLogger();
        var appender = new RecordingAppender();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.DEBUG);
        return appender;
    }

    private static void detachSummaryAppender(RecordingAppender appender) {
        var logger = summaryLogger();
        logger.removeAppender(appender);
        logger.setLevel(null);
        appender.stop();
    }

    // ===== 角色对证据跨请求 1h 去重沿旧口径；PERM 规则证据不去重 =====

    @Test
    void should_deduplicateRolePairEvidenceAcrossRequests_butAlwaysOutputPermRuleEvidence() {
        permMutexRules(permRule(90L, 11L, 12L));
        roleMutexRules(roleRule(80L, 10L, 20L));
        when(harness.subjects.resolveEffectiveRoles(1L, 500L)).thenReturn(Set.of(10L, 20L, 30L));
        harness.instanceRows.add(harness.grant(101, 1, 100L, "VIEW"));
        harness.instanceRows.add(harness.grant(102, 1, 100L, "UPDATE"));
        assertThat(executeWithEvidence(() -> check(new User(500L), self("a", 100))).lines()).hasSize(2)
            .anySatisfy(s -> assertThat(s).contains("Role mutex evidence"))
            .anySatisfy(s -> assertThat(s).contains("Perm conflict evidence"));
        assertThat(executeWithEvidence(() -> check(new User(500L), self("a", 100))).lines())
            .as("角色对 1h 窗口内去重；PERM 规则证据如实重报（沿旧口径拍板）")
            .singleElement().satisfies(s -> assertThat(s).contains("Perm conflict evidence"));
    }

    // ===== T-ACCESS-151 核对：角色对证据输出失败回滚去重标记，窗口内允许重试 =====

    @Test
    void should_resubmitRolePairEvidence_withinDedupWindow_afterOutputFailureRolledBackMark() {
        roleMutexRules(roleRule(80L, 10L, 20L));
        when(harness.subjects.resolveEffectiveRoles(1L, 500L)).thenReturn(Set.of(10L, 20L, 30L));
        harness.instanceRows.add(harness.grant(101, 1, 100L, "VIEW"));
        var recorder = new RecordingAppender();
        var failing = new FailingAppender(1);
        attachEvidenceAppenders(recorder, failing);
        try {
            check(new User(500L), self("a", 100));
            assertThat(evidenceLinesOf(recorder)).as("首次输出失败：无证据行").isEmpty();
            recorder.events().clear();
            check(new User(500L), self("a", 100));
            assertThat(evidenceLinesOf(recorder))
                .as("首次输出失败已回滚去重标记：第二次执行在 1h 窗口内重新输出角色对证据（T-ACCESS-151 核对去重标记）")
                .singleElement().satisfies(s -> assertThat(s).contains("Role mutex evidence"));
        } finally {
            detachEvidenceAppenders(recorder, failing);
        }
    }

    // ===== NO_ROLE 全删仍输出角色对证据（早退不吞证据） =====

    @Test
    void should_outputRolePairEvidence_whenAllRolesRemovedByMutexLeadsToNoRole() {
        roleMutexRules(roleRule(80L, 10L, 20L));
        when(harness.subjects.resolveEffectiveRoles(1L, 500L)).thenReturn(Set.of(10L, 20L));
        var evidence = executeWithEvidence(() -> check(new User(500L), self("a", 100)));
        assertThat(evidence.result().outcome("a").reason()).isEqualTo(DenyReason.NO_ROLE);
        assertThat(evidence.lines()).singleElement().satisfies(summary ->
            assertThat(summary).contains("Role mutex evidence").contains("pair=10 vs 20"));
    }

    // ===== 空请求零证据零指标 =====

    @Test
    void should_notOutputEvidenceNorMetricEvents_whenTargetsEmpty() {
        var evidence = executeWithEvidence(() -> check());
        assertThat(evidence.result().outcomes()).isEmpty();
        assertThat(evidence.lines()).isEmpty();
        assertThat(metrics.events).isEmpty();
    }

    // ===== 证据输出失败只记技术日志，不覆盖主结果 =====

    @Test
    void should_isolateEvidenceOutputFailure_fromQueryOutcome() {
        permMutexRules(permRule(90L, 11L, 12L));
        harness.instanceRows.add(harness.grant(101, 1, 100L, "VIEW"));
        harness.instanceRows.add(harness.grant(102, 1, 100L, "UPDATE"));
        var recorder = new RecordingAppender();
        // 仅证据 WARN 那一次输出失败：后续 ERROR 技术日志可正常落到记录器（日志后端自身故障的
        // 兜底隔离由收集器内层 try 保证，不在此构造）
        var failing = new FailingAppender(1);
        attachEvidenceAppenders(recorder, failing);
        try {
            var result = check(self("a", 100));
            assertThat(result.outcome("a").allowed())
                .as("证据输出失败不影响查询结果（输出在 finally 内被隔离）").isFalse();
            assertThat(metrics.events).contains("execution:SUCCESS");
            assertThat(recorder.events()).extracting(org.apache.logging.log4j.core.LogEvent::getLevel)
                .as("输出失败只留一条 ERROR 技术日志")
                .filteredOn(level -> level == Level.ERROR).hasSize(1);
        } finally {
            detachEvidenceAppenders(recorder, failing);
        }
    }

    // ===== TRACE：真实执行解释、不重评条件、敏感 ID 在块内可见 =====

    @Test
    void should_explainRealExecutionWithSensitiveIdsInTrace_withoutReEvaluatingConditions() {
        permMutexRules(permRule(90L, 11L, 12L));
        roleMutexRules(roleRule(80L, 10L, 20L));
        when(harness.subjects.resolveEffectiveRoles(1L, 500L)).thenReturn(Set.of(10L, 20L, 30L));
        harness.instanceRows.add(harness.grant(101, 1, 100L, "VIEW"));
        harness.instanceRows.add(harness.grant(102, 1, 100L, "UPDATE"));
        var trace = check(new User(500L), explain("a", 100)).outcome("a").explain();
        assertThat(trace.resolvedRoleIds()).as("主体解析后角色（敏感）").containsExactly(30L);
        assertThat(trace.roleMutexHits()).singleElement().satisfies(pair -> {
            assertThat(pair.firstRoleId()).isEqualTo(10L);
            assertThat(pair.secondRoleId()).isEqualTo(20L);
        });
        assertThat(trace.stages()).as("TRACE 只列实际执行阶段：实例目标先过类型级阶段（无整类授权行），再进实例阶段")
            .extracting(DecisionExplain.StageTrace::stage).containsExactly(Stage.TYPE_GRANT, Stage.INSTANCE);
        assertThat(trace.stages().getFirst().rawAfterContext()).isEmpty();
        assertThat(trace.stages().get(1)).satisfies(stage -> {
            assertThat(stage.rawAfterContext()).extracting(GrantFact::permissionId).containsExactly(101L, 102L);
            assertThat(stage.retainedAfterEvaluation()).as("互斥双删后保留为空").isEmpty();
            assertThat(stage.triggeredRules()).singleElement().satisfies(rule -> {
                assertThat(rule.ruleId()).isEqualTo(90L);
                assertThat(rule.firstOperationPermissionId()).isEqualTo(11L);
                assertThat(rule.secondOperationPermissionId()).isEqualTo(12L);
            });
        });
        assertThat(trace.parent()).isNull();
        verify(harness.conditionMapper, never()).selectValidByIds(anyLong(), any());
        verify(harness.resources, never()).selectValidByIds(anyLong(), anySet());
    }

    // ===== 指标端口低基数结构锁：标签通道只允许枚举/布尔；long 限时长标量（非标签维度） =====

    @Test
    void should_keepMetricsPortEnumOnly_soNoHighCardinalityLabelCanEnter() {
        var violations = new ArrayList<String>();
        var longParameterMethods = new ArrayList<String>();
        for (var method : QueryEngineMetrics.class.getDeclaredMethods()) {
            boolean hasLong = false;
            for (Class<?> parameter : method.getParameterTypes()) {
                // long 白名单仅限执行时长标量（T-PERM-094 拍板「计数+执行时长+超限细分」）：
                // 进入 Micrometer Timer 的 record 值，不构成标签维度；其余非枚举/布尔参数=高基数标签进入通道
                if (!parameter.isEnum() && parameter != boolean.class && parameter != long.class) {
                    violations.add(method.getName() + ":" + parameter.getSimpleName());
                }
                hasLong |= parameter == long.class;
            }
            if (hasLong) {
                longParameterMethods.add(method.getName());
            }
        }
        assertThat(violations).as("resourceCode/permissionId/itemKey 等高基数标签无进入通道").isEmpty();
        assertThat(longParameterMethods)
            .as("long 标量仅限执行时长上报（executionCompleted），不得扩散为数值标签通道")
            .containsExactly("executionCompleted");
    }

    // ===== 阶段终态打点覆盖短路路径 =====

    @Test
    void should_emitStageOutcomeMetrics_whenNoRoleShortCircuitsAllStages() {
        when(harness.subjects.resolveEffectiveRoles(1L, 500L)).thenReturn(Set.of());
        check(new User(500L), self("a", 100));
        assertThat(metrics.events).contains("stage:TARGET_SET:TYPE_GRANT:SKIPPED_NO_ROLE",
            "stage:TARGET_SET:INSTANCE:SKIPPED_NO_ROLE", "execution:SUCCESS");
    }

    // ===== 外评 P3 回归锁：打点失败不得放大为查询故障或覆盖主异常 =====

    @Test
    void should_isolateMetricFailures_fromQueryOutcomeAndEvidenceOutput() {
        QueryEngineMetrics throwing = new QueryEngineMetrics() {
            @Override public void itemStage(SelectionKind selection, Stage stage, StageOutcome outcome) {
                throw new IllegalStateException("metric backend down");
            }
            @Override public void executionCompleted(ExecutionOutcome outcome, long durationNanos) {
                throw new IllegalStateException("metric backend down");
            }
        };
        replace(EngineLimits.unlimited(), throwing);
        harness.instanceRows.add(harness.grant(101, 1, 100L, "VIEW"));
        var evidence = executeWithEvidence(() -> check(self("a", 100)));
        assertThat(evidence.result().outcome("a").allowed())
            .as("打点实现抛异常不改变查询结果、不外抛（观测故障不放大为查询故障）").isTrue();
        assertThat(evidence.lines()).isEmpty();
    }

    // ===== 外评 P3 回归锁：describeRules 对端点缺失规则不 NPE（与 compute AND 判定同守卫） =====

    @Test
    void should_skipNullEndpointRulesInDescribeRules_whenRuleRowHasMissingEndpoints() {
        var broken = permRule(97L, 11L, 12L);
        broken.setSecondOperationPermissionId(null);
        permMutexRules(permRule(90L, 11L, 12L), broken);
        var conflicts = new PermissionConflictDomainServiceImpl(harness.rules, harness.cache,
            JsonMapper.builder().configureForJackson2().build(), harness.subjects);
        var evaluator = conflicts.openBatchMutexEvaluator(1L);
        // 先经 compute 触发规则装载（VIEW+UPDATE 两端在场触发规则 90；97 端点缺失不满足 AND 判定）
        var view = new RolePermEntry(101L, 10L, 100L, null, 1, 11L, null, "MANUAL", true, null, false, null, false);
        var update = new RolePermEntry(102L, 10L, 100L, null, 1, 12L, null, "MANUAL", true, null, false, null, false);
        assertThat(evaluator.compute(List.of(view, update)).triggeredRuleIds()).containsExactly(90L);
        assertThat(evaluator.describeRules(Set.of(97L)))
            .as("端点缺失规则不进规则引用（MutexRuleRef 组件为 long，null 拆箱 NPE）")
            .isEmpty();
    }

    // ===== 外评 P3 回归锁：>8 受影响根项不折叠计数，key 列表保留在摘要 =====

    @Test
    void should_keepAllAffectedKeysInSummary_whenMoreThanEightRootItemsShareRolePair() {
        roleMutexRules(roleRule(80L, 10L, 20L));
        when(harness.subjects.resolveEffectiveRoles(1L, 500L)).thenReturn(Set.of(10L, 20L, 30L));
        harness.instanceRows.add(harness.grant(101, 1, 100L, "VIEW"));
        DecisionTarget[] items = IntStream.rangeClosed(1, 9).mapToObj(i -> self("key-" + i, 100)).toArray(DecisionTarget[]::new);
        var evidence = executeWithEvidence(() -> check(new User(500L), items));
        assertThat(evidence.lines()).singleElement().satisfies(summary -> {
            assertThat(summary).contains("key-1").contains("key-9")
                .as("9 个根项仍逐一列出（不折叠为计数）且 completion 在 affected 前")
                .matches(s -> s.indexOf("completion=COMPLETE") < s.indexOf("affected="));
        });
    }

    // ===== 证据 logger appender 工具 =====

    private static org.apache.logging.log4j.core.Logger evidenceLogger() {
        return (org.apache.logging.log4j.core.Logger) org.apache.logging.log4j.LogManager.getLogger(QueryAuditCollector.class);
    }

    /** 失败 appender 先于记录器注册：抛异常时记录器收不到该事件。 */
    private static void attachEvidenceAppenders(RecordingAppender recorder, FailingAppender failing) {
        var logger = evidenceLogger();
        failing.start();
        recorder.start();
        logger.addAppender(failing);
        logger.addAppender(recorder);
        logger.setLevel(Level.WARN);
    }

    private static void detachEvidenceAppenders(RecordingAppender recorder, FailingAppender failing) {
        var logger = evidenceLogger();
        logger.removeAppender(failing);
        logger.removeAppender(recorder);
        logger.setLevel(null);
        failing.stop();
        recorder.stop();
    }

    private static List<String> evidenceLinesOf(RecordingAppender appender) {
        return appender.events().stream().filter(e -> e.getLevel() == Level.WARN)
            .map(e -> e.getMessage().getFormattedMessage())
            .filter(message -> message.startsWith("CONFLICT_DETECTED")).toList();
    }
}
