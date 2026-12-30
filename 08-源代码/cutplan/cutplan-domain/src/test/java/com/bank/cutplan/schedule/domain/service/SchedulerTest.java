package com.bank.cutplan.schedule.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.plan.domain.PlanCalendar;
import com.bank.cutplan.plan.domain.WorkPeriod;
import com.bank.cutplan.schedule.domain.model.ScheduleResult;
import com.bank.cutplan.schedule.domain.model.ScheduleResult.TaskShift;
import com.bank.cutplan.schedule.domain.model.ScheduleResult.ScheduleWarning;
import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.task.domain.model.ConstraintType;
import com.bank.cutplan.task.domain.model.DepType;
import com.bank.cutplan.task.domain.model.Dependency;
import com.bank.cutplan.task.domain.model.Duration;
import com.bank.cutplan.task.domain.model.DurationUnit;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.model.WbsCode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * T-S2-05：FS 正推（AND 语义、锁定基准、负 lag 降级）。
 */
class SchedulerTest {

    private static final Instant PROJECT_START = Instant.parse("2026-12-20T09:00:00Z");
    private static final long PLAN_ID = 1L;

    private static Task task(long pk, String start, String finish) {
        Task t = Task.create(PLAN_ID, TaskId.ofSequence(pk + 1), "T" + pk, null,
            WbsCode.root(1), 1);
        t.restoreIdentity(pk, 0);
        t.changeTime(TimeRange.of(Instant.parse(start), Instant.parse(finish)),
            ChangeCause.MANUAL, true);
        return t;
    }

    private static Dependency fs(long pred, long succ, int lag) {
        return Dependency.create(PLAN_ID, pred, succ, DepType.FS, lag);
    }

    /** 用任务集合与依赖跑一次正推，返回结果。 */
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

    /** 用指定的日历跑一次正推（日历与时间口径不同的用例走这个）。 */
    private static ScheduleResult runWith(PlanCalendar calendar, List<Task> tasks,
                                          List<Dependency> deps, List<Long> seeds) {
        List<Long> pks = new ArrayList<>();
        Map<Long, Task> byPk = new LinkedHashMap<>();
        for (Task t : tasks) {
            pks.add(t.id());
            byPk.put(t.id(), t);
        }
        DependencyGraph graph = DependencyGraph.build(pks, deps);
        Scheduler scheduler = new Scheduler(CalendarCalculator.of(calendar), ConstraintPolicy.none());
        return scheduler.forwardPass(
            TopoSort.of(graph), graph, byPk, deps, seeds, PROJECT_START);
    }

    /** 用指定的约束策略跑一次正推。 */
    private static ScheduleResult runWithPolicy(ConstraintPolicy policy, Task a, Task b,
                                                List<Long> seeds) {
        List<Dependency> deps = List.of(fs(a.id(), b.id(), 0));
        List<Long> pks = List.of(a.id(), b.id());
        Map<Long, Task> byPk = new LinkedHashMap<>();
        byPk.put(a.id(), a);
        byPk.put(b.id(), b);
        DependencyGraph graph = DependencyGraph.build(pks, deps);
        Scheduler scheduler = new Scheduler(WorkingTimeCalculator.continuous(), policy);
        return scheduler.forwardPass(
            TopoSort.of(graph), graph, byPk, deps, seeds, PROJECT_START);
    }

    /** 5×8 日历：周一至周五 09:00–12:00 + 13:00–18:00。 */
    private static PlanCalendar workCalendar(List<LocalDate> holidays) {
        PlanCalendar cal = PlanCalendar.create(PLAN_ID, "5×8 工作日", 480,
            List.of(1, 2, 3, 4, 5),
            List.of(new WorkPeriod(LocalTime.of(9, 0), LocalTime.of(12, 0)),
                new WorkPeriod(LocalTime.of(13, 0), LocalTime.of(18, 0))),
            holidays);
        cal.restoreIdentity(77L);
        return cal;
    }

    private static ScheduleResult chainPush() {
        // A 被改成 09:00–10:30，B、C 应整体后移 30 分钟
        Task a = task(1, "2026-12-20T09:00:00Z", "2026-12-20T10:30:00Z");
        Task b = task(2, "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z");
        Task c = task(3, "2026-12-20T11:00:00Z", "2026-12-20T12:00:00Z");
        return run(List.of(a, b, c), List.of(fs(1, 2, 0), fs(2, 3, 0)), List.of(1L));
    }

    @Test
    @DisplayName("链式 A→B→C：A 推迟 30 分钟，B、C 依次后移且工时不变")
    void chainShiftsDownstream() {
        ScheduleResult result = chainPush();

        assertThat(after(result, 2).start()).isEqualTo(Instant.parse("2026-12-20T10:30:00Z"));
        assertThat(after(result, 2).finish()).isEqualTo(Instant.parse("2026-12-20T11:30:00Z"));
        assertThat(after(result, 3).start()).isEqualTo(Instant.parse("2026-12-20T11:30:00Z"));
        assertThat(after(result, 3).finish()).isEqualTo(Instant.parse("2026-12-20T12:30:00Z"));
        assertThat(result.closureSize()).isEqualTo(3);
        assertThat(result.conflicts()).isEmpty();
    }

    @Test
    @DisplayName("种子节点自己的时间不被重算：手改的时间是前提")
    void seedTimeIsKept() {
        ScheduleResult result = chainPush();

        assertThat(result.changes()).extracting(TaskShift::taskPk).doesNotContain(1L);
    }

    @Test
    @DisplayName("多个前置取最晚：lag 120 的那条决定后继开始")
    void multiplePredecessorsTakeLatest() {
        Task a = task(1, "2026-12-20T09:00:00Z", "2026-12-20T10:00:00Z");
        Task b = task(2, "2026-12-20T09:00:00Z", "2026-12-20T11:00:00Z");
        Task c = task(3, "2026-12-20T11:00:00Z", "2026-12-20T12:00:00Z");
        ScheduleResult result = run(List.of(a, b, c),
            List.of(fs(1, 3, 0), fs(2, 3, 120)), List.of(1L));

        // 2 号任务完成 11:00 + 120min = 13:00，晚于 1 号的 10:00
        assertThat(after(result, 3).start()).isEqualTo(Instant.parse("2026-12-20T13:00:00Z"));
        assertThat(after(result, 3).durationMinutes()).isEqualTo(60);
    }

    @Test
    @DisplayName("负 lag 允许后继在前置完成前开工，且工期不变")
    void negativeLagAllowsEarlyStart() {
        Task a = task(1, "2026-12-20T09:00:00Z", "2026-12-20T10:00:00Z");
        Task b = task(2, "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z");
        ScheduleResult result = run(List.of(a, b), List.of(fs(1, 2, -30)), List.of(1L));

        assertThat(after(result, 2).start()).isEqualTo(Instant.parse("2026-12-20T09:30:00Z"));
        assertThat(after(result, 2).durationMinutes()).isEqualTo(60);
        assertThat(result.warnings()).isEmpty();
    }

    @Test
    @DisplayName("负 lag 超过前置工期：压到前置开始并记 WARN，不产生负工期")
    void negativeLagClampedToPredecessorStart() {
        Task a = task(1, "2026-12-20T09:00:00Z", "2026-12-20T10:00:00Z");
        Task b = task(2, "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z");
        ScheduleResult result = run(List.of(a, b), List.of(fs(1, 2, -120)), List.of(1L));

        TimeRange shifted = after(result, 2);
        assertThat(shifted.start()).isEqualTo(Instant.parse("2026-12-20T09:00:00Z"));
        assertThat(shifted.durationMinutes()).isEqualTo(60);
        assertThat(result.warnings()).hasSize(1);
        assertThat(result.warnings().get(0).code())
            .isEqualTo(Scheduler.WARN_NEGATIVE_LAG_CLAMPED);
    }

    @Test
    @DisplayName("锁定节点不动：时间保持原值，也不出现在变更里")
    void lockedNodeIsNotMoved() {
        Task a = task(1, "2026-12-20T09:00:00Z", "2026-12-20T10:30:00Z");
        Task locked = task(2, "2026-12-20T11:00:00Z", "2026-12-20T12:00:00Z");
        locked.lockTime(true);
        ScheduleResult result = run(List.of(a, locked), List.of(fs(1, 2, 0)), List.of(1L));

        assertThat(result.changes()).extracting(TaskShift::taskPk).doesNotContain(2L);
        assertThat(result.conflicts()).isEmpty();
    }

    @Test
    @DisplayName("锁定节点被前置挤掉：记 CONSTRAINT_BROKEN 冲突，时间仍不改")
    void lockedNodeConflictIsReported() {
        Task a = task(1, "2026-12-20T09:00:00Z", "2026-12-20T11:00:00Z");
        Task locked = task(2, "2026-12-20T09:30:00Z", "2026-12-20T10:30:00Z");
        locked.lockTime(true);
        ScheduleResult result = run(List.of(a, locked), List.of(fs(1, 2, 0)), List.of(1L));

        assertThat(result.conflicts()).hasSize(1);
        assertThat(result.conflicts().get(0).taskPk()).isEqualTo(2L);
        assertThat(result.conflicts().get(0).type())
            .isEqualTo(ScheduleResult.ConflictType.CONSTRAINT_BROKEN);
        assertThat(result.changes()).extracting(TaskShift::taskPk).doesNotContain(2L);
    }

    /** 人工改过时间的任务（需求 4.26）：来源 MANUAL，可带 MSO 钉住开始。 */
    private static Task manual(long pk, String start, String finish, boolean pinned) {
        Task t = task(pk, start, finish);
        if (pinned) {
            t.changeConstraint(ConstraintType.MSO, Instant.parse(start));
        }
        t.markManualTime(7L);
        return t;
    }

    @Test
    @DisplayName("人工时间被前置挤掉：记 CONSTRAINT_BROKEN，时间不被静默覆盖")
    void manualTimeConflictIsReported() {
        Task a = task(1, "2026-12-20T09:00:00Z", "2026-12-20T11:00:00Z");
        Task manual = manual(2, "2026-12-20T09:30:00Z", "2026-12-20T10:30:00Z", true);
        ScheduleResult result = run(List.of(a, manual), List.of(fs(1, 2, 0)), List.of(1L));

        assertThat(result.conflicts()).hasSize(1);
        assertThat(result.conflicts().get(0).taskPk()).isEqualTo(2L);
        assertThat(result.conflicts().get(0).type())
            .isEqualTo(ScheduleResult.ConflictType.CONSTRAINT_BROKEN);
        assertThat(result.changes()).extracting(TaskShift::taskPk).doesNotContain(2L);
    }

    @Test
    @DisplayName("人工时间无约束兜底：MSO 缺位时也不被推走（否则人工值被抹且无人知）")
    void manualTimeWithoutConstraintIsStillKept() {
        Task a = task(1, "2026-12-20T09:00:00Z", "2026-12-20T11:00:00Z");
        Task manual = manual(2, "2026-12-20T09:30:00Z", "2026-12-20T10:30:00Z", false);
        ScheduleResult result = run(List.of(a, manual), List.of(fs(1, 2, 0)), List.of(1L));

        assertThat(result.conflicts()).extracting(ScheduleResult.ScheduleConflict::taskPk)
            .containsExactly(2L);
        assertThat(result.changes()).extracting(TaskShift::taskPk).doesNotContain(2L);
    }

    @Test
    @DisplayName("人工时间与前置不冲突：不报冲突也不产生变更，下游仍按人工完成时间推")
    void manualTimeKeptAndDownstreamFollowsIt() {
        Task a = task(1, "2026-12-20T09:00:00Z", "2026-12-20T09:30:00Z");
        Task manual = manual(2, "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z", true);
        Task next = task(3, "2026-12-20T10:00:00Z", "2026-12-20T10:30:00Z");
        ScheduleResult result = run(List.of(a, manual, next),
            List.of(fs(1, 2, 0), fs(2, 3, 0)), List.of(1L));

        assertThat(result.conflicts()).isEmpty();
        assertThat(result.changes()).extracting(TaskShift::taskPk).containsExactly(3L);
        assertThat(after(result, 3).start()).isEqualTo(Instant.parse("2026-12-20T11:00:00Z"));
    }

    @Test
    @DisplayName("闭包外任务一律不动：与本次编辑无关的任务不产生变更")
    void outsideClosureUntouched() {
        Task a = task(1, "2026-12-20T09:00:00Z", "2026-12-20T10:30:00Z");
        Task b = task(2, "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z");
        Task unrelated = task(9, "2026-12-21T09:00:00Z", "2026-12-21T10:00:00Z");
        ScheduleResult result = run(List.of(a, b, unrelated),
            List.of(fs(1, 2, 0)), List.of(1L));

        assertThat(result.changes()).extracting(TaskShift::taskPk)
            .containsExactly(2L);
        assertThat(result.closureSize()).isEqualTo(2);
    }

    @Test
    @DisplayName("里程碑工期为 0：开始等于完成")
    void milestoneHasZeroDuration() {
        Task a = task(1, "2026-12-20T09:00:00Z", "2026-12-20T10:30:00Z");
        Task m = Task.create(PLAN_ID, TaskId.ofSequence(2), "M2", null, WbsCode.root(2), 2);
        m.restoreIdentity(2L, 0);
        m.markMilestone(true);
        m.changeTime(TimeRange.of(Instant.parse("2026-12-20T10:00:00Z"),
            Instant.parse("2026-12-20T10:00:00Z")), ChangeCause.MANUAL, true);

        ScheduleResult result = run(List.of(a, m), List.of(fs(1, 2, 0)), List.of(1L));

        TimeRange shifted = after(result, 2);
        assertThat(shifted.start()).isEqualTo(Instant.parse("2026-12-20T10:30:00Z"));
        assertThat(shifted.start()).isEqualTo(shifted.finish());
    }

    @Test
    @DisplayName("无前置的新任务以计划开始为基准")
    void newTaskStartsAtProjectStart() {
        Task fresh = Task.create(PLAN_ID, TaskId.ofSequence(5), "新任务", null,
            WbsCode.root(5), 5);
        fresh.restoreIdentity(5L, 0);
        fresh.changeDuration(Duration.ofMinutes(90), DurationUnit.MINUTE);

        List<Long> seeds = List.of(5L);
        DependencyGraph graph = DependencyGraph.build(seeds, List.of());
        Map<Long, Task> byPk = new HashMap<>();
        byPk.put(5L, fresh);
        ScheduleResult result = Scheduler.continuous().forwardPass(
            TopoSort.of(graph), graph, byPk, List.of(), seeds, PROJECT_START);

        TimeRange shifted = after(result, 5);
        assertThat(shifted.start()).isEqualTo(PROJECT_START);
        assertThat(shifted.durationMinutes()).isEqualTo(90);
    }

    @Test
    @DisplayName("接入真实日历：周五 17:00 完成后继顺延到周一 09:00（跨周末）")
    void forwardPassRespectsCalendar() {
        Task a = task(1, "2026-12-25T16:00:00+08:00", "2026-12-25T18:00:00+08:00");
        Task b = task(2, "2026-12-25T17:00:00+08:00", "2026-12-25T18:00:00+08:00");
        ScheduleResult result = runWith(workCalendar(List.of()), List.of(a, b),
            List.of(fs(1, 2, 0)), List.of(1L));

        assertThat(after(result, 2).start())
            .isEqualTo(Instant.parse("2026-12-28T01:00:00Z"));   // 周一 09:00 +08:00
        assertThat(after(result, 2).finish())
            .isEqualTo(Instant.parse("2026-12-28T02:00:00Z"));
    }

    @Test
    @DisplayName("接入真实日历：节假日整天跳过，后续任务顺延到节后首个工作日")
    void forwardPassSkipsHoliday() {
        Task a = task(1, "2026-12-25T16:00:00+08:00", "2026-12-25T18:00:00+08:00");
        Task b = task(2, "2026-12-25T17:00:00+08:00", "2026-12-25T18:00:00+08:00");
        ScheduleResult result = runWith(
            workCalendar(List.of(LocalDate.of(2026, 12, 28))),
            List.of(a, b), List.of(fs(1, 2, 0)), List.of(1L));

        assertThat(after(result, 2).start())
            .isEqualTo(Instant.parse("2026-12-29T01:00:00Z"));   // 周二 09:00 +08:00
    }

    @Test
    @DisplayName("SNET 在正推中抬高开始：后继按约束时刻开工")
    void snetRaisesStartInsideForwardPass() {
        Task a = task(1, "2026-12-20T09:00:00Z", "2026-12-20T10:00:00Z");
        Task b = task(2, "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z");
        b.changeConstraint(ConstraintType.SNET, Instant.parse("2026-12-20T13:00:00Z"));
        ScheduleResult resolved = runWithPolicy(
            new ConstraintResolver(WorkingTimeCalculator.continuous()), a, b, List.of(1L));

        // 无约束时 B 保持原值（不产生变更项），有 SNET 时被抬到 13:00
        assertThat(resolved.changes()).extracting(TaskShift::taskPk).contains(2L);
        assertThat(after(resolved, 2).start()).isEqualTo(Instant.parse("2026-12-20T13:00:00Z"));
    }

    @Test
    @DisplayName("FNLT 被突破：正推只记告警，不把任务往前拽")
    void fnltWarnsWithoutMoving() {
        Task a = task(1, "2026-12-20T09:00:00Z", "2026-12-20T10:30:00Z");
        Task b = task(2, "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z");
        b.changeConstraint(ConstraintType.FNLT, Instant.parse("2026-12-20T11:00:00Z"));
        ScheduleResult result = runWithPolicy(
            new ConstraintResolver(WorkingTimeCalculator.continuous()), a, b, List.of(1L));

        assertThat(after(result, 2).start()).isEqualTo(Instant.parse("2026-12-20T10:30:00Z"));
        assertThat(result.warnings()).hasSize(1);
        assertThat(result.warnings().get(0).code()).isEqualTo(Scheduler.WARN_CONSTRAINT_VIOLATED);
    }

    @Test
    @DisplayName("MSO 约束日早于前置要求：告警但排程仍按约束日（G-77-1）")
    void msoBeforePredecessorWarns() {
        Task a = task(1, "2026-12-20T09:00:00Z", "2026-12-20T10:30:00Z");
        Task b = task(2, "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z");
        b.changeConstraint(ConstraintType.MSO, Instant.parse("2026-12-20T09:00:00Z"));
        ScheduleResult result = runWithPolicy(
            new ConstraintResolver(WorkingTimeCalculator.continuous()), a, b, List.of(1L));

        // 仍按 MSO 排到约束日（只告警不改排），但必须出告警且写明早 90 分钟
        assertThat(after(result, 2).start()).isEqualTo(Instant.parse("2026-12-20T09:00:00Z"));
        assertThat(result.warnings()).hasSize(1);
        assertThat(result.warnings().get(0).code()).isEqualTo(Scheduler.WARN_CONSTRAINT_VIOLATED);
        assertThat(result.warnings().get(0).detail()).contains("早于前置要求").contains("90 分钟");
    }

    @Test
    @DisplayName("MSO 约束日早于计划开始：被抬到计划开始并告警，不再静默改约束（G-77-1）")
    void msoBeforeProjectStartWarns() {
        Task a = task(1, "2026-12-20T09:00:00Z", "2026-12-20T10:30:00Z");
        Task b = task(2, "2026-12-20T10:00:00Z", "2026-12-20T11:00:00Z");
        b.changeConstraint(ConstraintType.MSO, Instant.parse("2026-12-19T09:00:00Z"));
        ScheduleResult result = runWithPolicy(
            new ConstraintResolver(WorkingTimeCalculator.continuous()), a, b, List.of(1L));

        assertThat(after(result, 2).start()).isEqualTo(Instant.parse("2026-12-20T09:00:00Z"));
        // 两条告警各自属实：① 完成比约束日晚 1440 分钟；② 被抬后仍早于前置要求 90 分钟
        assertThat(result.warnings()).hasSize(2);
        assertThat(result.warnings()).allMatch(
            w -> w.code().equals(Scheduler.WARN_CONSTRAINT_VIOLATED));
        assertThat(result.warnings()).extracting(ScheduleWarning::detail)
            .anyMatch(d -> d.contains("晚 1440 分钟"))
            .anyMatch(d -> d.contains("早于前置要求"));
    }

    @Test
    @DisplayName("5000 节点直链正推 < 200ms（整体 P95 ≤3s 的余量）")
    void largeChainPerformance() {
        int n = 5000;
        List<Task> tasks = new ArrayList<>(n);
        List<Long> pks = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            tasks.add(task(i, "2026-12-20T09:00:00Z", "2026-12-20T10:00:00Z"));
            pks.add((long) i);
        }
        List<Dependency> deps = new ArrayList<>();
        for (int i = 0; i + 1 < n; i++) {
            deps.add(fs(i, i + 1, 0));
        }
        long startNs = System.nanoTime();
        ScheduleResult result = run(tasks, deps, List.of(0L));
        long costMs = (System.nanoTime() - startNs) / 1_000_000;

        assertThat(result.changes()).hasSize(n - 1);
        assertThat(costMs).isLessThan(200);
    }
}
