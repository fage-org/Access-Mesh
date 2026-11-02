package cn.ac.fage.accessmesh.access.engine.query;

import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThatCode;

/** T-PERM-115：内部计算预算退役为观测线（跨越只记录触发不拒绝）；上下文/快照保留边界继续硬拒绝。 */
class EngineLimitsTest {
    @Test
    void should_includeSharedParentSelectionsInInputObservation() {
        var parent = new ParentRequirement("REPORT", new ByEntityId(1), Set.of("VIEW", "UPDATE"));
        var selection = new TargetSet(List.of(new TargetClause(new TypeOperation("REPORT", "VIEW"), new ByEntityId(2))),
            Inheritance.SELF, TypeFallback.ALLOW, parent);
        var request = new QueryRequest(1, new Roles(Set.of(1L)), CallerContext.of(null), ReadOptions.defaults(),
            List.of(QueryItem.decision("child", selection, OutputSpec.minimal())));
        var limits = new EngineLimits(2, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, Duration.ZERO);
        var budget = limits.openBudget(System::nanoTime);
        assertThatCode(() -> budget.input(request)).doesNotThrowAnyException();
        var summary = budget.summary();
        assertThat(summary.items()).isEqualTo(1);
        // clause 1 + 父要求 2（共享父输入只计一次）= 3，跨过观测线 2 只触发不拒绝
        assertThat(summary.selections()).isEqualTo(3);
        assertThat(summary.triggered()).containsExactly(EngineLimits.Kind.ITEMS);
    }

    @Test
    void should_recordDeadlineOnceAsObservationWithoutResetting() {
        AtomicLong ticks = new AtomicLong(100);
        var budget = limits(0, 0, 0, 0, 0, 0, Duration.ofNanos(10)).openBudget(ticks::get);
        ticks.set(109);
        budget.checkpoint();
        assertThat(budget.summary().triggered()).isEmpty();
        ticks.set(110);
        assertThatCode(budget::checkpoint).doesNotThrowAnyException();
        assertThat(budget.summary().triggered()).containsExactly(EngineLimits.Kind.DEADLINE);
    }

    @Test
    void should_reachConfiguredDepthFailureInsteadOfOverflowingDuringContextCopy() {
        Object nested = "value";
        for (int depth = 0; depth < 10000; depth++) nested = Map.of("child", nested);
        var context = new CallerContext(null, Map.of("deep", nested));
        var request = new QueryRequest(1, new Roles(Set.of(1L)), context, ReadOptions.defaults(), List.of());
        assertThatThrownBy(() -> limits(0, 0, 0, 32, 0, 0, Duration.ZERO).openBudget(System::nanoTime).input(request))
            .isInstanceOf(QueryBudgetExceededException.class).hasMessageContaining("CONTEXT_DEPTH");
    }

    @Test
    void should_countCandidatePairsAcrossItemsAndResetBetweenExecutions() {
        var limits = limits(0, 0, 3, 0, 0, 0, Duration.ZERO);
        var budget = limits.openBudget(System::nanoTime);
        budget.candidates(2);
        budget.candidates(1);
        assertThatCode(() -> budget.candidates(1)).doesNotThrowAnyException();
        var summary = budget.summary();
        assertThat(summary.candidates()).isEqualTo(4);
        assertThat(summary.triggered()).containsExactly(EngineLimits.Kind.CANDIDATE_PAIRS);
        assertThat(limits.openBudget(System::nanoTime).summary().triggered()).isEmpty();
    }

    @Test
    void should_observeRowsAndClosureAtTheirOwnThresholdsWithoutTruncation() {
        var budget = limits(2, 3, 0, 0, 0, 0, Duration.ZERO).openBudget(System::nanoTime);
        budget.grants(2);
        budget.closures(3);
        assertThatCode(() -> budget.grants(1)).doesNotThrowAnyException();
        assertThatCode(() -> budget.closures(1)).doesNotThrowAnyException();
        var summary = budget.summary();
        assertThat(summary.grants()).isEqualTo(3);
        assertThat(summary.closures()).isEqualTo(4);
        assertThat(summary.triggered()).containsExactlyInAnyOrder(EngineLimits.Kind.GRANT_ROWS, EngineLimits.Kind.CLOSURE_ENTRIES);
    }

    @Test
    void should_limitNestedContextUsingStructureRatherThanObjectAllocation() {
        var context = new CallerContext(null, Map.of("report", Map.of("region", List.of("east"))));
        var request = new QueryRequest(1, new Roles(Set.of(1L)), context, ReadOptions.defaults(), List.of());
        assertThatThrownBy(() -> limits(0, 0, 0, 2, 0, 0, Duration.ZERO)
            .openBudget(System::nanoTime).input(request)).hasMessageContaining("CONTEXT_DEPTH");
        assertThatThrownBy(() -> limits(0, 0, 0, 0, 2, 0, Duration.ZERO)
            .openBudget(System::nanoTime).input(request)).hasMessageContaining("CONTEXT_NODES");
        assertThatThrownBy(() -> limits(0, 0, 0, 0, 0, 3, Duration.ZERO)
            .openBudget(System::nanoTime).input(request)).hasMessageContaining("CONTEXT_CHARACTERS");
    }

    @Test
    void should_rejectNegativeLimitsAtConfigurationTime() {
        assertThatThrownBy(() -> limits(-1, 0, 0, 0, 0, 0, Duration.ZERO))
            .isInstanceOf(IllegalArgumentException.class);
    }

    private static EngineLimits limits(long grants, long closures, long candidates, int depth,
                                       long nodes, long characters, Duration timeout) {
        return new EngineLimits(0, grants, closures, candidates, 0, depth, nodes, characters, 0, 0, 0, timeout);
    }
}
