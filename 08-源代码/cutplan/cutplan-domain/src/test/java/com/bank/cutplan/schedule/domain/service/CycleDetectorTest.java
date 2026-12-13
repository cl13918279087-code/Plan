package com.bank.cutplan.schedule.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.DepType;
import com.bank.cutplan.task.domain.model.Dependency;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * T-S2-02：加依赖前的环检测。
 */
class CycleDetectorTest {

    private static Dependency fs(long pred, long succ) {
        return Dependency.create(1L, pred, succ, DepType.FS, 0);
    }

    private static CycleDetector over(List<Dependency> deps) {
        return new CycleDetector(DependencyGraph.build(List.of(1L, 2L, 3L, 4L), deps));
    }

    @Test
    @DisplayName("反向加边成环时拒绝，并给出完整闭环路径")
    void rejectDirectCycle() {
        CycleDetector detector = over(List.of(fs(1, 2)));

        assertThatThrownBy(() -> detector.ensureAcyclic(2L, 1L))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("循环");
    }

    @Test
    @DisplayName("跨三层成环也要拦住：A→B→C 已存在，再加 C→A")
    void rejectTransitiveCycle() {
        CycleDetector detector = over(List.of(fs(1, 2), fs(2, 3)));

        List<Long> path = detector.cyclePath(3L, 1L);
        // 闭环必须首尾一致且包含全链：3 → 1 → 2 → 3
        assertThat(path).containsExactly(3L, 1L, 2L, 3L);
        assertThatThrownBy(() -> detector.ensureAcyclic(3L, 1L))
            .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("顺着拓扑加边不成环")
    void allowForwardEdge() {
        CycleDetector detector = over(List.of(fs(1, 2)));

        assertThatCode(() -> detector.ensureAcyclic(2L, 3L)).doesNotThrowAnyException();
        assertThat(detector.cyclePath(2L, 3L)).isEmpty();
    }

    @Test
    @DisplayName("成环时错误信息含可读路径，而不是只说有环")
    void messageCarriesReadablePath() {
        CycleDetector detector = over(List.of(fs(1, 2), fs(2, 3), fs(3, 4)));

        assertThatThrownBy(() -> detector.ensureAcyclic(4L, 1L))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> {
                BusinessException be = (BusinessException) e;
                assertThat(be.code()).isEqualTo(ErrorCode.E30302);
                assertThat(be.renderMessage()).contains("→").contains("4").contains("1");
            });
    }

    @Test
    @DisplayName("标签器可换成任务编号，路径按编号展示")
    void customLabeler() {
        CycleDetector detector = new CycleDetector(
            DependencyGraph.build(List.of(1L, 2L), List.of(fs(1, 2))),
            pk -> "T" + pk);

        assertThat(detector.format(detector.cyclePath(2L, 1L)))
            .isEqualTo("T2 → T1 → T2");
    }

    @Test
    @DisplayName("自环不在此判定（由 Dependency.create 抛 E30301），但路径仍能给出")
    void selfLoopHandledElsewhere() {
        CycleDetector detector = over(List.of());

        assertThat(detector.cyclePath(5L, 5L)).containsExactly(5L, 5L);
    }

    @Test
    @DisplayName("平行边不影响判环：同一对任务两次加边是唯一约束的事，不是环")
    void duplicateEdgeIsNotCycle() {
        CycleDetector detector = over(List.of(fs(1, 2)));

        assertThat(detector.cyclePath(1L, 2L)).isEmpty();
    }

    @Test
    @DisplayName("菱形图里任一方向都不误判")
    void diamondNoFalsePositive() {
        CycleDetector detector = over(List.of(fs(1, 2), fs(2, 3), fs(1, 4), fs(4, 3)));

        assertThat(detector.cyclePath(4L, 2L)).isEmpty();
        assertThat(detector.cyclePath(2L, 4L)).isEmpty();
        // 3→4 看似顺向，但图里已有 4→3，加进去就是两条边对开，真成环
        assertThat(detector.cyclePath(3L, 4L)).containsExactly(3L, 4L, 3L);
        // 4→1 闭合：4 的前驱链 1→4 已经存在，反向加就成环
        assertThat(detector.cyclePath(4L, 1L)).containsExactly(4L, 1L, 4L);
    }
}
