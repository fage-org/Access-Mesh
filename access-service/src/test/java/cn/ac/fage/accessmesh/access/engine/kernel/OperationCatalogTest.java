package cn.ac.fage.accessmesh.access.engine.kernel;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static cn.ac.fage.accessmesh.access.engine.kernel.CatalogFixture.definition;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 操作目录蕴含闭包回归锁（T-ACCESS-172）：操作覆盖沿蕴含 DAG 传递（取代位掩码继承掩码），
 * 正反两个查询方向口径一致；目录外目标与跨类型出边不参与闭包；坏数据成环时遍历仍终止。
 */
class OperationCatalogTest {

    @Test
    void shouldCoverTransitivelyAlongImplicationEdges() {
        // MANAGE 覆盖 UPDATE、DELETE；UPDATE/DELETE 均覆盖 VIEW；EXPORT 只覆盖 VIEW
        OperationCatalog catalog = OperationCatalog.of(1, List.of(
            definition(11, 1, "VIEW"),
            definition(12, 1, "UPDATE", 11L),
            definition(13, 1, "DELETE", 11L),
            definition(14, 1, "MANAGE", 12L, 13L),
            definition(15, 1, "EXPORT", 11L)));

        assertThat(catalog.covers(14L, 11L)).isTrue();
        assertThat(catalog.covers(14L, 12L)).isTrue();
        assertThat(catalog.covers(14L, 14L)).isTrue();
        // 兄弟操作不互相覆盖，覆盖方向不可逆
        assertThat(catalog.covers(12L, 13L)).isFalse();
        assertThat(catalog.covers(11L, 12L)).isFalse();
        assertThat(catalog.covers(14L, 15L)).isFalse();
        // 未知操作（已下线/他类型）不覆盖任何操作
        assertThat(catalog.covers(14L, 99L)).isFalse();
        assertThat(catalog.covers(99L, 11L)).isFalse();

        // 自身在前，其余按目录装载顺序；covering 与 covers 互为反向
        assertThat(catalog.covers().get(14L)).containsExactly(14L, 11L, 12L, 13L);
        assertThat(catalog.covering(11L)).containsExactly(11L, 12L, 13L, 14L, 15L);
        assertThat(catalog.covering(14L)).containsExactly(14L);
        assertThat(catalog.covering(99L)).isEmpty();
    }

    @Test
    void shouldCoverEveryNodeReachableThroughLongChains() {
        OperationCatalog catalog = OperationCatalog.of(1, List.of(
            definition(21, 1, "A", 22L),
            definition(22, 1, "B", 23L),
            definition(23, 1, "C", 24L),
            definition(24, 1, "D")));

        assertThat(catalog.covers().get(21L)).containsExactly(21L, 22L, 23L, 24L);
        assertThat(catalog.covers().get(23L)).containsExactly(23L, 24L);
        assertThat(catalog.covering(24L)).containsExactly(24L, 21L, 22L, 23L);
    }

    @Test
    void shouldIgnoreEdgesWhoseTargetIsOutsideTheSameTypeCatalog() {
        // 类型 3 的 A 出边指向未定义操作 99 与类型 4 的操作 X；B → A 为同类型边
        Map<Integer, OperationCatalog> catalogs = OperationCatalog.byType(List.of(
            definition(31, 3, "A", 99L, 41L),
            definition(32, 3, "B", 31L),
            definition(41, 4, "X")));

        assertThat(catalogs.keySet()).containsExactly(3, 4);
        OperationCatalog type3 = catalogs.get(3);
        assertThat(type3.covers(31L, 41L)).isFalse();
        assertThat(type3.covers(31L, 99L)).isFalse();
        assertThat(type3.covers().get(31L)).containsExactly(31L);
        assertThat(type3.covers(32L, 31L)).isTrue();
        assertThat(catalogs.get(4).covering(41L)).containsExactly(41L);
    }

    @Test
    void shouldTerminateOnCyclicEdgeData() {
        // 写入口禁环保证库内不成环；此处只锁坏数据下闭包遍历不悬挂、结论自洽
        Map<Long, Set<Long>> cyclic = Map.of(61L, Set.of(62L), 62L, Set.of(63L), 63L, Set.of(61L));
        OperationCatalog catalog = OperationCatalog.of(1, List.of(
            definition(61, 1, "A", 62L),
            definition(62, 1, "B", 63L),
            definition(63, 1, "C", 61L)));

        assertThat(OperationCatalog.reachable(cyclic, 61L)).containsExactlyInAnyOrder(62L, 63L);
        assertThat(OperationCatalog.reachable(Map.of(), 61L)).isEmpty();
        assertThat(catalog.covers(61L, 63L)).isTrue();
        assertThat(catalog.covering(61L)).containsExactlyInAnyOrder(61L, 62L, 63L);
    }

    @Test
    void shouldDetectCyclesFormedByAppendingOneEdge() {
        // 既有边 A → B → C
        Map<Long, Set<Long>> edges = Map.of(1L, Set.of(2L), 2L, Set.of(3L));

        assertThat(OperationCatalog.wouldFormCycle(edges, 1L, 1L)).isTrue();
        assertThat(OperationCatalog.wouldFormCycle(edges, 2L, 1L)).isTrue();
        assertThat(OperationCatalog.wouldFormCycle(edges, 3L, 1L)).isTrue();
        assertThat(OperationCatalog.wouldFormCycle(edges, 3L, 2L)).isTrue();
        // 传递可达的冗余边与新节点入边合法
        assertThat(OperationCatalog.wouldFormCycle(edges, 1L, 3L)).isFalse();
        assertThat(OperationCatalog.wouldFormCycle(edges, 4L, 1L)).isFalse();
        assertThat(OperationCatalog.wouldFormCycle(edges, 3L, 4L)).isFalse();
    }

    @Test
    void shouldTreatMissingImplicationSetAsNoOutgoingEdges() {
        OperationDefinition bare = new OperationDefinition(71L, 1, "A", "A", 1L, null, null, null, null, null, null,
            0L, null);

        assertThat(bare.impliedOperationIds()).isEmpty();
        OperationCatalog catalog = OperationCatalog.of(1, List.of(bare));
        assertThat(catalog.covers(71L, 71L)).isTrue();
        assertThat(catalog.covering(71L)).containsExactly(71L);
        assertThat(OperationCatalog.empty(1).covers(71L, 71L)).isFalse();
        assertThat(OperationCatalog.empty(1).covering(71L)).isEmpty();
    }

    @Test
    void shouldExposeImmutableCollections() {
        OperationCatalog catalog = OperationCatalog.of(1, List.of(definition(81, 1, "A")));

        assertThatThrownBy(() -> catalog.covers().put(82L, Set.of()))
            .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> catalog.coveredBy().put(82L, Set.of()))
            .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> catalog.operations().put(82L, definition(82, 1, "B")))
            .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> catalog.covering(81L).add(82L))
            .isInstanceOf(UnsupportedOperationException.class);
    }
}
