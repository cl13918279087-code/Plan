package com.bank.cutplan.schedule.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.schedule.domain.model.CriticalPathResult;
import com.bank.cutplan.schedule.domain.model.ScheduleResult;
import com.bank.cutplan.schedule.domain.model.ScheduleResult.TaskShift;
import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.task.domain.model.DepType;
import com.bank.cutplan.task.domain.model.Dependency;
import com.bank.cutplan.task.domain.model.Duration;
import com.bank.cutplan.task.domain.model.DurationUnit;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.repository.InMemoryTaskRepository;
import com.bank.cutplan.task.domain.service.DurationAggregator;
import com.bank.cutplan.task.domain.service.ProgressAggregator;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 需求 V2.0 · 4.23 方案②：非活动任务按「零工期节点」的排程语义。
 *
 * <p>覆盖三条口径：① 正推不重算非活动任务自身、后继从它的<b>开始</b>（原位置）起算；
 * ② 关键路径逆推里它只做传递、不进结果；③ 汇总工期与进度汇总里它不占权重。
 */
class InactiveTaskSemanticsTest {

    private static final long PLAN_ID = 1L;
    private static final Instant PROJECT_START = Instant.parse("2026-12-20T09:00:00Z");
    private static final Instant T0900 = Instant.parse("2026-12-20T09:00:00Z");
    private static final Instant T0930 = Instant.parse("2026-12-20T09:30:00Z");
    private static final Instant T1000 = Instant.parse("2026-12-20T10:00:00Z");
    private static final Instant T1100 = Instant.parse("2026-12-20T11:00:00Z");
    private static final Instant T1130 = Instant.parse("2026-12-20T11:30:00Z");
    private static final Instant T1200 = Instant.parse("2026-12-20T12:00:00Z");

    /** 叶子任务：可指定工期（分钟）、计划区间、是否停用。 */
    private static Task leaf(long pk, int minutes, Instant start, Instant finish,
                             boolean active) {
        Task t = Task.create(PLAN_ID, TaskId.ofSequence((int) pk + 1), "T" + pk, null,
            WbsCode.root((int) pk), (int) pk);
        t.restoreIdentity(pk, 0);
        if (minutes > 0) {
            t.changeDuration(Duration.ofMinutes(minutes), DurationUnit.MINUTE);
        }
        if (start != null) {
            t.applySchedule(TimeRange.of(start, finish), ChangeCause.CASCADE);
        }
        if (!active) {
            t.deactivate();
        }
        return t;
    }

    private static Dependency fs(long pred, long succ) {
        return Dependency.create(PLAN_ID, pred, succ, DepType.FS, 0);
    }

    private static TimeRange after(ScheduleResult result, long pk) {
        return result.changes().stream()
            .filter(c -> c.taskPk() == pk)
            .map(TaskShift::after)
            .findFirst()
            .orElseThrow(() -> new AssertionError("任务 " + pk + " 没有产生变更"));
    }

    private static ScheduleResult forward(List<Task> tasks, List<Dependency> deps,
                                          List<Long> seeds) {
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

    private static CriticalPathResult path(List<Task> tasks, List<Dependency> deps) {
        List<Long> pks = new ArrayList<>();
        Map<Long, Task> byPk = new LinkedHashMap<>();
        for (Task t : tasks) {
            pks.add(t.id());
            byPk.put(t.id(), t);
        }
        DependencyGraph graph = DependencyGraph.build(pks, deps);
        return CriticalPathAnalyzer.continuous()
            .analyze(TopoSort.of(graph), graph, byPk, deps);
    }

    // ------------------------------------------------------------------ 正推

    @Test
    @DisplayName("正推：非活动任务自身不动，后继从它的开始（零工期）起算")
    void 后继紧跟非活动前置的开始时刻() {
        Task a = leaf(1, 30, T0900, T0930, true);
        Task inactive = leaf(2, 120, T0930, T1130, false);
        Task b = leaf(3, 30, null, null, true);

        ScheduleResult result = forward(List.of(a, inactive, b),
            List.of(fs(1, 2), fs(2, 3)), List.of(1L));

        // 非活动任务 120 分钟工期被当成 0：B 从 09:30 起，而不是等它到 11:30
        assertThat(after(result, 3)).isEqualTo(TimeRange.of(T0930, T1000));
        // 非活动任务自身不产生任何变更（原来是 09:30–11:30）
        assertThat(result.changes()).extracting(TaskShift::taskPk).doesNotContain(2L);
        assertThat(inactive.planTime()).isEqualTo(TimeRange.of(T0930, T1130));
    }

    @Test
    @DisplayName("正推：前置把非活动任务往后推时，它仍保持原位（不重算、不报冲突）")
    void 非活动任务不被前置推移() {
        Task a = leaf(1, 60, T0900, T1000, true);
        Task inactive = leaf(2, 120, T0930, T1130, false);
        Task b = leaf(3, 30, null, null, true);

        ScheduleResult result = forward(List.of(a, inactive, b),
            List.of(fs(1, 2), fs(2, 3)), List.of(1L));

        assertThat(result.changes()).extracting(TaskShift::taskPk).doesNotContain(2L);
        assertThat(result.conflicts()).isEmpty();
        assertThat(result.warnings()).isEmpty();
        // 后继仍按原位置 09:30 起算（不因前置 A 的 10:00 完成而顺延）
        assertThat(after(result, 3)).isEqualTo(TimeRange.of(T0930, T1000));
        assertThat(inactive.planTime()).isEqualTo(TimeRange.of(T0930, T1130));
    }

    @Test
    @DisplayName("正推：激活回来的任务照常参与推导（对照组，确认停用分支不误伤活动任务）")
    void 活动任务照常重算() {
        Task a = leaf(1, 30, T0900, T0930, true);
        Task b = leaf(2, 30, null, null, true);

        ScheduleResult result = forward(List.of(a, b), List.of(fs(1, 2)), List.of(1L));

        assertThat(after(result, 2)).isEqualTo(TimeRange.of(T0930, T1000));
    }

    // ------------------------------------------------------------------ 关键路径

    @Test
    @DisplayName("关键路径：非活动任务不进结果，但在链路上传递约束（A 的 LF 取 I 的 LS 而非项目完工）")
    void 非活动任务不进关键路径但传递约束() {
        Task a = leaf(1, 60, T0900, T1000, true);
        Task inactive = leaf(2, 60, T1000, T1100, false);
        Task b = leaf(3, 60, T1100, T1200, true);

        CriticalPathResult result = path(List.of(a, inactive, b),
            List.of(fs(1, 2), fs(2, 3)));

        assertThat(result.tasks()).containsOnlyKeys(1L, 3L);
        // 零工期让 A 多了 60 分钟时差 → 只有 B 关键（A 不是关键但也不是不可行）
        assertThat(result.critical()).containsExactly(3L);
        assertThat(result.infeasible()).isEmpty();
        // I 零工期：晚时间 11:00–11:00 → A 的 LF=11:00、LS=10:00、TF=60
        // 若把 I 整个抽走，A 的 LF 会掉到项目完工 12:00、TF 变成 120
        assertThat(result.tasks().get(1L).totalFloatMinutes()).isEqualTo(60L);
    }

    @Test
    @DisplayName("关键路径：全图非活动 → 空结果（不把项目总完工作落在停用任务上）")
    void 全图非活动返回空() {
        Task a = leaf(1, 60, T0900, T1000, false);
        Task b = leaf(2, 60, T1000, T1100, false);

        CriticalPathResult result = path(List.of(a, b), List.of(fs(1, 2)));

        assertThat(result.tasks()).isEmpty();
        assertThat(result.critical()).isEmpty();
    }

    // ------------------------------------------------------------------ 汇总

    private static Task child(InMemoryTaskRepository repo, int seq, Long parentPk, String wbs,
                              int minutes, int progress, boolean active) {
        Task t = Task.create(PLAN_ID, TaskId.ofSequence(seq), "任务" + wbs, parentPk,
            WbsCode.of(wbs), seq);
        t.restoreIdentity(100L + seq, 0);
        if (minutes > 0) {
            t.changeDuration(Duration.ofMinutes(minutes), DurationUnit.MINUTE);
        }
        if (progress > 0) {
            t.changeStatus(progress >= 100
                ? com.bank.cutplan.task.domain.model.TaskStatus.DONE
                : com.bank.cutplan.task.domain.model.TaskStatus.IN_PROGRESS, progress);
        }
        if (!active) {
            t.deactivate();
        }
        repo.save(t);
        return t;
    }

    @Test
    @DisplayName("汇总工期：非活动子任务不占工期；父节点只剩活动子任务")
    void 汇总工期排除非活动子任务() {
        InMemoryTaskRepository repo = new InMemoryTaskRepository();
        Task parent = Task.create(PLAN_ID, TaskId.ofSequence(1), "父", null,
            WbsCode.of("1"), 1);
        parent.restoreIdentity(101L, 0);
        repo.save(parent);
        child(repo, 2, 101L, "1.1", 60, 100, true);
        child(repo, 3, 101L, "1.2", 120, 0, false);

        Map<Long, Duration> agg = new DurationAggregator(repo).aggregate(PLAN_ID);

        assertThat(agg.get(101L)).isEqualTo(Duration.ofMinutes(60));
    }

    @Test
    @DisplayName("汇总工期：子任务全部非活动 → 父节点零工期（不回退存量 duration）")
    void 子任务全非活动时汇总工期为零() {
        InMemoryTaskRepository repo = new InMemoryTaskRepository();
        Task parent = Task.create(PLAN_ID, TaskId.ofSequence(1), "父", null,
            WbsCode.of("1"), 1);
        parent.restoreIdentity(101L, 0);
        parent.changeDuration(Duration.ofMinutes(300), DurationUnit.MINUTE);
        repo.save(parent);
        child(repo, 2, 101L, "1.1", 60, 100, false);

        DurationAggregator aggregator = new DurationAggregator(repo);

        assertThat(aggregator.aggregate(PLAN_ID).get(101L)).isEqualTo(Duration.zero());
        // 非活动任务自身也不产出派生工期、有效工期记 0
        assertThat(aggregator.effectiveDuration(PLAN_ID, 102L)).isEqualTo(Duration.zero());
    }

    @Test
    @DisplayName("进度汇总：非活动子任务不占权重；子任务全非活动 → 0% 且无贡献明细")
    void 进度汇总排除非活动子任务() {
        InMemoryTaskRepository repo = new InMemoryTaskRepository();
        Task parent = Task.create(PLAN_ID, TaskId.ofSequence(1), "父", null,
            WbsCode.of("1"), 1);
        parent.restoreIdentity(101L, 0);
        repo.save(parent);
        child(repo, 2, 101L, "1.1", 60, 100, true);
        child(repo, 3, 101L, "1.2", 120, 0, false);

        ProgressAggregator aggregator = new ProgressAggregator(repo);
        Map<Long, ProgressAggregator.ProgressRollup> agg = aggregator.aggregate(PLAN_ID);

        // 只剩 60 分钟 × 100% 一份权重 → 100%（若把停用的 120 分钟算进来是 33.3%）
        assertThat(agg.get(101L).percent()).isCloseTo(100.0,
            org.assertj.core.data.Offset.offset(0.0001));
        assertThat(agg.get(101L).contributors()).extracting(
            ProgressAggregator.Contribution::taskPk).containsExactly(102L);
        assertThat(aggregator.effectiveProgress(PLAN_ID, 103L)).isZero();
    }

    @Test
    @DisplayName("进度汇总：子任务全部非活动 → 0%，贡献明细为空（零权重退化不落到算术平均）")
    void 子任务全非活动时进度为零() {
        InMemoryTaskRepository repo = new InMemoryTaskRepository();
        Task parent = Task.create(PLAN_ID, TaskId.ofSequence(1), "父", null,
            WbsCode.of("1"), 1);
        parent.restoreIdentity(101L, 0);
        parent.changeStatus(com.bank.cutplan.task.domain.model.TaskStatus.IN_PROGRESS, 80);
        repo.save(parent);
        child(repo, 2, 101L, "1.1", 60, 100, false);
        child(repo, 3, 101L, "1.2", 60, 100, false);

        Map<Long, ProgressAggregator.ProgressRollup> agg =
            new ProgressAggregator(repo).aggregate(PLAN_ID);

        assertThat(agg.get(101L).percent()).isZero();
        assertThat(agg.get(101L).contributors()).isEmpty();
        assertThat(agg.get(101L).totalWeightMinutes()).isZero();
    }
}
