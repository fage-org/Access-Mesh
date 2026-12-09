package cn.ac.fage.accessmesh.access.engine.query;

import cn.ac.fage.accessmesh.access.engine.executor.DecisionBatchResult;
import cn.ac.fage.accessmesh.access.engine.executor.DecisionExecutor;
import cn.ac.fage.accessmesh.access.engine.executor.DecisionOutcome;
import cn.ac.fage.accessmesh.access.engine.executor.DecisionRequest;
import cn.ac.fage.accessmesh.access.engine.executor.DecisionTarget;
import cn.ac.fage.accessmesh.access.engine.kernel.ByCode;
import cn.ac.fage.accessmesh.access.engine.kernel.ByEntityId;
import cn.ac.fage.accessmesh.access.engine.kernel.DenyReason;
import cn.ac.fage.accessmesh.access.engine.kernel.QueryValidationException;
import cn.ac.fage.accessmesh.access.engine.kernel.TargetClause;
import cn.ac.fage.accessmesh.access.engine.kernel.TypeOperation;
import cn.ac.fage.accessmesh.access.engine.kernel.User;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 判定面薄门面测试（T-PERM-089）：四方法 → 判定请求形状与结果投影；
 * 容器轨语义（fail-closed/继承/scopeAll 先行）由 characterization PgIT 经真实 Bean 锁钉。
 */
@ExtendWith(MockitoExtension.class)
class QueryGateTest {

    private static final long TENANT = 1L;
    private static final long SUBJECT = 501L;
    private static final TypeOperation REPORT_VIEW = new TypeOperation("REPORT", "VIEW");

    @Mock private DecisionExecutor decisions;

    private QueryGate gate() {
        return new QueryGate(decisions);
    }

    @Test
    void hasPermissionByCodeMustUseTypeLevelTargetWhenCodeNull() {
        when(decisions.check(any(DecisionRequest.class))).thenReturn(result(allow("gate")));

        assertThat(gate().hasPermissionByCode(TENANT, SUBJECT, "REPORT", null, "VIEW")).isTrue();

        DecisionRequest request = captured();
        assertThat(request.tenantId()).isEqualTo(TENANT);
        assertThat(request.subject()).isEqualTo(new User(SUBJECT));
        assertThat(request.targets()).containsExactly(DecisionTarget.typeLevel("gate", List.of(REPORT_VIEW)));
    }

    @Test
    void hasPermissionByCodeMustUseSingleClauseInstanceTargetWithAncestorInheritance() {
        when(decisions.check(any(DecisionRequest.class))).thenReturn(result(deny("gate")));

        assertThat(gate().hasPermissionByCode(TENANT, SUBJECT, "REPORT", "r1", "VIEW")).isFalse();

        assertThat(captured().targets()).containsExactly(new DecisionTarget("gate",
            List.of(new TargetClause(REPORT_VIEW, new ByCode("r1", null, null))), true, null, false));
    }

    @Test
    void blankCodeMustNormalizeToTypeLevelAndNotFailStructurally() {
        // 外评 P2（2026-09-27 claude+grok）：空白码不得进 ByCode（结构校验会整单拒绝→500）；
        // 归一类型级＝旧 INSTANCE 不可解析形态的可观测等价（门面无父上下文：scopeAll 放行/否则拒）
        when(decisions.check(any(DecisionRequest.class))).thenReturn(result(allow("gate")));

        assertThat(gate().hasPermissionByCode(TENANT, SUBJECT, "SERVICE", " ", "VIEW")).isTrue();
        assertThat(captured().targets()).containsExactly(
            DecisionTarget.typeLevel("gate", List.of(new TypeOperation("SERVICE", "VIEW"))));
    }

    @Test
    void blankTypeOrOperationCodeMustFailStructurallyWithoutEngineCall() {
        // 空白类型/操作码不是「未知操作」：请求构造即结构错误（C05），不落进权限读取
        assertThatThrownBy(() -> gate().hasPermissionByCode(TENANT, SUBJECT, " ", "r1", "VIEW"))
            .isInstanceOf(QueryValidationException.class);
        assertThatThrownBy(() -> gate().getDeniedResourceCodes(TENANT, SUBJECT, "REPORT", Set.of("r1"), ""))
            .isInstanceOf(QueryValidationException.class);
        assertThatThrownBy(() -> gate().getDeniedEntityIds(TENANT, SUBJECT, "REPORT", Set.of(10L), ""))
            .isInstanceOf(QueryValidationException.class);
        verify(decisions, never()).check(any());
    }

    @Test
    void getDeniedEntityIdsMustJudgeNullAndNonPositiveIdsAsDeniedIndividuallyWithoutSinkingTheBatch() {
        when(decisions.check(any(DecisionRequest.class))).thenReturn(result(allow("10"), deny("20")));
        Set<Long> ids = new LinkedHashSet<>();
        ids.add(10L);
        ids.add(null);
        ids.add(0L);
        ids.add(-5L);
        ids.add(20L);

        Set<Long> denied = gate().getDeniedEntityIds(TENANT, SUBJECT, "RESOURCE", ids, "MANAGE");

        assertThat(denied).containsExactly(null, 0L, -5L, 20L);
        assertThat(captured().targets()).extracting(DecisionTarget::key).containsExactly("10", "20");
    }

    @Test
    void getDeniedMustJudgeBlankCodesAsDeniedIndividuallyWithoutSinkingTheBatch() {
        // 单个退化码不得拖垮同批其他目标（外评 P2）：空白码直接 fail-closed 拒绝，
        // 非空白码照常进引擎；引擎只见非空白目标
        when(decisions.check(any(DecisionRequest.class))).thenReturn(result(allow("r1"), deny("r2")));

        Set<String> denied = gate().getDeniedResourceCodes(TENANT, SUBJECT, "REPORT",
            new LinkedHashSet<>(List.of("r1", " ", "r2", "")), "VIEW");

        // 两种空白串（" " 与 ""）各按原键 fail-closed 拒绝、保持输入序；引擎只见非空白目标
        assertThat(denied).containsExactly(" ", "", "r2");
        assertThat(captured().targets()).extracting(DecisionTarget::key).containsExactly("r1", "r2");
    }

    @Test
    void getDeniedMustReturnEmptyWithoutEngineCallOnNullOrBlankInput() {
        assertThat(gate().getDeniedResourceCodes(TENANT, SUBJECT, "REPORT", null, "VIEW")).isEmpty();
        assertThat(gate().getDeniedResourceCodes(TENANT, SUBJECT, "REPORT", Set.of(), "VIEW")).isEmpty();
        assertThat(gate().getDeniedEntityIds(TENANT, SUBJECT, "RESOURCE", null, "MANAGE")).isEmpty();
        assertThat(gate().getDeniedEntityIds(TENANT, SUBJECT, "RESOURCE", Set.of(), "MANAGE")).isEmpty();
        verify(decisions, never()).check(any());
    }

    @Test
    void getDeniedResourceCodesMustProjectDenyOutcomesBackToInputKeysInOrder() {
        // 独立目标独立判定（一次 check）：r1 允许、r2 拒、r3 拒；重复输入去重、原序回映射
        when(decisions.check(any(DecisionRequest.class))).thenReturn(result(allow("r1"), deny("r2"), deny("r3")));

        Set<String> denied = gate().getDeniedResourceCodes(TENANT, SUBJECT, "REPORT",
            new LinkedHashSet<>(List.of("r1", "r2", "r3", "r2")), "VIEW");

        assertThat(denied).containsExactly("r2", "r3");
        DecisionRequest request = captured();
        assertThat(request.subject()).isEqualTo(new User(SUBJECT));
        assertThat(request.targets()).extracting(DecisionTarget::key).containsExactly("r1", "r2", "r3");
        assertThat(request.targets()).allSatisfy(target -> {
            assertThat(target.typeOnly()).isFalse();
            assertThat(target.inheritAncestors()).as("门面实例目标恒开判定面继承（授父覆盖子）").isTrue();
            assertThat(target.parentContext()).isNull();
            assertThat(target.includeExplain()).isFalse();
        });
    }

    @Test
    void hasPermissionByEntityIdMustUseEntityIdClauseAndTypeLevelWhenNull() {
        when(decisions.check(any(DecisionRequest.class))).thenReturn(result(allow("gate")));

        assertThat(gate().hasPermissionByEntityId(TENANT, SUBJECT, "RESOURCE", 200L, "MANAGE")).isTrue();
        assertThat(captured().targets()).containsExactly(DecisionTarget.target("gate",
            new TypeOperation("RESOURCE", "MANAGE"), new ByEntityId(200L), true));

        assertThat(gate().hasPermissionByEntityId(TENANT, SUBJECT, "RESOURCE", null, "VIEW")).isTrue();
        assertThat(captured().targets()).containsExactly(
            DecisionTarget.typeLevel("gate", List.of(new TypeOperation("RESOURCE", "VIEW"))));
    }

    @Test
    void getDeniedEntityIdsMustProjectDenyOutcomesBackToInputIds() {
        when(decisions.check(any(DecisionRequest.class))).thenReturn(result(deny("10"), allow("20")));

        Set<Long> denied = gate().getDeniedEntityIds(TENANT, SUBJECT, "RESOURCE",
            new LinkedHashSet<>(List.of(10L, 20L)), "MANAGE");

        assertThat(denied).containsExactly(10L);
        DecisionRequest request = captured();
        assertThat(request.targets()).extracting(DecisionTarget::key).containsExactly("10", "20");
        assertThat(request.targets().getFirst().clauses().getFirst().resource()).isEqualTo(new ByEntityId(10L));
    }

    private DecisionRequest captured() {
        ArgumentCaptor<DecisionRequest> captor = ArgumentCaptor.forClass(DecisionRequest.class);
        verify(decisions, atLeastOnce()).check(captor.capture());
        return captor.getValue();
    }

    private static DecisionBatchResult result(DecisionOutcome... outcomes) {
        Map<String, DecisionOutcome> byKey = new LinkedHashMap<>();
        for (DecisionOutcome outcome : outcomes) {
            byKey.put(outcome.key(), outcome);
        }
        return new DecisionBatchResult("exec", LocalDateTime.now(), byKey);
    }

    private static DecisionOutcome allow(String key) {
        return new DecisionOutcome(key, true, null, List.of(10L), List.of(101L), false, null);
    }

    private static DecisionOutcome deny(String key) {
        return new DecisionOutcome(key, false, DenyReason.NO_PERMISSION, List.of(), List.of(), false, null);
    }
}
