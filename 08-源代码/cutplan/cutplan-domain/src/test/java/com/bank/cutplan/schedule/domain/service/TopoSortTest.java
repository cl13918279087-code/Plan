package com.bank.cutplan.schedule.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.DepType;
import com.bank.cutplan.task.domain.model.Dependency;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * T-S2-04：Kahn 拓扑排序。
 */
class TopoSortTest {

    private static Dependency fs(long pred, long succ) {
        return Dependency.create(1L, pred, succ, DepType.FS, 0);
    }

    /** 断言 order 中 pred 一定排在 succ 之前。 */
    private static boolean before(TopoSort.TopoOrder order, long pred, long succ) {
        return order.positionOf(pred) < order.positionOf(succ);
    }

    @Test
    @DisplayName("链式 A→B→C：拓扑序与依赖方向一致")
    void chainOrder() {
        DependencyGraph graph = DependencyGraph.build(List.of(1L, 2L, 3L),
            List.of(fs(1, 2), fs(2, 3)));

        TopoSort.TopoOrder order = TopoSort.of(graph);

        assertThat(order.size()).isEqualTo(3);
        assertThat(order.pks()).containsExactly(1L, 2L, 3L);
    }

    @Test
    @DisplayName("菱形 A→B、A→C、B→D、C→D：A 最先，D 最后，B/C 顺序不限")
    void diamondOrder() {
        DependencyGraph graph = DependencyGraph.build(List.of(1L, 2L, 3L, 4L),
            List.of(fs(1, 2), fs(1, 3), fs(2, 4), fs(3, 4)));

        TopoSort.TopoOrder order = TopoSort.of(graph);

        assertThat(order.size()).isEqualTo(4);
        assertThat(before(order, 1L, 2L)).isTrue();
        assertThat(before(order, 1L, 3L)).isTrue();
        assertThat(before(order, 2L, 4L)).isTrue();
        assertThat(before(order, 3L, 4L)).isTrue();
        assertThat(order.positionOf(1L)).isZero();
        assertThat(order.positionOf(4L)).isEqualTo(3);
    }

    @Test
    @DisplayName("孤立节点不丢：无依赖任务也要出现在序里")
    void isolatedNodesKept() {
        DependencyGraph graph = DependencyGraph.build(List.of(1L, 2L, 3L), List.of(fs(1, 2)));

        TopoSort.TopoOrder order = TopoSort.of(graph);

        assertThat(order.pks()).containsExactlyInAnyOrder(1L, 2L, 3L);
    }

    @Test
    @DisplayName("空图返回空序，不抛异常")
    void emptyGraph() {
        TopoSort.TopoOrder order = TopoSort.of(DependencyGraph.build(List.of(), List.of()));

        assertThat(order.size()).isZero();
        assertThat(order.pks()).isEmpty();
    }

    @Test
    @DisplayName("悬空边被丢弃后仍然排得满：任务被删而依赖残留不能拖垮排序")
    void danglingEdgesDoNotBreakOrder() {
        DependencyGraph graph = DependencyGraph.build(List.of(1L, 2L),
            List.of(fs(1, 2), fs(2, 999L)));

        TopoSort.TopoOrder order = TopoSort.of(graph);

        assertThat(order.pks()).containsExactly(1L, 2L);
    }

    @Test
    @DisplayName("有环时抛 E30301（文案由错误码表固定）")
    void cycleThrowsE30301() {
        DependencyGraph graph = DependencyGraph.build(List.of(1L, 2L, 3L),
            List.of(fs(1, 2), fs(2, 3), fs(3, 1)));

        assertThatThrownBy(() -> TopoSort.of(graph))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> {
                BusinessException be = (BusinessException) e;
                assertThat(be.code()).isEqualTo(ErrorCode.E30301);
                assertThat(be.renderMessage()).isEqualTo("依赖关系不能形成闭环");
            });
    }

    @Test
    @DisplayName("stuckNodes 只报环内及环下游，环外已排好的节点不出现")
    void stuckNodesExcludeAcyclicPart() {
        // 10 → 11 是独立链，1→2→3→1 成环
        DependencyGraph graph = DependencyGraph.build(List.of(1L, 2L, 3L, 10L, 11L),
            List.of(fs(1, 2), fs(2, 3), fs(3, 1), fs(10, 11)));

        assertThat(TopoSort.stuckNodes(graph)).containsExactlyInAnyOrder(1L, 2L, 3L);
    }

    @Test
    @DisplayName("无环图 stuckNodes 为空")
    void stuckNodesEmptyForAcyclicGraph() {
        DependencyGraph graph = DependencyGraph.build(List.of(1L, 2L), List.of(fs(1, 2)));

        assertThat(TopoSort.stuckNodes(graph)).isEmpty();
    }

    @Test
    @DisplayName("同一张图重复排序结果稳定（Kahn 不保证唯一序，实现必须稳定）")
    void orderIsDeterministic() {
        List<Dependency> deps = List.of(fs(1, 2), fs(1, 3), fs(2, 4), fs(3, 4));
        List<Long> first = TopoSort.of(DependencyGraph.build(List.of(1L, 2L, 3L, 4L), deps)).pks();
        List<Long> second = TopoSort.of(DependencyGraph.build(List.of(1L, 2L, 3L, 4L), deps)).pks();

        assertThat(second).containsExactlyElementsOf(first);
    }

    @Test
    @DisplayName("5000 节点 / 15000 边：排序 < 50ms 且序完整（M3 预算 3ms 的宽松上限）")
    void largeGraphPerformance() {
        int n = 5000;
        List<Long> pks = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            pks.add((long) i);
        }
        // 保证无环：只允许从小编号指向大编号
        List<Dependency> deps = new ArrayList<>(15000);
        Map<Integer, Integer> fanout = new HashMap<>();
        int produced = 0;
        for (int step = 1; produced < 15000 && step < n; step++) {
            for (int u = 0; u < n && produced < 15000; u++) {
                int v = u + step;
                if (v >= n) {
                    continue;
                }
                int used = fanout.getOrDefault(u, 0);
                if (used >= 4) {
                    continue;
                }
                fanout.put(u, used + 1);
                deps.add(fs(u, v));
                produced++;
            }
        }
        DependencyGraph graph = DependencyGraph.build(pks, deps);

        long startNs = System.nanoTime();
        TopoSort.TopoOrder order = TopoSort.of(graph);
        long costMs = (System.nanoTime() - startNs) / 1_000_000;

        assertThat(order.size()).isEqualTo(n);
        assertThat(before(order, 0L, 1L)).isTrue();
        assertThat(costMs).isLessThan(50);
    }

    @Test
    @DisplayName("序对象的下标访问：正推要按「拓扑序第 i 位」取主键与图内索引，两者不能错配")
    void orderAccessors() {
        DependencyGraph graph = DependencyGraph.build(List.of(1L, 2L, 3L),
            List.of(fs(1, 2), fs(2, 3)));
        TopoSort.TopoOrder order = TopoSort.of(graph);

        // size/indexAt/pkAt：三个方法必须指向同一位，否则正推会拿错任务
        assertThat(order.size()).isEqualTo(3);
        for (int pos = 0; pos < order.size(); pos++) {
            assertThat(order.pkAt(pos)).isEqualTo(order.pks().get(pos));
            assertThat(order.pkOfIndex(order.indexAt(pos))).isEqualTo(order.pkAt(pos));
        }
        // pks() 是主键展开，索引序是副本：改副本不能影响序对象内部（正推大量遍历它）
        int[] indexes = order.orderIndexes();
        for (int pos = 0; pos < indexes.length; pos++) {
            assertThat(indexes[pos]).isEqualTo(order.indexAt(pos));
        }
        indexes[0] = -1;
        assertThat(order.indexAt(0)).isNotEqualTo(-1);
    }

    @Test
    @DisplayName("positionOf：查不到的节点返回 -1，不能返回 0（返回 0 会被当成「排在最前」）")
    void positionOfUnknownPk() {
        DependencyGraph graph = DependencyGraph.build(List.of(1L, 2L), List.of(fs(1, 2)));
        TopoSort.TopoOrder order = TopoSort.of(graph);

        assertThat(order.positionOf(1L)).isZero();
        assertThat(order.positionOf(2L)).isEqualTo(1);
        assertThat(order.positionOf(999L)).isEqualTo(-1);
    }

    @Test
    @DisplayName("toString 带 size 与索引序：排程报错时靠它定位到具体顺序")
    void toStringShowsSize() {
        DependencyGraph graph = DependencyGraph.build(List.of(1L, 2L), List.of(fs(1, 2)));

        assertThat(TopoSort.of(graph).toString()).contains("size=2").contains("order=");
    }
}
