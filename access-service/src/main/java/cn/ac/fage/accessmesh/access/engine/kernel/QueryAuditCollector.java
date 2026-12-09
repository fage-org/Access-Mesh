package cn.ac.fage.accessmesh.access.engine.kernel;

import cn.ac.fage.accessmesh.access.engine.kernel.ConflictEvidence.PermRuleId;
import cn.ac.fage.accessmesh.access.engine.kernel.ConflictEvidence.RolePair;
import cn.ac.fage.accessmesh.access.engine.kernel.ConflictEvidence.RuleRef;
import cn.ac.fage.accessmesh.access.engine.kernel.RunContext.AuthorizationStage;
import cn.ac.fage.accessmesh.access.engine.kernel.RunContext.MutexEvidence;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 根级受控冲突证据输出器（T-PERM-088；由 {@link ExecutionObserver} 在每次执行结束时调用）。
 * <p>
 * 一次执行在根级至多输出一次（幂等闸），纯规则计算与父判定自身不发日志：
 * 主体解析的角色互斥命中、各判定单元的阶段命中统一在执行结束时从 {@link RunContext}
 * 聚合为 {@link ConflictEvidence}（共享父判定一条证据关联全部受影响根项）。
 * 租户侧操作日志已随 T-ACCESS-164 移除，证据不落库：每条证据输出一行以
 * {@code CONFLICT_DETECTED} 开头的 WARN 结构化日志，可按该标记检索。角色对证据按
 * 「租户×用户×命中对」每 JVM 1 小时去重（防快照链路刷屏）；权限规则证据不去重——
 * 两类口径 2026-09-26 用户拍板沿旧。输出期任何异常都不外抛，不覆盖主查询异常。
 * </p>
 */
public final class QueryAuditCollector {

    private static final Logger log = LoggerFactory.getLogger(QueryAuditCollector.class);
    private static final String SUBJECT_ITEM_ID = "subject";
    /** 日志检索标记：与原审计行动作码一致。 */
    private static final String EVIDENCE_MARKER = "CONFLICT_DETECTED";
    /** 摘要长度上限：沿原 operation_log.summary 列上限，批量展开的受影响 key 列表不产生超长日志行。 */
    private static final int SUMMARY_MAX_LEN = 512;

    // 沿旧表双保险口径：有界（10000 条）＋ expireAfterWrite(1h)
    private final Cache<String, Boolean> rolePairNotified = Caffeine.newBuilder()
        .maximumSize(10_000).expireAfterWrite(Duration.ofHours(1)).build();

    /** 根级唯一输出口（先于运行态释放）；任何输出期异常都不外抛。 */
    void submitConfirmedEvidenceOnce(RunContext run) {
        if (!run.markEvidenceSubmitted()) {
            return;
        }
        List<ConflictEvidence> evidence;
        try {
            evidence = collect(run);
        } catch (RuntimeException collectionError) {
            // 聚合期缺陷不允许从 finally 外抛覆盖主查询异常
            log.error("Query evidence collection failed: executionId={}", run.executionId(), collectionError);
            return;
        }
        if (evidence.isEmpty()) {
            return;
        }
        Long userId = run.userId();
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
                // 输出失败回滚去重标记，窗口内允许重试；异常不外抛
                if (dedupKey != null) {
                    rolePairNotified.invalidate(dedupKey);
                }
                try {
                    log.error("Query evidence output failed: executionId={}, rule={}",
                        run.executionId(), item.ruleRef(), outputError);
                } catch (RuntimeException loggingError) {
                    // 日志后端自身故障：已无处可记，吞掉以保证不覆盖主查询结果或主异常
                }
            }
        }
    }

    private static String dedupKey(RunContext run, Long userId, RolePair pair) {
        return run.tenantId() + ":" + userId
            + ":" + pair.firstRoleId() + ":" + pair.secondRoleId();
    }

    private static void logEvidence(RunContext run, ConflictEvidence evidence) {
        Long userId = run.userId();
        String subject = userId != null ? "subjectUserId=" + userId : "subject=ROLES";
        String stage = run.authorizationStage() == AuthorizationStage.OPERATION_ADMISSION
            ? "authorizationStage=OPERATION_ADMISSION, " : "";
        String summary = summary(evidence);
        if (summary.length() > SUMMARY_MAX_LEN) {
            summary = summary.substring(0, SUMMARY_MAX_LEN);
        }
        log.warn("{} tenantId={} {}{}, {}", EVIDENCE_MARKER, run.tenantId(), stage, subject, summary);
    }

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

    /** 按执行＋判定单元＋阶段＋规则聚合（主体解析证据阶段为空、单元固定为 subject）。 */
    private static List<ConflictEvidence> collect(RunContext run) {
        ConflictEvidence.Completion completion = run.executionFailed()
            ? ConflictEvidence.Completion.EXECUTION_ERROR_AFTER_CONFIRMED_STAGE
            : ConflictEvidence.Completion.COMPLETE;
        List<ConflictEvidence> evidence = new ArrayList<>();
        List<String> rootKeys = run.rootKeys();
        run.roleHits().forEach(pair -> evidence.add(new ConflictEvidence(run.executionId(),
            new RolePair(pair.firstRoleId(), pair.secondRoleId()), SUBJECT_ITEM_ID,
            rootKeys, null, Set.of(), completion)));
        for (MutexEvidence hit : run.mutexEvidence()) {
            evidence.add(permEvidence(run, hit, completion));
        }
        return evidence;
    }

    private static ConflictEvidence permEvidence(RunContext run, MutexEvidence hit,
                                                 ConflictEvidence.Completion completion) {
        // LinkedHashSet 保两端插入序：摘要 ops=[first, second] 确定可断言
        Set<Long> ops = new LinkedHashSet<>(List.of(
            hit.hit().firstOperationPermissionId(), hit.hit().secondOperationPermissionId()));
        return new ConflictEvidence(run.executionId(), new PermRuleId(hit.hit().ruleId()), hit.ref().unitId(),
            List.copyOf(new LinkedHashSet<>(hit.ref().affectedRootKeys())), hit.stage(),
            Collections.unmodifiableSet(ops), completion);
    }
}
