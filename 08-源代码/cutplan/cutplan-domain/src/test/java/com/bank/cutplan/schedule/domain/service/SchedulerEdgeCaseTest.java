package com.bank.cutplan.schedule.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.schedule.domain.model.ScheduleResult;
import com.bank.cutplan.schedule.domain.model.ScheduleResult.TaskShift;
import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.task.domain.model.DepType;
import com.bank.cutplan.task.domain.model.Dependency;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.model.WbsCode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 正推的**边界输入**：数据不全、脏数据、上游未排。
 *
 * <p>这类输入在生产上天天出现——导入模板允许工期留空、依赖可能指向已删任务、
 * 首次排程时全项目都还没有计划时间。它们不能抛异常（一次导入少填一列就把整个
 * 排程拦住），但也不能悄悄算出个错值。本类逐条钉住「此时应当怎么退化」。
 */
@DisplayName("Scheduler 边界输入")
class SchedulerEdgeCaseTest {

    private static final Instant PROJECT_START = Instant.parse("2026-12-20T09:00:00Z");
    private static final long PLAN_ID = 1L;

    private static Task plannedTask(long pk, String start, String finish) {
        Task t = Task.create(PLAN_ID, TaskId.ofSequence(pk + 1), "T" + pk, null,
            WbsCode.root((int) pk), (int) pk);
        t.restoreIdentity(pk, 0);
        t.changeTime(TimeRange.of(Instant.parse(start), Instant.parse(finish)),
            ChangeCause.MANUAL, true);
        return t;
    }

    /** 只建出来、没填工期也没排时间的任务（导入模板留空就是这个形态）。 */
    private static Task blankTask(long pk) {
        Task t = Task.create(PLAN_ID, TaskId.ofSequence(pk + 1), "T" + pk, null,
            WbsCode.root((int) pk), (int) pk);
        t.restoreIdentity(pk, 0);
        return t;
    }

    private static Dependency fs(long pred, long succ, int lag) {
        return Dependency.create(PLAN_ID, pred, succ, DepType.FS, lag);
    }

    private static ScheduleResult run(List<Task> tasks, List<Dependency> deps, List<Long> seeds) {
        List<Long> pks = new ArrayList<>();
        Map<Long, Task> byPk = new LinkedHashMap<>();
        for (Task t : tasks) {
            pks.add(t.id());
            byPk.put(t.id(), t);
        }
        DependencyGraph graph = DependencyGraph.build(pks, deps);
        return Scheduler.continuous().forwardPass(
            TopoSort.of(graph), graph, byPk, deps, seeds, PROJECT_START);
    }

    private static TimeRange after(ScheduleResult result, long pk) {
        return result.changes().stream()
            .filter(c -> c.taskPk() == pk)
            .map(TaskShift::after)
            .findFirst()
            .orElseThrow(() -> new AssertionError("任务 " + pk + " 没有产生变更"));
    }

    @Test
    @DisplayName("图中节点没有任务记录：跳过不抛——依赖残留指向已删任务时不能拖垮整次排程")
    void nodeWithoutTaskIsSkipped() {
        Task a = plannedTask(1, "2026-12-20T09:00:00Z", "2026-12-20T10:00:00Z");
        // 图里有 3 个节点，但任务表只有 1、2：pk=3 是「依赖还在、任务已删」
        List<Long> pks = List.of(1L, 2L, 3L);
        DependencyGraph graph = DependencyGraph.build(pks, List.of(fs(1, 2, 0)));
        Map<Long, Task> byPk = new LinkedHashMap<>();
        byPk.put(a.id(), a);

        ScheduleResult result = Scheduler.continuous().forwardPass(
            TopoSort.of(graph), graph, byPk, List.of(fs(1, 2, 0)), List.of(a.id()),
            PROJECT_START);

        assertThat(result.changes()).isNotNull();
        assertThat(result.changes()).noneMatch(c -> c.taskPk() == 3L);
    }

    @Test
    @DisplayName("工期未填、时间未排：按 0 分钟排，计划开始=项目开始，不抛异常")
    void blankTaskTreatedAsZeroDuration() {
        Task blank = blankTask(1);

        // 空工期任务自己作种子：没有时间可保，仍应被算出一段零长计划
        ScheduleResult result = run(List.of(blank), List.of(), List.of(blank.id()));

        TimeRange planned = after(result, blank.id());
        assertThat(planned.start()).isEqualTo(PROJECT_START);
        // 0 分钟：起止相同，等价于里程碑；绝不能因为工期为空就跳过这个任务
        assertThat(planned.finish()).isEqualTo(PROJECT_START);
    }

    @Test
    @DisplayName("上游没有计划时间：视为不构成推迟，从项目开始起排（不能算成 null 崩溃）")
    void predecessorWithoutPlanTimeDoesNotDelay() {
        Task blank = blankTask(1);
        Task successor = plannedTask(2, "2026-12-25T09:00:00Z", "2026-12-25T10:00:00Z");

        ScheduleResult result = run(List.of(blank, successor),
            List.of(fs(blank.id(), successor.id(), 0)), List.of(blank.id()));

        // 上游未排 → 用项目开始做基准；不能沿用原计划 12-25，否则等于「上游没排就永远不推」
        assertThat(after(result, successor.id()).start()).isEqualTo(PROJECT_START);
    }

    @Test
    @DisplayName("负 lag 压到前置开始、且前置早于项目开始：结果被顶到项目开始，不排到项目之前")
    void negativeLagCannotPullBeforeProjectStart() {
        // 前置是种子，时间在项目开始之前（例如记录历史已完成任务）
        Task pred = plannedTask(1, "2026-12-19T09:00:00Z", "2026-12-19T10:00:00Z");
        Task succ = plannedTask(2, "2026-12-25T09:00:00Z", "2026-12-25T10:00:00Z");

        ScheduleResult result = run(List.of(pred, succ),
            List.of(fs(pred.id(), succ.id(), -600)), List.of(pred.id()));

        // 种子保持原值不动
        assertThat(result.changes()).noneMatch(c -> c.taskPk() == pred.id());
        // 后续被压到前置开始（12-19 09:00），已经早于项目开始 → 顶到项目开始
        assertThat(after(result, succ.id()).start()).isEqualTo(PROJECT_START);
    }

    @Test
    @DisplayName("不在种子闭包内的任务一律不重算：一次手动拖动只算受影响的子树")
    void tasksOutsideSeedClosureAreUntouched() {
        Task a = plannedTask(1, "2026-12-20T09:00:00Z", "2026-12-20T10:00:00Z");
        Task b = plannedTask(2, "2026-12-20T11:00:00Z", "2026-12-20T12:00:00Z");
        Task isolated = blankTask(3);

        // 只把 b 当种子（无依赖）：a 与 isolated 都不在闭包内
        ScheduleResult result = run(List.of(a, b, isolated), List.of(), List.of(b.id()));

        assertThat(result.changes()).noneMatch(c -> c.taskPk() == a.id());
        assertThat(result.changes())
            .as("没排过时间的任务若不在闭包内，不会被顺手补排——这是刻意的：补排会抖动整张计划")
            .noneMatch(c -> c.taskPk() == isolated.id());
        // 闭包大小只含种子本身
        assertThat(result.closureSize()).isEqualTo(1);
    }

    @Test
    @DisplayName("前置任务已删：按项目开始做基准，不因上游缺记录而抛（残留依赖不能拦住重算）")
    void deletedPredecessorFallsBackToProjectStart() {
        Task succ = blankTask(1);
        // 图里保留边 3→1，但 pk=3 的任务记录已经不在了（已删）
        List<Long> pks = List.of(3L, 1L);
        List<Dependency> deps = List.of(fs(3L, 1L, 0));
        DependencyGraph graph = DependencyGraph.build(pks, deps);
        Map<Long, Task> byPk = new LinkedHashMap<>();
        byPk.put(succ.id(), succ);

        ScheduleResult result = Scheduler.continuous().forwardPass(
            TopoSort.of(graph), graph, byPk, deps, List.of(succ.id()), PROJECT_START);

        assertThat(after(result, succ.id()).start()).isEqualTo(PROJECT_START);
    }

    @Test
    @DisplayName("约束策略把开始提前到项目开始之前：兜底顶回项目开始，绝不排出项目之前的时间")
    void constraintPullingEarlierIsClampedToProjectStart() {
        Task seed = blankTask(1);
        Task t = plannedTask(2, "2026-12-25T09:00:00Z", "2026-12-25T10:00:00Z");
        Dependency dep = fs(seed.id(), t.id(), 0);
        List<Long> pks = List.of(seed.id(), t.id());
        DependencyGraph graph = DependencyGraph.build(pks, List.of(dep));
        Map<Long, Task> byPk = new LinkedHashMap<>();
        byPk.put(seed.id(), seed);
        byPk.put(t.id(), t);
        // 会「往前挪」的策略：现实里是约束日期落在非工作日被回退的情形
        ConstraintPolicy earlier = (task, start) -> start.minusSeconds(3600);

        ScheduleResult result = new Scheduler(WorkingTimeCalculator.continuous(), earlier)
            .forwardPass(TopoSort.of(graph), graph, byPk, List.of(dep), List.of(seed.id()),
                PROJECT_START);

        assertThat(after(result, t.id()).start()).isEqualTo(PROJECT_START);
    }
}
