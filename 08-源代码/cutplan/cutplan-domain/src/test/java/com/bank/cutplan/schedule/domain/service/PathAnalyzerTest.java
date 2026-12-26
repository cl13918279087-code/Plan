package com.bank.cutplan.schedule.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.schedule.domain.model.CriticalPathResult;
import com.bank.cutplan.schedule.domain.model.TaskPath;
import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.task.domain.model.DepType;
import com.bank.cutplan.task.domain.model.Dependency;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.model.WbsCode;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 需求 V2.0 · 4.16 / 切片 S-10：双向路径遍历 + 链内最长关键段（驱动路径）。
 *
 * <p>只钉会静默出错的分支：驱动路径空表而非乱挑一条、关键段不跨无依赖边的断点、
 * 并行分支里非关键支路不混进关键段、自环/重复边不至于把闭包算成死循环。
 */
class PathAnalyzerTest {

    private static final long PLAN_ID = 1L;
    private static final ZoneId CST = ZoneId.of("Asia/Shanghai");
    private static final PathAnalyzer ANALYZER = new PathAnalyzer();

    private static Instant cst(String local) {
        return LocalDateTime.parse(local).atZone(CST).toInstant();
    }

    private static Task task(long pk, String start, int durationMinutes) {
        Task t = Task.create(PLAN_ID, TaskId.ofSequence(pk + 1), "T" + pk, null,
            WbsCode.root(1), 1);
        t.restoreIdentity(pk, 0);
        Instant begin = cst(start);
        t.changeTime(TimeRange.of(begin, begin.plusSeconds(60L * durationMinutes)),
            ChangeCause.MANUAL, true);
        return t;
    }

    private static Dependency fs(long pred, long succ) {
        return Dependency.create(PLAN_ID, pred, succ, DepType.FS, 0);
    }

    /** 一次算完关键路径 + 路径分析，两者共用同一张图与同一份拓扑序。 */
    private static TaskPath path(long taskPk, List<Task> tasks, List<Dependency> deps) {
        List<Long> pks = new ArrayList<>();
        Map<Long, Task> byPk = new LinkedHashMap<>();
        for (Task t : tasks) {
            pks.add(t.id());
            byPk.put(t.id(), t);
        }
        DependencyGraph graph = DependencyGraph.build(pks, deps);
        TopoSort.TopoOrder order = TopoSort.of(graph);
        CriticalPathResult cp = CriticalPathAnalyzer.continuous()
            .analyze(order, graph, byPk, deps);
        return ANALYZER.analyze(graph, order, byPk, cp, taskPk);
    }

    @Test
    @DisplayName("链内无关键任务（全程有时差）时驱动路径必须为空，不得随便挑一条")
    void noCriticalInChainYieldsEmptyDrivingPath() {
        // A→B→C 串行，但项目完工被并行的另一条长链决定，A/B/C 全都有时差
        List<Task> tasks = List.of(task(1, "2026-12-21T09:00", 60), task(2, "2026-12-21T10:00", 60),
                task(3, "2026-12-21T11:00", 60), task(9, "2026-12-21T09:00", 600));
        List<Dependency> deps = List.of(fs(1, 2), fs(2, 3));

        TaskPath p = path(2, tasks, deps);

        assertThat(p.chain()).containsExactly(1L, 2L, 3L);
        assertThat(p.critical()).isFalse();
        assertThat(p.drivingPath()).as("非关键链不能编造驱动路径").isEmpty();
    }

    @Test
    @DisplayName("并行分支：链只含本支路，关键段跳过无依赖边的旁支")
    void parallelBranchExcludedFromChain() {
        // 1 → 2 → 4 与 1 → 3 → 4；3 与 2 之间没有边，4 的祖先含 2、3
        List<Task> tasks = List.of(task(1, "2026-12-21T09:00", 60), task(2, "2026-12-21T10:00", 60),
                task(3, "2026-12-21T10:00", 60), task(4, "2026-12-21T11:00", 60));
        List<Dependency> deps = List.of(fs(1, 2), fs(1, 3), fs(2, 4), fs(3, 4));

        TaskPath p = path(2, tasks, deps);

        // 2 的后代只有 4，祖先只有 1；3 不是 2 的祖先也不是后代
        assertThat(p.ancestors()).containsExactly(1L);
        assertThat(p.descendants()).containsExactly(4L);
        assertThat(p.chain()).containsExactly(1L, 2L, 4L);
    }

    @Test
    @DisplayName("链内关键任务之间无依赖边时驱动路径必须断开，不能硬接成一条")
    void criticalTasksWithoutEdgeAreNotJoined() {
        // 1 → 2（关键段）与 5 → 6（关键段），两条支路都关键、互不依赖，
        // 选中 6 时链里只有 5、6，驱动路径只能是 5→6 这一段
        List<Task> tasks = List.of(task(1, "2026-12-21T09:00", 60), task(2, "2026-12-21T10:00", 60),
                task(5, "2026-12-21T09:00", 240), task(6, "2026-12-21T13:00", 240));
        List<Dependency> deps = List.of(fs(1, 2), fs(5, 6));

        TaskPath p = path(6, tasks, deps);

        assertThat(p.chain()).containsExactly(5L, 6L);
        assertThat(p.drivingPath()).containsExactly(5L, 6L);
    }

    @Test
    @DisplayName("单任务链：自身关键时驱动路径只有一个元素，自身非关键时为空")
    void singleNodeChain() {
        List<Task> tasks = List.of(task(1, "2026-12-21T09:00", 60), task(2, "2026-12-21T09:00", 60));
        List<Dependency> deps = List.of();

        TaskPath critical = path(1, tasks, deps);
        assertThat(critical.chain()).containsExactly(1L);
        assertThat(critical.drivingPath()).as("两条并行链只标自己那条").containsExactly(1L);

        TaskPath isolated = path(99, tasks, deps);
        assertThat(isolated).isEqualTo(TaskPath.empty(99L));
        assertThat(isolated.drivingPath()).isEmpty();
        assertThat(isolated.totalFloatMinutes()).isNull();
    }

    @Test
    @DisplayName("重复边不会把闭包算成死循环，也不把自身当作祖先，驱动路径无重复元素")
    void selfLoopAndDuplicateEdgesSafe() {
        List<Task> tasks = List.of(task(1, "2026-12-21T09:00", 60), task(2, "2026-12-21T10:00", 60),
                task(3, "2026-12-21T11:00", 60));
        List<Dependency> deps = List.of(fs(1, 2), fs(1, 2), fs(2, 3));

        TaskPath p = path(2, tasks, deps);

        assertThat(p.ancestors()).containsExactly(1L);
        assertThat(p.descendants()).containsExactly(3L);
        assertThat(p.drivingPath()).containsExactly(1L, 2L, 3L);
        assertThat(p.chain()).containsExactly(1L, 2L, 3L);
    }

    @Test
    @DisplayName("选中任务自身的时差与关键标记来自 4.13 结果，不另算一套")
    void selfFloatComesFromCriticalPathResult() {
        // 1 小时链 → 2 小时链；选中 1 与 2 时关键标记必须与 CriticalPathResult 一致
        List<Task> tasks = List.of(task(1, "2026-12-21T09:00", 60), task(2, "2026-12-21T10:00", 60),
                task(3, "2026-12-21T10:00", 120));
        List<Dependency> deps = List.of(fs(1, 2), fs(1, 3));

        TaskPath longBranch = path(3, tasks, deps);
        TaskPath shortBranch = path(2, tasks, deps);

        assertThat(longBranch.critical()).isTrue();
        assertThat(longBranch.totalFloatMinutes()).isZero();
        assertThat(longBranch.drivingPath()).containsExactly(1L, 3L);

        assertThat(shortBranch.critical()).isFalse();
        assertThat(shortBranch.totalFloatMinutes()).isEqualTo(60L);
        // 1 同时在关键支路上，所以非关键支路的驱动路径只剩 [1] 这一段，2 绝不能被标进去
        assertThat(shortBranch.drivingPath()).as("非关键任务不得出现在驱动路径里").containsExactly(1L);
    }

    @Test
    @DisplayName("任务表缺某节点时按 0 工期参与，不 NPE 也不把该节点踢出链")
    void missingTaskModelTreatedAsZeroDuration() {
        List<Task> tasks = new ArrayList<>(List.of(
            task(1, "2026-12-21T09:00", 60), task(2, "2026-12-21T10:00", 60)));
        List<Dependency> deps = List.of(fs(1, 2));
        Map<Long, Task> byPk = new LinkedHashMap<>();
        byPk.put(1L, tasks.get(0));   // 故意不给 2
        DependencyGraph graph = DependencyGraph.build(List.of(1L, 2L), deps);
        TopoSort.TopoOrder order = TopoSort.of(graph);
        CriticalPathResult cp = CriticalPathAnalyzer.continuous()
            .analyze(order, graph, byPk, deps);

        TaskPath p = ANALYZER.analyze(graph, order, byPk, cp, 2L);

        assertThat(p.chain()).containsExactly(1L, 2L);
        // 缺模型的任务进不了关键路径结果，因此不能被标关键：驱动路径只剩 1，
        // 但链本身仍要含 2（否则前端高亮会漏掉这条边）
        assertThat(p.drivingPath()).as("缺模型不得被默认当关键").containsExactly(1L);
    }
}
