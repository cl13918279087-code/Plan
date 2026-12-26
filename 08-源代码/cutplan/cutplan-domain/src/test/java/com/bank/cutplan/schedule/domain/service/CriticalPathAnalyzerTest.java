package com.bank.cutplan.schedule.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.plan.domain.PlanCalendar;
import com.bank.cutplan.plan.domain.WorkPeriod;
import com.bank.cutplan.schedule.domain.model.CriticalPathResult;
import com.bank.cutplan.schedule.domain.model.CriticalPathResult.TaskFloat;
import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.task.domain.model.DepType;
import com.bank.cutplan.task.domain.model.Dependency;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.model.WbsCode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 需求 V2.0 · 4.13.1：CPM 逆推（LS/LF/TF、关键路径、不可行、按工作日计时差）。
 */
class CriticalPathAnalyzerTest {

    private static final long PLAN_ID = 1L;
    private static final ZoneId CST = ZoneId.of("Asia/Shanghai");

    /** 计划时区下的本地时刻 → 绝对时刻。 */
    private static Instant cst(String local) {
        return LocalDateTime.parse(local).atZone(CST).toInstant();
    }

    private static Task task(long pk, String start, String finish) {
        Task t = Task.create(PLAN_ID, TaskId.ofSequence(pk + 1), "T" + pk, null,
            WbsCode.root(1), 1);
        t.restoreIdentity(pk, 0);
        t.changeTime(TimeRange.of(cst(start), cst(finish)), ChangeCause.MANUAL, true);
        return t;
    }

    private static Dependency fs(long pred, long succ, int lag) {
        return Dependency.create(PLAN_ID, pred, succ, DepType.FS, lag);
    }

    private static CriticalPathResult analyze(WorkingTimeCalculator clock, List<Task> tasks,
                                              List<Dependency> deps) {
        return analyzeWith(new CriticalPathAnalyzer(clock), tasks, deps);
    }

    private static CriticalPathResult analyzeWith(CriticalPathAnalyzer analyzer, List<Task> tasks,
                                                  List<Dependency> deps) {
        List<Long> pks = new ArrayList<>();
        Map<Long, Task> byPk = new LinkedHashMap<>();
        for (Task t : tasks) {
            pks.add(t.id());
            byPk.put(t.id(), t);
        }
        DependencyGraph graph = DependencyGraph.build(pks, deps);
        return analyzer.analyze(TopoSort.of(graph), graph, byPk, deps);
    }

    private static CriticalPathResult analyzeContinuous(List<Task> tasks, List<Dependency> deps) {
        return analyzeWith(CriticalPathAnalyzer.continuous(), tasks, deps);
    }

    /** 5×8 日历：周一至周五 09:00–12:00 + 13:00–18:00（默认时区 Asia/Shanghai）。 */
    private static CalendarCalculator workCalendar() {
        PlanCalendar cal = PlanCalendar.create(PLAN_ID, "5×8 工作日", 480,
            List.of(1, 2, 3, 4, 5),
            List.of(new WorkPeriod(LocalTime.of(9, 0), LocalTime.of(12, 0)),
                new WorkPeriod(LocalTime.of(13, 0), LocalTime.of(18, 0))),
            List.of(LocalDate.of(2027, 1, 1)));
        cal.restoreIdentity(77L);
        return CalendarCalculator.of(cal);
    }

    private static TaskFloat of(CriticalPathResult result, long pk) {
        TaskFloat f = result.tasks().get(pk);
        assertThat(f).as("任务 %s 应参与分析", pk).isNotNull();
        return f;
    }

    @Test
    @DisplayName("并行分支缩短非关键分支：关键路径不变")
    void shorterNonCriticalBranchKeepsCriticalPath() {
        // A 1h → B 1h（短）/ C 3h（长）；项目完工 = C 的 13:00
        List<Task> tasks = List.of(
            task(1, "2026-12-21T09:00", "2026-12-21T10:00"),
            task(2, "2026-12-21T10:00", "2026-12-21T11:00"),
            task(3, "2026-12-21T10:00", "2026-12-21T13:00"));
        List<Dependency> deps = List.of(fs(1, 2, 0), fs(1, 3, 0));

        CriticalPathResult result = analyzeContinuous(tasks, deps);

        assertThat(result.critical()).containsExactly(1L, 3L);
        assertThat(of(result, 2).totalFloatMinutes()).isEqualTo(120);
        assertThat(of(result, 2).critical()).isFalse();
        assertThat(result.infeasible()).isEmpty();
    }

    @Test
    @DisplayName("缩短关键分支使其短于另一分支：关键路径切换")
    void shorteningCriticalBranchSwitchesPath() {
        // A 1h → B 1h（原非关键）/ C 1.5h（原关键）；把 C 压到 45 分钟后 B 变关键
        List<Task> tasks = List.of(
            task(1, "2026-12-21T09:00", "2026-12-21T10:00"),
            task(2, "2026-12-21T10:00", "2026-12-21T11:00"),
            task(3, "2026-12-21T10:00", "2026-12-21T10:45"));
        List<Dependency> deps = List.of(fs(1, 2, 0), fs(1, 3, 0));

        CriticalPathResult result = analyzeContinuous(tasks, deps);

        assertThat(result.critical()).containsExactly(1L, 2L);
        assertThat(of(result, 3).totalFloatMinutes()).isEqualTo(15);
        assertThat(result.isCritical(3L)).isFalse();
    }

    @Test
    @DisplayName("两条分支等长：两条关键路径全部标出，不返回单条")
    void equalBranchesMarkAllCriticalPaths() {
        List<Task> tasks = List.of(
            task(1, "2026-12-21T09:00", "2026-12-21T10:00"),
            task(2, "2026-12-21T10:00", "2026-12-21T11:00"),
            task(3, "2026-12-21T10:00", "2026-12-21T11:00"));
        List<Dependency> deps = List.of(fs(1, 2, 0), fs(1, 3, 0));

        CriticalPathResult result = analyzeContinuous(tasks, deps);

        assertThat(result.critical()).containsExactly(1L, 2L, 3L);
        assertThat(result.tasks().values()).allMatch(f -> f.totalFloatMinutes() == 0);
    }

    @Test
    @DisplayName("跨周末时差按工作日计：下游周一 09:00 才开工 → 时差 420 工作分钟")
    void floatIsCountedInWorkingMinutesAcrossWeekend() {
        // 周五 09:00–10:00，后继周一 09:00–11:00；最晚拖动到周五 17:00 仍不影响后继，时差 420 工作分钟
        List<Task> tasks = List.of(
            task(1, "2026-12-25T09:00", "2026-12-25T10:00"),
            task(2, "2026-12-28T09:00", "2026-12-28T11:00"));
        List<Dependency> deps = List.of(fs(1, 2, 0));

        CriticalPathResult result = analyze(workCalendar(), tasks, deps);

        TaskFloat a = of(result, 1);
        assertThat(a.lateStart()).isEqualTo(cst("2026-12-25T17:00"));
        // ES 09:00 → LS 17:00：09:00–12:00 = 180，13:00–17:00 = 240，合计 420；
        // 若按自然分钟算（Fri 09:00 → Mon 09:00）会算成 4320，关键任务会被误判为有时差
        assertThat(a.totalFloatMinutes()).isEqualTo(420);
        assertThat(a.critical()).isFalse();
        assertThat(of(result, 2).critical()).isTrue();
    }

    @Test
    @DisplayName("工作分钟统计只算工作日工作时段，区间外与倒序不计")
    void workingMinutesBetweenOnlyCountsWorkingPeriods() {
        CalendarCalculator cal = workCalendar();

        // 周五 10:00 → 周一 09:00：120（上午）+ 300（下午）= 420
        assertThat(cal.workingMinutesBetween(cst("2026-12-25T10:00"),
            cst("2026-12-28T09:00"), null)).isEqualTo(420);
        // 同一天跨午休：11:00–14:00 → 60 + 60 = 120
        assertThat(cal.workingMinutesBetween(cst("2026-12-21T11:00"),
            cst("2026-12-21T14:00"), null)).isEqualTo(120);
        // 非工作时段/周末：周六全天 0，周五 18:00 → 周一 09:00 为 0
        assertThat(cal.workingMinutesBetween(cst("2026-12-26T09:00"),
            cst("2026-12-26T18:00"), null)).isZero();
        assertThat(cal.workingMinutesBetween(cst("2026-12-25T18:00"),
            cst("2026-12-28T09:00"), null)).isZero();
        // 倒序与零长返回 0（不能返回负数把时差算反）
        assertThat(cal.workingMinutesBetween(cst("2026-12-28T09:00"),
            cst("2026-12-25T10:00"), null)).isZero();
        assertThat(cal.workingMinutesBetween(cst("2026-12-21T09:00"),
            cst("2026-12-21T09:00"), null)).isZero();
        // 节假日（元旦周五）不计
        assertThat(cal.workingMinutesBetween(cst("2027-01-01T09:00"),
            cst("2027-01-01T18:00"), null)).isZero();
    }

    @Test
    @DisplayName("连续日历的工作分钟等于自然分钟，倒序为 0")
    void continuousWorkingMinutesIsNaturalDuration() {
        WorkingTimeCalculator clock = WorkingTimeCalculator.continuous();

        assertThat(clock.workingMinutesBetween(cst("2026-12-25T10:00"),
            cst("2026-12-28T09:00"), null)).isEqualTo(4260);
        assertThat(clock.workingMinutesBetween(cst("2026-12-28T09:00"),
            cst("2026-12-25T10:00"), null)).isZero();
    }

    @Test
    @DisplayName("锁定任务参与关键路径：ES/EF 就是锁定值")
    void lockedTaskParticipates() {
        List<Task> tasks = List.of(
            task(1, "2026-12-21T09:00", "2026-12-21T10:00"),
            task(2, "2026-12-21T10:00", "2026-12-21T11:00"));
        tasks.get(0).lockTime(true);
        List<Dependency> deps = List.of(fs(1, 2, 0));

        CriticalPathResult result = analyzeContinuous(tasks, deps);

        assertThat(result.critical()).containsExactly(1L, 2L);
        assertThat(of(result, 1).earlyStart()).isEqualTo(cst("2026-12-21T09:00"));
    }

    @Test
    @DisplayName("锁定时间晚于后继要求：负时差单列不可行，不混入关键路径")
    void lateLockedTaskIsInfeasibleNotCritical() {
        // A 09:00–10:00 锁定，B 08:00–09:00 依赖 A（数据上已互相矛盾）
        List<Task> tasks = List.of(
            task(1, "2026-12-21T09:00", "2026-12-21T10:00"),
            task(2, "2026-12-21T08:00", "2026-12-21T09:00"));
        tasks.get(0).lockTime(true);
        List<Dependency> deps = List.of(fs(1, 2, 0));

        CriticalPathResult result = analyzeContinuous(tasks, deps);

        assertThat(result.infeasible()).containsExactly(1L);
        assertThat(result.critical()).doesNotContain(1L);
        assertThat(of(result, 1).totalFloatMinutes()).isEqualTo(-60);
        assertThat(of(result, 1).infeasible()).isTrue();
    }

    @Test
    @DisplayName("lag 进入逆推：A→B 带 30 分钟 lag 时 A 的最晚完成要再提前 30")
    void lagIsSubtractedInBackwardPass() {
        List<Task> tasks = List.of(
            task(1, "2026-12-21T09:00", "2026-12-21T10:00"),
            task(2, "2026-12-21T10:30", "2026-12-21T11:30"));
        List<Dependency> deps = List.of(fs(1, 2, 30));

        CriticalPathResult result = analyzeContinuous(tasks, deps);

        assertThat(of(result, 1).lateFinish()).isEqualTo(cst("2026-12-21T10:00"));
        assertThat(of(result, 1).totalFloatMinutes()).isZero();
        assertThat(result.critical()).containsExactly(1L, 2L);
    }

    @Test
    @DisplayName("唯一末端任务即项目完工：前置的时差来自中间的空档")
    void slackBeforeTerminalTaskBecomesFloat() {
        List<Task> tasks = List.of(
            task(1, "2026-12-21T09:00", "2026-12-21T10:00"),
            task(2, "2026-12-21T12:00", "2026-12-21T13:00"));
        List<Dependency> deps = List.of(fs(1, 2, 0));

        CriticalPathResult result = analyzeContinuous(tasks, deps);

        assertThat(of(result, 1).totalFloatMinutes()).isEqualTo(120);
        assertThat(of(result, 2).totalFloatMinutes()).isZero();
        assertThat(result.critical()).containsExactly(2L);
    }

    @Test
    @DisplayName("未排期任务不参与分析，也不阻断逆推；全空返回空结果")
    void unscheduledTasksAreIgnored() {
        Task scheduled = task(1, "2026-12-21T09:00", "2026-12-21T10:00");
        Task unscheduled = Task.create(PLAN_ID, TaskId.ofSequence(9), "未排期", null,
            WbsCode.root(1), 2);
        unscheduled.restoreIdentity(2L, 0);
        List<Dependency> deps = List.of(fs(1, 2, 0));

        CriticalPathResult result = analyzeContinuous(
            List.of(scheduled, unscheduled), deps);

        assertThat(result.tasks()).containsOnlyKeys(1L);
        assertThat(result.critical()).containsExactly(1L);
        assertThat(result.isCritical(999L)).as("未参与分析的任务不能报成关键").isFalse();

        CriticalPathResult empty = analyzeContinuous(List.of(unscheduled), List.of());
        assertThat(empty.tasks()).isEmpty();
        assertThat(empty.critical()).isEmpty();
        assertThat(empty.infeasible()).isEmpty();
    }
}
