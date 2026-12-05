package cn.ac.fage.accessmesh.access.engine.query;

import cn.ac.fage.accessmesh.access.engine.core.BatchPermMutexEvaluator;
import cn.ac.fage.accessmesh.access.engine.query.ConflictEvidence.PermRuleId;
import cn.ac.fage.accessmesh.access.engine.query.ConflictEvidence.RolePair;
import cn.ac.fage.accessmesh.access.engine.query.ConflictEvidence.RuleRef;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 根级受控冲突证据输出器（T-PERM-088，设计 §6.1 / §4.1 QueryAuditCollector）。
 * <p>
 * 一次 execute 在根级至多输出一次（幂等闸），纯规则计算与父项自身不发日志：
 * 主体解析角色对、根项阶段命中、共享父阶段命中统一在提交期从 {@link RunState}
 * 聚合为 {@link ConflictEvidence}（父证据一条关联全部受影响根项）。租户侧操作日志
 * 已随 T-ACCESS-164 移除，证据不再落库：每条证据输出一行以 {@code CONFLICT_DETECTED}
 * 开头的 WARN 结构化日志，摘要文案沿用原审计行，可按该标记检索。角色对证据沿旧口径按
 * 「租户×用户×命中对」每 JVM 1 小时去重（T-PERM-063 防快照链路刷屏）；PERM 规则证据
 * 不去重（旧引擎批量 (组,ruleId) 轨亦无跨请求去重）——两类口径 2026-09-26 用户拍板沿旧。
 * 输出期任何异常都不外抛，不覆盖主查询异常，不承诺持久必达。
 * </p>
 */
final class QueryAuditCollector {

    private static final Logger log = LoggerFactory.getLogger(QueryAuditCollector.class);
    private static final String SUBJECT_ITEM_ID = "subject";
    /** 日志检索标记：与原审计行动作码一致。 */
    private static final String EVIDENCE_MARKER = "CONFLICT_DETECTED";

    // 沿旧表双保险口径：有界（10000 条）＋ expireAfterWrite(1h)
    private final Cache<String, Boolean> rolePairNotified = Caffeine.newBuilder()
        .maximumSize(10_000).expireAfterWrite(Duration.ofHours(1)).build();

    /** 根 execute finally 唯一输出口（先于 RunState 释放）；任何输出期异常都不外抛。 */
    void submitConfirmedEvidenceOnce(RunState run) {
        if (!run.markEvidenceSubmitted()) {
            return;
        }
        List<ConflictEvidence> evidence;
        try {
            evidence = collect(run);
        } catch (RuntimeException collectionError) {
            // 聚合期缺陷不允许从 finally 外抛覆盖主查询异常（§6.1 不覆盖主异常）
            log.error("Query evidence collection failed: executionId={}", run.executionId(), collectionError);
            return;
        }
        if (evidence.isEmpty()) {
            return;
        }
        Long userId = run.request().subject() instanceof User user ? user.userId() : null;
        for (ConflictEvidence item : evidence) {
            String dedupKey = null;
            try {
                if (item.ruleRef() instanceof RolePair && userId != null) {
                    dedupKey = dedupKey(run, userId, (RolePair) item.ruleRef());
                    if (rolePairNotified.getIfPresent(dedupKey) != null) {
                        continue;
                    }
                    rolePairNotified.put(dedupKey, Boolean.TRUE);
                }
                logEvidence(run, item);
            } catch (RuntimeException outputError) {
                // 输出失败回滚去重标记，窗口内允许重试（T-ACCESS-151 核对口径）；异常不外抛：
                // 不得跳过终态上报与 RunState 释放
                if (dedupKey != null) {
                    rolePairNotified.invalidate(dedupKey);
                }
                try {
                    log.error("Query evidence output failed: executionId={}, rule={}",
                        run.executionId(), item.ruleRef(), outputError);
                } catch (RuntimeException loggingError) {
                    // 日志后端自身故障：已无处可记，吞掉以保证不覆盖主查询结果/主异常
                }
            }
        }
    }

    private static String dedupKey(RunState run, Long userId, RolePair pair) {
        return run.request().tenantId() + ":" + userId
            + ":" + pair.firstRoleId() + ":" + pair.secondRoleId();
    }

    private static void logEvidence(RunState run, ConflictEvidence evidence) {
        String subject = run.request().subject() instanceof User user
            ? "subjectUserId=" + user.userId() : "subject=ROLES";
        String stage = run.request().items().getFirst().selection() instanceof OperationAdmission
            ? "authorizationStage=OPERATION_ADMISSION, " : "";
        String summary = summary(evidence);
        if (summary.length() > SUMMARY_MAX_LEN) {
            summary = summary.substring(0, SUMMARY_MAX_LEN);
        }
        log.warn("{} tenantId={} {}{}, {}", EVIDENCE_MARKER, run.request().tenantId(), stage, subject, summary);
    }

    /** 摘要长度上限：沿原 operation_log.summary 列上限，批量展开的 affected key 列表不产生超长日志行。 */
    private static final int SUMMARY_MAX_LEN = 512;

    /** 单行单规则的结构化摘要。固定字段全部前移、变长 affected 殿后：超长截断时只损失 key 列表尾部，
     * completion 等关键标记不先丢；key 列表不按条数折叠（折叠先丢关联信息）。 */
    private static String summary(ConflictEvidence evidence) {
        RuleRef rule = evidence.ruleRef();
        if (rule instanceof RolePair pair) {
            return String.format("Role mutex evidence: execution=%s, pair=%d vs %d, completion=%s, affected=%s",
                evidence.executionId(), pair.firstRoleId(), pair.secondRoleId(),
                evidence.completion(), evidence.affectedRootItemKeys());
        }
        PermRuleId perm = (PermRuleId) rule;
        return String.format("Perm conflict evidence: execution=%s, item=%s, stage=%s, rule=%d, ops=%s, completion=%s, affected=%s",
            evidence.executionId(), evidence.evaluationItemId(), evidence.stage(), perm.ruleId(),
            evidence.actualConflictingOperationIds(), evidence.completion(), evidence.affectedRootItemKeys());
    }

    /** 按 execution＋内部 item＋stage＋ruleRef 聚合（主体解析证据 stage=null、item=subject）。 */
    private static List<ConflictEvidence> collect(RunState run) {
        ConflictEvidence.Completion completion = run.executionFailed()
            ? ConflictEvidence.Completion.EXECUTION_ERROR_AFTER_CONFIRMED_STAGE
            : ConflictEvidence.Completion.COMPLETE;
        List<ConflictEvidence> evidence = new ArrayList<>();
        List<String> rootKeys = run.request().items().stream().map(QueryItem::key).toList();
        run.roleHits().forEach(pair -> evidence.add(new ConflictEvidence(run.executionId(),
            new RolePair(pair.firstRoleId(), pair.secondRoleId()), SUBJECT_ITEM_ID,
            rootKeys, null, Set.of(), completion)));
        for (var entry : run.items().entrySet()) {
            entry.getValue().mutexHits.forEach((stage, hits) ->
                hits.forEach(hit -> evidence.add(permEvidence(run, hit, entry.getKey().key(),
                    List.of(entry.getKey().key()), stage, completion))));
        }
        for (var parent : run.parents().values()) {
            parent.execution.mutexHits.forEach((stage, hits) ->
                hits.forEach(hit -> evidence.add(permEvidence(run, hit, parent.evidenceItemId,
                    List.copyOf(new LinkedHashSet<>(parent.affectedItemKeys)), stage, completion))));
        }
        return evidence;
    }

    private static ConflictEvidence permEvidence(RunState run, BatchPermMutexEvaluator.MutexRuleRef hit,
                                                 String evaluationItemId, List<String> affectedRootItemKeys,
                                                 Stage stage, ConflictEvidence.Completion completion) {
        // LinkedHashSet 保两端插入序：摘要 ops=[first, second] 确定可断言
        Set<Long> ops = new java.util.LinkedHashSet<>(List.of(hit.firstOperationPermissionId(), hit.secondOperationPermissionId()));
        return new ConflictEvidence(run.executionId(), new PermRuleId(hit.ruleId()), evaluationItemId,
            affectedRootItemKeys, stage, java.util.Collections.unmodifiableSet(ops), completion);
    }
}
