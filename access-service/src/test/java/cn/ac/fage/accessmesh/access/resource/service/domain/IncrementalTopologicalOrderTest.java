package cn.ac.fage.accessmesh.access.resource.service.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T-ACCESS-172：资源依赖图增量拓扑序判环（重构方案 §5.3）。
 * <p>
 * 判定结果以朴素可达性为参照做随机差分：对任意有序对，{@code wouldFormCycle(from, to)} 必须等于
 * 「参照图中 to 可达 from」。拓扑序不变量一旦被重排破坏，只会表现为后续判定走序关系短路而
 * 放过真环（假阴性），因此差分在每个随机图收尾时对全部有序对核对。
 * </p>
 */
class IncrementalTopologicalOrderTest {

    @Test
    @DisplayName("区间内存在「祖先 → 未触及节点」边：重排后祖先仍排在未触及节点之前，后续判定不放过真环")
    void shouldKeepAncestorsBeforeUntouchedNodesWhenReordering() {
        IncrementalTopologicalOrder order = IncrementalTopologicalOrder.of(Map.of());
        // 序键顺序 T < D < X < Y < F；边 T→D、X→Y、X→F（T 不可达 F）
        assertTrue(order.add(10L, 11L));   // T → D
        assertTrue(order.add(20L, 30L));   // X → Y
        assertTrue(order.add(20L, 40L));   // X → F
        // F → T：F 的序键大于 T，触发区间重排。X 是 F 的祖先，Y 与 D 是未触及节点，T/D 是 T 的后代
        assertTrue(order.add(40L, 10L));

        // X→Y 要求 X 排在 Y 之前：若重排把未触及节点排到祖先之前（旧序「未触及 → 祖先 → 后代」），
        // X 的序键会大于 Y，下面两条判定走序关系短路，真环被放过
        assertTrue(order.wouldFormCycle(30L, 20L), "Y→X 与既有 X→Y 成环");
        assertFalse(order.add(30L, 20L));
        // 非环边照常接受：Y→F 不成环（F→T→D，T/D 均不到达 Y）
        assertFalse(order.wouldFormCycle(30L, 40L));
        assertTrue(order.add(30L, 40L));
        assertTrue(order.wouldFormCycle(11L, 30L), "D→Y 与既有 Y→F→T→D 成环");
        assertTrue(order.wouldFormCycle(11L, 20L), "D→X 与既有 X→Y→F→T→D 成环");
        assertFalse(order.wouldFormCycle(20L, 10L), "T 不到达 X：X→T 不成环");
        assertTrue(order.add(20L, 10L));
        // 终态边集：X→Y、X→F、X→T、Y→F、F→T、T→D——任意回指边均成环
        assertTrue(order.wouldFormCycle(10L, 20L), "T→X 与既有 X→T 成环");
        assertTrue(order.wouldFormCycle(10L, 30L), "T→Y：Y→F→T 成环");
        assertFalse(order.add(10L, 30L));
        assertFalse(order.add(10L, 20L));
        assertTrue(order.wouldFormCycle(11L, 20L));
    }

    @Test
    @DisplayName("随机图差分：逐边判定与朴素可达性一致（含存量图构造后的全对核对）")
    void shouldMatchReferenceReachabilityOnRandomGraphs() {
        for (int seed = 1; seed <= 120; seed++) {
            Random random = new Random(seed);
            int nodes = 12 + random.nextInt(40);
            List<Set<Long>> reference = new ArrayList<>();
            for (int node = 0; node < nodes; node++) reference.add(new LinkedHashSet<>());

            // 存量图：按随机序接受的边构成 DAG，再以打乱的邻接表构造拓扑序实例
            for (int attempt = 0; attempt < nodes; attempt++) {
                long from = random.nextInt(nodes), to = random.nextInt(nodes);
                if (from != to && !reaches(reference, to, from)) reference.get((int) from).add(to);
            }
            Map<Long, Set<Long>> retained = new LinkedHashMap<>();
            List<Integer> sources = new ArrayList<>();
            for (int node = 0; node < nodes; node++) sources.add(node);
            Collections.shuffle(sources, random);
            for (int source : sources) {
                if (!reference.get(source).isEmpty()) retained.put((long) source, new LinkedHashSet<>(reference.get(source)));
            }
            IncrementalTopologicalOrder order = IncrementalTopologicalOrder.of(retained);
            assertAgreesWithReference(order, reference, nodes, "seed=" + seed + " after init");

            for (int attempt = 0; attempt < 4 * nodes; attempt++) {
                long from = random.nextInt(nodes), to = random.nextInt(nodes);
                boolean cycle = from == to || reaches(reference, to, from);
                String context = "seed=" + seed + " attempt=" + attempt + " edge=" + from + "->" + to;
                assertEquals(cycle, order.wouldFormCycle(from, to), "wouldFormCycle " + context);
                assertEquals(!cycle, order.add(from, to), "add " + context);
                if (!cycle) reference.get((int) from).add(to);
            }
            assertAgreesWithReference(order, reference, nodes, "seed=" + seed + " final");
        }
    }

    @Test
    @DisplayName("存量图自身成环（脏数据）：不存在拓扑序，判定退化为无界搜索但结果仍精确")
    void shouldStayExactWhenInitialGraphAlreadyHasCycle() {
        Map<Long, Set<Long>> cyclic = new LinkedHashMap<>();
        cyclic.put(1L, new LinkedHashSet<>(List.of(2L)));
        cyclic.put(2L, new LinkedHashSet<>(List.of(3L)));
        cyclic.put(3L, new LinkedHashSet<>(List.of(1L)));
        IncrementalTopologicalOrder order = IncrementalTopologicalOrder.of(cyclic);

        assertTrue(order.wouldFormCycle(3L, 2L), "3→2 与既有 2→3 成环");
        assertFalse(order.wouldFormCycle(2L, 4L));
        assertTrue(order.add(2L, 4L));
        assertTrue(order.add(4L, 5L));
        assertTrue(order.wouldFormCycle(5L, 4L), "5→4 与既有 4→5 成环");
        assertTrue(order.wouldFormCycle(5L, 1L), "1→2→4→5：5→1 成环");
        assertTrue(order.wouldFormCycle(4L, 1L), "1→2→4：4→1 成环");
        assertFalse(order.add(4L, 1L));
        assertTrue(order.add(5L, 6L));
        assertTrue(order.wouldFormCycle(6L, 3L), "3→1→2→4→5→6：6→3 成环");
        assertTrue(order.wouldFormCycle(6L, 1L), "1→…→6：6→1 成环");
        assertFalse(order.wouldFormCycle(1L, 6L), "6 不到达 1：1→6 不成环");
        assertTrue(order.add(1L, 6L));
        assertTrue(order.wouldFormCycle(6L, 5L), "1→6 接入后：5→4→2→3→1→6，6→5 成环");
        assertFalse(order.add(6L, 5L));
        assertTrue(order.wouldFormCycle(6L, 1L), "6→1 与既有 1→6 成环");
        assertFalse(order.add(6L, 1L));
    }

    @Test
    @DisplayName("存量图含自环即视为无拓扑序；追加边自环恒拒绝")
    void shouldRejectSelfLoops() {
        Map<Long, Set<Long>> selfLoop = new LinkedHashMap<>();
        selfLoop.put(7L, new LinkedHashSet<>(List.of(7L)));
        IncrementalTopologicalOrder order = IncrementalTopologicalOrder.of(selfLoop);

        assertTrue(order.wouldFormCycle(7L, 7L));
        assertFalse(order.add(7L, 7L));
        assertTrue(order.add(7L, 8L));
        assertFalse(order.wouldFormCycle(8L, 9L));

        IncrementalTopologicalOrder empty = IncrementalTopologicalOrder.of(Map.of());
        assertFalse(empty.add(1L, 1L));
        assertTrue(empty.wouldFormCycle(1L, 1L));
    }

    @Test
    @DisplayName("长链：全程显式栈不递归，闭合链尾→链头的边被判定成环")
    void shouldHandleLongChainWithoutRecursion() {
        int length = 200_000;
        Map<Long, Set<Long>> chain = new HashMap<>();
        for (int node = 0; node < length - 1; node++) {
            chain.put((long) node, new LinkedHashSet<>(List.of((long) node + 1)));
        }
        IncrementalTopologicalOrder order = IncrementalTopologicalOrder.of(chain);

        assertTrue(order.wouldFormCycle((long) length - 1, 0L), "链尾→链头闭合整条链");
        assertFalse(order.add((long) length - 1, 0L));
        // 链头→链尾：序关系已满足，不经搜索直接接受
        assertTrue(order.add(0L, (long) length - 1));
        assertTrue(order.wouldFormCycle((long) length / 2, 0L), "中段→链头：链头直连链尾后成环");
        assertFalse(order.wouldFormCycle(0L, (long) length / 2), "链头→中段不成环");
    }

    @Test
    @DisplayName("同一目标前连续插入新源节点：中点间距耗尽后整体重编号，判定仍精确")
    void shouldRenumberWhenInsertionGapIsExhausted() {
        IncrementalTopologicalOrder order = IncrementalTopologicalOrder.of(Map.of());

        assertTrue(order.add(1L, 1_000L));
        // 间距 2^32 每次插入折半，第 33 次插入前耗尽，必须整体重编号
        for (int source = 2; source <= 66; source++) {
            assertTrue(order.add((long) source, 1_000L), "source=" + source);
        }

        for (int source = 1; source <= 66; source++) {
            assertTrue(order.wouldFormCycle(1_000L, (long) source), "1_000→" + source + " 与既有边成环");
            assertFalse(order.wouldFormCycle((long) source, 1_000L), "source=" + source + "→1_000 不成环");
        }
        assertFalse(order.wouldFormCycle(2L, 1L));
        assertTrue(order.add(2L, 1L));
        assertTrue(order.wouldFormCycle(1L, 2L), "1→2 与既有 2→1 成环");
        assertTrue(order.wouldFormCycle(1_000L, 2L));
        assertFalse(order.wouldFormCycle(3L, 1L));
        assertTrue(order.add(3L, 1L));
        assertTrue(order.wouldFormCycle(1L, 3L));
        assertTrue(order.wouldFormCycle(1_000L, 3L), "3→1→1_000");
    }

    /** 全对核对：实例对每个有序对的判定必须等于参照可达性（参照含自可达，即自环恒成环）。 */
    private static void assertAgreesWithReference(IncrementalTopologicalOrder order, List<Set<Long>> reference,
                                                  int nodes, String context) {
        for (long from = 0; from < nodes; from++) {
            for (long to = 0; to < nodes; to++) {
                boolean expected = from == to || reaches(reference, to, from);
                assertEquals(expected, order.wouldFormCycle(from, to),
                    "wouldFormCycle(" + from + "," + to + ") " + context);
            }
        }
    }

    /** 参照可达性：from 沿邻接表是否到达 to（朴素迭代遍历，与被测实现无共享逻辑）。 */
    private static boolean reaches(List<Set<Long>> adjacency, long from, long to) {
        Deque<Long> pending = new ArrayDeque<>();
        Set<Long> seen = new HashSet<>();
        pending.push(from);
        seen.add(from);
        while (!pending.isEmpty()) {
            long current = pending.pop();
            for (long next : adjacency.get((int) current)) {
                if (next == to) return true;
                if (seen.add(next)) pending.push(next);
            }
        }
        return false;
    }
}
