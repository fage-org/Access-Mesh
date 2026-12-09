package cn.ac.fage.accessmesh.access.grant.service.domain;

import cn.ac.fage.accessmesh.access.engine.kernel.OperationCatalog;
import cn.ac.fage.accessmesh.access.engine.kernel.OperationDefinition;
import cn.ac.fage.accessmesh.access.grant.service.domain.AutoGrantDerivation.DependencyEdge;
import cn.ac.fage.accessmesh.access.grant.service.domain.AutoGrantDerivation.Fact;
import cn.ac.fage.accessmesh.access.grant.service.domain.AutoGrantDerivation.Result;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 自动授权共享推导核心单测（T-PERM-072，用例对照设计 §6.3.1「推导与撤销的可检验预期」全表）。
 * <p>
 * 约定：资源 ID 101/102/103/104/105（A/B/C/D/X），类型值 910；操作 ID VIEW=1、READ=2、WRITE=4、
 * EXPORT=8、MANAGE=16（覆盖关系经蕴含边表达，T-ACCESS-172）；条件身份 C1=11L、C2=12L。
 * </p>
 */
class AutoGrantDerivationTest {

    private final AutoGrantDerivation derivation = new AutoGrantDerivation();

    private static final long A = 101L;
    private static final long B = 102L;
    private static final long C = 103L;
    private static final long D = 104L;
    private static final long X = 105L;
    private static final long VIEW = 1L;
    private static final long READ = 2L;
    private static final long WRITE = 4L;
    private static final long EXPORT = 8L;
    private static final long MANAGE = 16L;
    private static final Long C1 = 11L;
    private static final Long C2 = 12L;

    private static Fact fact(long resource, long operation, Long condition) {
        return new Fact(resource, operation, condition);
    }

    private static DependencyEdge edge(long source, long target, Long trigger, long required) {
        return new DependencyEdge(source, target, trigger, required);
    }

    /** 操作定义（类型 910）；impliedIds 为它直接覆盖的操作 ID。 */
    private static OperationDefinition op(long id, String code, Long... impliedIds) {
        return new OperationDefinition(id, 910, code, code, 1L, null, null, null, null, null, null, 0L,
            Set.copyOf(Arrays.asList(impliedIds)));
    }

    /** 互不覆盖的四个操作（无蕴含边）。 */
    private static Map<Integer, OperationCatalog> flatCatalog() {
        return OperationCatalog.byType(List.of(op(VIEW, "VIEW"), op(READ, "READ"), op(WRITE, "WRITE"), op(EXPORT, "EXPORT")));
    }

    private static final Map<Long, Integer> TYPES = Map.of(
        A, 910, B, 910, C, 910, D, 910, X, 910, 999L, 910);

    /** 共享索引形态与便捷形态同图同结果：prepareGraph 复用只省索引构建、不改推导语义。 */
    @Test
    void shouldYieldIdenticalResultViaPreparedGraph() {
        List<DependencyEdge> edges = List.of(
            edge(A, B, VIEW, READ),
            edge(B, C, READ, READ),
            edge(B, C, READ, WRITE),
            edge(D, B, VIEW, READ));
        List<Fact> seeds = List.of(fact(A, VIEW, C1), fact(A, VIEW, null));

        Result direct = derivation.derive(seeds, TYPES, edges, flatCatalog(), List.of());
        Result prepared = derivation.derive(seeds, TYPES, derivation.prepareGraph(edges, flatCatalog(), List.of()));

        assertThat(prepared.desiredFacts()).isEqualTo(direct.desiredFacts());
        assertThat(prepared.directPredecessors()).isEqualTo(direct.directPredecessors());
    }

    /** §6.3.1 行 1：菱形图——条件变体与无条件变体各自闭包，全部四事实推导。 */
    @Test
    void shouldDeriveFullClosureWithConditionAndNullVariants_diamondGraph() {
        List<DependencyEdge> edges = List.of(
            edge(A, B, VIEW, READ),
            edge(B, C, READ, VIEW),
            edge(D, B, VIEW, READ));

        Result result = derivation.derive(
            List.of(fact(A, VIEW, C1), fact(D, VIEW, null)),
            TYPES, edges, flatCatalog(), List.of());

        assertThat(result.desiredFacts()).containsExactlyInAnyOrder(
            fact(B, READ, C1), fact(C, VIEW, C1), fact(B, READ, null), fact(C, VIEW, null));
    }

    /** §6.3.1 行 2：共享来源——同一事实一条，两条直接支持边都可回溯。 */
    @Test
    void shouldKeepSingleFactWithBothDirectPredecessors_sharedSources() {
        List<DependencyEdge> edges = List.of(
            edge(A, B, VIEW, READ),
            edge(D, B, VIEW, READ));

        Result result = derivation.derive(
            List.of(fact(A, VIEW, C1), fact(D, VIEW, C1)),
            TYPES, edges, flatCatalog(), List.of());

        assertThat(result.desiredFacts()).containsExactly(fact(B, READ, C1));
        assertThat(result.directPredecessors().get(fact(B, READ, C1)))
            .containsExactlyInAnyOrder(fact(A, VIEW, C1), fact(D, VIEW, C1));
    }

    /** §6.3.1 行 3：不同条件身份（表达式相同）必须保留两条事实。 */
    @Test
    void shouldKeepDistinctConditionIdentities_whenExpressionsEqual() {
        List<DependencyEdge> edges = List.of(
            edge(A, B, VIEW, READ),
            edge(D, B, VIEW, READ));

        Result result = derivation.derive(
            List.of(fact(A, VIEW, C1), fact(D, VIEW, C2)),
            TYPES, edges, flatCatalog(), List.of());

        assertThat(result.desiredFacts()).containsExactlyInAnyOrder(fact(B, READ, C1), fact(B, READ, C2));
    }

    /** §6.3.1 行 4：不得从同资源的无条件 VIEW 借用 NONE——只有 EXPORT/C1 派生。 */
    @Test
    void shouldNotBorrowUnconditionalVariantFromOtherOperation() {
        List<DependencyEdge> edges = List.of(edge(A, B, EXPORT, READ));

        Result result = derivation.derive(
            List.of(fact(A, VIEW, null), fact(A, EXPORT, C1)),
            TYPES, edges, flatCatalog(), List.of());

        assertThat(result.desiredFacts()).containsExactly(fact(B, READ, C1));
    }

    /** §6.3.1 行 5：推导出与 MANUAL 种子同键的事实时 AUTO 事实仍在 desired（AUTO/MANUAL 并列形态）。 */
    @Test
    void shouldKeepDerivedFactAlongsideManualSeed_sameFactKey() {
        List<DependencyEdge> edges = List.of(edge(X, A, VIEW, VIEW));

        Result result = derivation.derive(
            List.of(fact(X, VIEW, C1), fact(A, VIEW, C1)),
            TYPES, edges, flatCatalog(), List.of());

        assertThat(result.desiredFacts()).containsExactly(fact(A, VIEW, C1));
        assertThat(result.directPredecessors().get(fact(A, VIEW, C1)))
            .containsExactly(fact(X, VIEW, C1));
    }

    /** 撤 D 后（种子只剩 A）：中间事实 B 仍继续向 C 传播，不因来源减少而断链。 */
    @Test
    void shouldContinuePropagationThroughIntermediateFacts_afterSharedSourceRemoved() {
        List<DependencyEdge> edges = List.of(
            edge(A, B, VIEW, READ),
            edge(B, C, READ, VIEW));

        Result result = derivation.derive(
            List.of(fact(A, VIEW, C1)),
            TYPES, edges, flatCatalog(), List.of());

        assertThat(result.desiredFacts()).containsExactlyInAnyOrder(fact(B, READ, C1), fact(C, VIEW, C1));
    }

    /** NULL 触发=任意有效操作；目标操作按每条目标操作一行的边展开为多条事实、条件直传。 */
    @Test
    void shouldTriggerOnAnyOperationAndExpandPerRequiredOperation_whenSourceOperationNull() {
        List<DependencyEdge> edges = List.of(edge(A, B, null, READ), edge(A, B, null, WRITE));

        Result result = derivation.derive(
            List.of(fact(A, EXPORT, C2)),
            TYPES, edges, flatCatalog(), List.of());

        assertThat(result.desiredFacts()).containsExactlyInAnyOrder(fact(B, READ, C2), fact(B, WRITE, C2));
    }

    /** 覆盖触发：EXPORT 覆盖 VIEW 时，持有 EXPORT 命中以 VIEW 为触发条件的边。 */
    @Test
    void shouldTriggerViaCoveredOperation() {
        List<DependencyEdge> edges = List.of(edge(A, B, VIEW, READ));

        Result result = derivation.derive(
            List.of(fact(A, EXPORT, C1)),
            TYPES, edges, OperationCatalog.byType(List.of(op(VIEW, "VIEW"), op(EXPORT, "EXPORT", VIEW), op(READ, "READ"))),
            List.of());

        assertThat(result.desiredFacts()).containsExactly(fact(B, READ, C1));
    }

    /** DAG 传递覆盖触发：MANAGE → EXPORT → VIEW，持有 MANAGE 即命中 VIEW 触发边（非传递覆盖下不命中）。 */
    @Test
    void shouldTriggerViaTransitiveCoverage_whenOperationImpliesTriggerThroughChain() {
        List<DependencyEdge> edges = List.of(edge(A, B, VIEW, READ));

        Result result = derivation.derive(
            List.of(fact(A, MANAGE, C1)),
            TYPES, edges, OperationCatalog.byType(List.of(
                op(VIEW, "VIEW"), op(MANAGE, "MANAGE", EXPORT), op(EXPORT, "EXPORT", VIEW), op(READ, "READ"))),
            List.of());

        assertThat(result.desiredFacts()).containsExactly(fact(B, READ, C1));
    }

    /** 触发操作不在持有操作的覆盖集合内（反向：VIEW 不覆盖 EXPORT）时不推导——覆盖不跨操作借用。 */
    @Test
    void shouldNotTrigger_whenTriggerOperationNotCovered() {
        List<DependencyEdge> edges = List.of(edge(A, B, EXPORT, READ));

        Result result = derivation.derive(
            List.of(fact(A, VIEW, null)),
            TYPES, edges, OperationCatalog.byType(List.of(op(EXPORT, "EXPORT", VIEW), op(VIEW, "VIEW"), op(READ, "READ"))),
            List.of());

        assertThat(result.desiredFacts()).isEmpty();
    }

    /** 操作定义缺失（防御面）回退同操作精确匹配，不放大覆盖。 */
    @Test
    void shouldFallBackToExactOperation_whenOperationDefinitionMissing() {
        List<DependencyEdge> edges = List.of(edge(999L, B, EXPORT, READ));

        Result result = derivation.derive(
            List.of(fact(999L, EXPORT, C1), fact(999L, VIEW, C1)),
            TYPES, edges, OperationCatalog.byType(List.of(op(VIEW, "VIEW"), op(READ, "READ"))), List.of());

        // EXPORT 不在目录内：按同操作精确匹配命中触发边；目录内的 VIEW 不覆盖 EXPORT（触发操作不在目录，也不放大）
        assertThat(result.desiredFacts()).containsExactly(fact(B, READ, C1));
    }

    /** 停用资源暂停作为传播节点：其上的种子不沿出边传播。 */
    @Test
    void shouldPausePropagation_whenSeedResourceIsDisabled() {
        List<DependencyEdge> edges = List.of(edge(A, B, VIEW, READ), edge(B, C, READ, VIEW));

        Result result = derivation.derive(
            List.of(fact(A, VIEW, C1)), TYPES, edges, flatCatalog(), List.of(A));

        assertThat(result.desiredFacts()).isEmpty();
    }

    /** 停用资源暂停作为传播节点：指向它的边被跳过，下游不因经过它而得到事实；其余路径照常传播。 */
    @Test
    void shouldSkipEdgesIntoDisabledResource_andKeepOtherPaths() {
        List<DependencyEdge> edges = List.of(edge(A, B, VIEW, READ), edge(B, C, READ, VIEW), edge(A, D, VIEW, READ));

        Result result = derivation.derive(
            List.of(fact(A, VIEW, C1)), TYPES, edges, flatCatalog(), List.of(B));

        assertThat(result.desiredFacts()).containsExactly(fact(D, READ, C1));
    }

    /** 同一张预构建图在暂停集合下可复用：不同角色逐个推导结果一致。 */
    @Test
    void shouldReusePreparedGraphAcrossRoles() {
        List<DependencyEdge> edges = List.of(edge(A, B, VIEW, READ));
        var graph = derivation.prepareGraph(edges, flatCatalog(), List.of());

        Result first = derivation.derive(List.of(fact(A, VIEW, C1)), TYPES, graph);
        Result second = derivation.derive(List.of(fact(D, VIEW, C2)), TYPES, graph);

        assertThat(first.desiredFacts()).containsExactly(fact(B, READ, C1));
        assertThat(second.desiredFacts()).isEmpty();
    }

    /** 空图 / 无种子：desired 为空（物化器据此短路）。 */
    @Test
    void shouldReturnEmptyDesired_whenGraphOrSeedsEmpty() {
        assertThat(derivation.derive(List.of(fact(A, VIEW, C1)), TYPES, List.of(), flatCatalog(), List.of())
            .desiredFacts()).isEmpty();
        assertThat(derivation.derive(List.of(), TYPES,
                List.of(edge(A, B, VIEW, READ)), flatCatalog(), List.of())
            .desiredFacts()).isEmpty();
    }
}
