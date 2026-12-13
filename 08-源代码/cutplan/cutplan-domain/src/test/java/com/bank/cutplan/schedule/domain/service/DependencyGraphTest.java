package com.bank.cutplan.schedule.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.task.domain.model.DepType;
import com.bank.cutplan.task.domain.model.Dependency;
import java.util.BitSet;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * T-S2-03：依赖图（CSR + 反向图 + 闭包）。
 */
class DependencyGraphTest {

    private static Dependency fs(long pred, long succ) {
        return Dependency.create(1L, pred, succ, DepType.FS, 0);
    }

    /** 1→2→3，1→4，4→3 的一张菱形图。 */
    private static DependencyGraph diamond() {
        return DependencyGraph.build(
            List.of(1L, 2L, 3L, 4L),
            List.of(fs(1, 2), fs(2, 3), fs(1, 4), fs(4, 3)));
    }

    @Test
    @DisplayName("建图规模与度数正确")
    void buildSizeAndDegrees() {
        DependencyGraph g = diamond();

        assertThat(g.size()).isEqualTo(4);
        assertThat(g.edgeCount()).isEqualTo(4);
        assertThat(g.outDegree(1L)).isEqualTo(2);
        assertThat(g.inDegree(3L)).isEqualTo(2);
        assertThat(g.outDegree(3L)).isZero();
        assertThat(g.inDegree(1L)).isZero();
    }

    @Test
    @DisplayName("正反向邻接各自取到正确的一侧")
    void successorsAndPredecessors() {
        DependencyGraph g = diamond();

        assertThat(g.successorsOf(1L)).containsExactlyInAnyOrder(2L, 4L);
        assertThat(g.predecessorsOf(3L)).containsExactlyInAnyOrder(2L, 4L);
        assertThat(g.successorsOf(3L)).isEmpty();
        assertThat(g.predecessorsOf(1L)).isEmpty();
        // 不存在的节点不抛异常，返回空
        assertThat(g.successorsOf(99L)).isEmpty();
    }

    @Test
    @DisplayName("可达性跨路径判断正确，自身不算可达自身")
    void reachable() {
        DependencyGraph g = diamond();

        assertThat(g.reachable(1L, 3L)).isTrue();
        assertThat(g.reachable(1L, 2L)).isTrue();
        assertThat(g.reachable(3L, 1L)).isFalse();
        // 自反可达会让任何新增边都被判成环，必须为 false
        assertThat(g.reachable(1L, 1L)).isFalse();
        assertThat(g.reachable(99L, 1L)).isFalse();
    }

    @Test
    @DisplayName("最短路径按边数取最短，而非任意一条")
    void shortestPath() {
        DependencyGraph g = diamond();

        // 1→2→3 与 1→4→3 都是 2 条边，取其中一条即可
        assertThat(g.shortestPath(1L, 3L)).hasSize(3).startsWith(1L).endsWith(3L);
        assertThat(g.shortestPath(1L, 2L)).containsExactly(1L, 2L);
        assertThat(g.shortestPath(3L, 1L)).isEmpty();
        assertThat(g.shortestPath(2L, 2L)).containsExactly(2L);
    }

    @Test
    @DisplayName("闭包只含下游，不含上游")
    void closureDirection() {
        DependencyGraph g = diamond();

        BitSet fromOne = g.closure(1L);
        assertThat(g.pksOf(fromOne)).containsExactlyInAnyOrder(1L, 2L, 3L, 4L);

        BitSet fromThree = g.closure(3L);
        assertThat(g.pksOf(fromThree)).containsExactly(3L);
    }

    @Test
    @DisplayName("多种子闭包取并集，空种子返回空集")
    void closureWithSeeds() {
        DependencyGraph g = diamond();

        assertThat(g.pksOf(g.closure(List.of(2L, 4L)))).containsExactlyInAnyOrder(2L, 3L, 4L);
        assertThat(g.pksOf(g.closure(List.of()))).isEmpty();
        assertThat(g.pksOf(g.closure(List.of(99L)))).isEmpty();
    }

    @Test
    @DisplayName("端点不在任务集里的悬空边被丢弃，不参与遍历")
    void danglingEdgesDropped() {
        // 任务 9 已被删，依赖残留：这种边若入图，遍历会踩到越界索引
        DependencyGraph g = DependencyGraph.build(
            List.of(1L, 2L),
            List.of(fs(1, 2), fs(2, 9)));

        assertThat(g.edgeCount()).isEqualTo(1);
        assertThat(g.reachable(1L, 2L)).isTrue();
        assertThat(g.successorsOf(2L)).isEmpty();
    }

    @Test
    @DisplayName("空图可用")
    void emptyGraph() {
        DependencyGraph g = DependencyGraph.build(List.of(), List.of());

        assertThat(g.size()).isZero();
        assertThat(g.edgeCount()).isZero();
        assertThat(g.reachable(1L, 2L)).isFalse();
        assertThat(g.pksOf(g.closure(1L))).isEmpty();
    }

    @Test
    @DisplayName("5000 节点 15000 边建图可完成且闭包方向正确")
    void largeGraph() {
        int n = 5000;
        List<Long> pks = new java.util.ArrayList<>(n);
        for (long i = 1; i <= n; i++) {
            pks.add(i);
        }
        List<Dependency> deps = new java.util.ArrayList<>(15000);
        long edge = 0;
        for (long i = 1; i <= n && edge < 15000; i++) {
            for (int k = 1; k <= 3 && edge < 15000; k++) {
                long j = i + k;
                if (j != i && j <= n) {
                    deps.add(fs(i, j));
                    edge++;
                }
            }
        }

        DependencyGraph g = DependencyGraph.build(pks, deps);

        assertThat(g.size()).isEqualTo(n);
        assertThat(g.edgeCount()).isEqualTo((int) edge);
        assertThat(g.reachable(1L, n)).isTrue();
        assertThat(g.reachable(n, 1L)).isFalse();
    }
}
