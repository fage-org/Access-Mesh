package cn.ac.fage.accessmesh.access.engine.core;

import tools.jackson.databind.json.JsonMapper;

import cn.ac.fage.accessmesh.access.rule.entity.PermissionConflictRule;
import cn.ac.fage.accessmesh.access.rule.mapper.PermissionConflictRuleMapper;
import cn.ac.fage.accessmesh.access.engine.core.BatchPermMutexEvaluator;
import cn.ac.fage.accessmesh.access.engine.vo.RolePermEntry;
import cn.ac.fage.accessmesh.common.cache.CacheService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import cn.ac.fage.accessmesh.access.rule.service.domain.impl.PermissionConflictDomainServiceImpl;
import cn.ac.fage.accessmesh.access.support.LogCapture;

/**
 * {@link BatchPermMutexEvaluator}（T-PERM-061 请求级批量互斥评估器）单元测试。
 * <p>
 * 锁计算零通知（互斥命中证据日志由新引擎按 ConflictEvidence 受控输出，T-PERM-088）、
 * 规则请求级装载一次（T-ACCESS-172 去位掩码后条目直接携带操作 ID，评估器不依赖操作目录）
 * 与集合语义（两端同场才冲突且两端全丢）。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
class BatchPermMutexEvaluatorTest {

    private static final Long TENANT = 1L;
    private static final int TYPE = 4;
    private static final long VIEW_OP = 200L;
    private static final long UPDATE_OP = 400L;

    @Mock private PermissionConflictRuleMapper conflictRuleMapper;
    @Mock private CacheService cacheService;
    @Mock private cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService subjectDomainService;

    private PermissionConflictDomainServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new PermissionConflictDomainServiceImpl(conflictRuleMapper, cacheService,
            JsonMapper.builder().configureForJackson2().build(), subjectDomainService);
    }

    private void stubRule(Long ruleId, Long firstOpId, Long secondOpId) {
        PermissionConflictRule rule = new PermissionConflictRule();
        rule.setId(ruleId);
        rule.setFirstOperationPermissionId(firstOpId);
        rule.setSecondOperationPermissionId(secondOpId);
        lenient().when(conflictRuleMapper.selectByConflictType(eq(TENANT), eq("PERM_MUTEX")))
            .thenReturn(List.of(rule));
    }

    /** 授权行条目：操作 ID 即规则端点引用的 operation_permission.id。 */
    private RolePermEntry entry(long operationId) {
        return new RolePermEntry(operationId * 1000, 20L, 200L, "sys:r", TYPE, operationId,
            "OP" + operationId, "MANUAL", false, null, false, null, false);
    }

    @Test
    void computeMustNotNotifyAndLoadRulesOncePerRequest() {
        stubRule(1L, VIEW_OP, UPDATE_OP);

        BatchPermMutexEvaluator evaluator = service.openBatchMutexEvaluator(TENANT);
        try (var logs = LogCapture.warn(PermissionConflictDomainServiceImpl.class)) {
            evaluator.compute(List.of(entry(VIEW_OP), entry(UPDATE_OP)));
            evaluator.compute(List.of(entry(VIEW_OP)));
            // 计算不通知（解耦，T-ACCESS-152 起证据由新引擎根级输出）：compute 不得输出冲突日志
            assertTrue(logs.linesStartingWith("CONFLICT_DETECTED").isEmpty());
        }
        verify(conflictRuleMapper, times(1)).selectByConflictType(eq(TENANT), eq("PERM_MUTEX"));
    }

    @Test
    void computeMustFollowCollectionSemantics() {
        stubRule(1L, VIEW_OP, UPDATE_OP);

        BatchPermMutexEvaluator evaluator = service.openBatchMutexEvaluator(TENANT);

        // 两端同场（VIEW+UPDATE）→ 命中规则且两端全丢
        BatchPermMutexEvaluator.PermMutexComputation both = evaluator.compute(
            List.of(entry(VIEW_OP), entry(UPDATE_OP)));
        assertTrue(both.filtered().isEmpty(), "互斥两端同场：两端全丢");
        assertEquals(Set.of(1L), both.triggeredRuleIds());

        // 单端在场（仅 UPDATE）→ 不冲突、条目保留（条件-互斥顺序锁⑩的语义核：
        // 条件先摘 VIEW 一端后互斥不成立）
        BatchPermMutexEvaluator.PermMutexComputation single = evaluator.compute(
            List.of(entry(UPDATE_OP)));
        assertEquals(1, single.filtered().size(), "互斥单端在场不构成冲突");
        assertTrue(single.triggeredRuleIds().isEmpty());
    }

    /**
     * 互斥按条目自身的操作 ID 判定、不展开操作覆盖：持有 MANAGE（经蕴含边覆盖 UPDATE）的行
     * 不是规则端点 UPDATE，单端在场不构成冲突（覆盖展开属 T-ACCESS-175 互斥语义范围）。
     */
    @Test
    void computeMustMatchRuleEndpointsByExactOperationId_withoutExpandingCoverage() {
        stubRule(1L, VIEW_OP, UPDATE_OP);

        BatchPermMutexEvaluator.PermMutexComputation computation = service.openBatchMutexEvaluator(TENANT)
            .compute(List.of(entry(VIEW_OP), entry(700L)));

        assertEquals(2, computation.filtered().size());
        assertTrue(computation.triggeredRuleIds().isEmpty());
    }

    /**
     * I01 空规则短路（T-PERM-095）：规则装载为空时 compute 直接返回原条目——
     * getDenied* 切换到批量评估器通道（PQ-01 逐 item 修复）后，无互斥规则租户不追加任何读取。
     */
    @Test
    void computeMustShortCircuitOnEmptyRules() {
        when(conflictRuleMapper.selectByConflictType(eq(TENANT), eq("PERM_MUTEX")))
            .thenReturn(List.of());

        BatchPermMutexEvaluator evaluator = service.openBatchMutexEvaluator(TENANT);
        BatchPermMutexEvaluator.PermMutexComputation computation =
            evaluator.compute(List.of(entry(VIEW_OP), entry(UPDATE_OP)));

        assertEquals(2, computation.filtered().size(), "空规则：条目原样保留");
        assertTrue(computation.triggeredRuleIds().isEmpty());
    }
}
