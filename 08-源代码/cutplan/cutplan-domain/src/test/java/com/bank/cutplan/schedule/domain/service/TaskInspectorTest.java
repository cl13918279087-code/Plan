package com.bank.cutplan.schedule.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.plan.domain.PlanCalendar;
import com.bank.cutplan.plan.domain.WorkPeriod;
import com.bank.cutplan.schedule.domain.model.TaskInspection;
import com.bank.cutplan.schedule.domain.model.TaskInspection.DelaySource;
import com.bank.cutplan.schedule.domain.model.TaskInspection.DriverFactor;
import com.bank.cutplan.schedule.domain.model.TaskInspection.FactorKind;
import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.task.domain.model.ConstraintType;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 需求 V2.0 · 4.15：任务检查器（五类驱动因素 + 反事实 + 前置/日历归因）。
 *
 * <p>只钉「会静默算错又不报错」的分支：取错驱动前置、提前量符号反、
 * 日历提前量按工作分钟算成 0、锁定比推导更早却报成推后、归因把日历当依赖。
 */
class TaskInspectorTest {

    private static final long PLAN_ID = 1L;
    private static final ZoneId CST = ZoneId.of("Asia/Shanghai");
    /** 2027-01-04 是周一（2027-01-01 周五为节假日之外的元旦，已在日历里标为休息）。 */
    private static final String MON_0900 = "2027-01-04T09:00";
    private static final Instant PROJECT_START = cst(MON_0900);

    private static Instant cst(String local) {
        return LocalDateTime.parse(local).atZone(CST).toInstant();
    }

    private static Task task(long pk, String start, String finish) {
        Task t = Task.create(PLAN_ID, TaskId.ofSequence(pk + 1), "T" + pk, null,
            WbsCode.root(1), 1);
        t.restoreIdentity(pk, 0);
        if (start != null) {
            t.changeTime(TimeRange.of(cst(start), cst(finish)), ChangeCause.MANUAL, true);
        }
        return t;
    }

    private static Dependency fs(long pred, long succ, int lag) {
        return Dependency.create(PLAN_ID, pred, succ, DepType.FS, lag);
    }

    /** 5×8 日历：周一至周五 09:00–12:00 + 13:00–18:00。 */
    private static CalendarCalculator workCalendar() {
        PlanCalendar cal = PlanCalendar.create(PLAN_ID, "5×8", 480, List.of(1, 2, 3, 4, 5),
            List.of(new WorkPeriod(LocalTime.of(9, 0), LocalTime.of(12, 0)),
                new WorkPeriod(LocalTime.of(13, 0), LocalTime.of(18, 0))),
            List.of(LocalDate.of(2027, 1, 1)));
        cal.restoreIdentity(77L);
        return CalendarCalculator.of(cal);
    }

    private static TaskInspection inspect(List<Task> tasks, List<Dependency> deps, long pk,
                                          Instant projectStart) {
        Map<Long, Task> byPk = new LinkedHashMap<>();
        for (Task t : tasks) {
            byPk.put(t.id(), t);
        }
        CalendarCalculator clock = workCalendar();
        DependencyGraph graph = DependencyGraph.build(byPk.keySet(), deps);
        return new TaskInspector(clock, new ConstraintResolver(clock))
            .inspect(byPk.get(pk), graph, byPk, deps, projectStart);
    }

    private static DriverFactor factor(TaskInspection inspection, FactorKind kind) {
        return inspection.factors().stream().filter(f -> f.kind() == kind).findFirst().orElse(null);
    }

    @Test
    @DisplayName("驱动前置：取完成最晚的那条，反事实按次大前置算提前量，跨午休只算工作分钟")
    void drivenPredecessorWins() {
        Task a = task(10, "2027-01-04T09:00", "2027-01-04T10:00");
        Task b = task(11, "2027-01-04T09:00", "2027-01-04T15:00");
        Task t = task(12, "2027-01-04T15:30", "2027-01-04T16:30");
        List<Dependency> deps = List.of(fs(10, 12, 0), fs(11, 12, 30));

        TaskInspection inspection = inspect(List.of(a, b, t), deps, 12, PROJECT_START);

        DriverFactor pred = factor(inspection, FactorKind.DRIVEN_PREDECESSOR);
        assertThat(pred).as("必须有驱动前置因素").isNotNull();
        assertThat(pred.relatedTaskPk()).as("驱动前置应是完成更晚的 11").isEqualTo(11L);
        // 次大者：10 号完成 10:00 + lag 0 → 10:00；15:30 − 10:00 之间工作分钟 = 120 + 120 = 240
        assertThat(pred.gainMinutes()).as("若无驱动前置可提前的工作分钟 = 10:00→12:00 120 + 13:00→15:30 150").isEqualTo(270);
        assertThat(inspection.dominantSource()).isEqualTo(DelaySource.PREDECESSOR);
        assertThat(inspection.totalDelayMinutes()).as("自项目起点 09:00 起的工作分钟 = 180 + 150").isEqualTo(330);
    }

    @Test
    @DisplayName("日历顺延的提前量按自然分钟：周五 18:00 → 周一 09:00 报 3780，工作分钟为 0")
    void calendarShiftCountedInWallMinutes() {
        Instant friday1800 = cst("2027-01-08T18:00");
        Task t = task(20, "2027-01-11T09:00", "2027-01-11T10:00");

        TaskInspection inspection = inspect(List.of(t), List.of(), 20, friday1800);

        DriverFactor cal = factor(inspection, FactorKind.CALENDAR_SHIFT);
        assertThat(cal).as("必须有日历顺延因素").isNotNull();
        assertThat(cal.gainMinutes()).as("自然分钟 2 天 15 小时 = 3780").isEqualTo(3780);
        assertThat(cal.wallDelayMinutes()).isEqualTo(3780);
        assertThat(cal.detail()).as("同时点明工作分钟为 0，避免被读成可提前 3900 工作分钟")
            .contains("工作分钟 0");
        assertThat(factor(inspection, FactorKind.PROJECT_START)).as("无前置时由项目起点兜底")
            .isNotNull();
        assertThat(inspection.dominantSource()).isEqualTo(DelaySource.CALENDAR);
    }

    @Test
    @DisplayName("前置周五 18:00 收工、日历再挡到周一：归因必须是前置，不是日历")
    void predecessorBeatsCalendarWhenFinishingFridayEvening() {
        Task p = task(30, "2027-01-08T09:00", "2027-01-08T18:00");
        Task t = task(31, "2027-01-11T09:00", "2027-01-11T10:00");
        List<Dependency> deps = List.of(fs(30, 31, 0));

        TaskInspection inspection = inspect(List.of(p, t), deps, 31, PROJECT_START);

        assertThat(factor(inspection, FactorKind.CALENDAR_SHIFT)).as("日历确实又挡了一段").isNotNull();
        assertThat(inspection.dominantSource())
            .as("前置把它推到周五 18:00（约 4.4 天）比日历的 2.6 天更远，改依赖才有用")
            .isEqualTo(DelaySource.PREDECESSOR);
    }

    @Test
    @DisplayName("人工约束：MSO 把开始推到周二 10:00，提前量按工作分钟，归因是人工约束")
    void manualConstraintDrives() {
        Task t = task(40, "2027-01-05T10:00", "2027-01-05T11:00");
        t.changeConstraint(ConstraintType.MSO, cst("2027-01-05T10:00"));

        TaskInspection inspection = inspect(List.of(t), List.of(), 40, PROJECT_START);

        DriverFactor manual = factor(inspection, FactorKind.MANUAL_CONSTRAINT);
        assertThat(manual).as("必须有约束因素").isNotNull();
        assertThat(manual.at()).isEqualTo(cst("2027-01-05T10:00"));
        // 周一 09:00 → 周二 10:00 的工作分钟 = 480 + 60 = 540
        assertThat(manual.gainMinutes()).isEqualTo(540);
        assertThat(inspection.dominantSource()).isEqualTo(DelaySource.MANUAL_CONSTRAINT);
        assertThat(inspection.factors().get(0).kind()).as("因素按需求优先级排序")
            .isEqualTo(FactorKind.MANUAL_CONSTRAINT);
    }

    @Test
    @DisplayName("时间锁定：锁得比推导晚算推后；锁得比推导早不得报成推后")
    void lockOnlyDelaysWhenLaterThanDerived() {
        Task late = task(50, "2027-01-06T09:00", "2027-01-06T10:00");
        late.lockTime(true);
        DriverFactor lateFactor = factor(inspect(List.of(late), List.of(), 50, PROJECT_START),
            FactorKind.TIME_LOCK);
        assertThat(lateFactor).isNotNull();
        assertThat(lateFactor.gainMinutes()).as("周一 09:00 → 周三 09:00").isEqualTo(960);

        Task early = task(51, "2027-01-04T08:00", "2027-01-04T09:00");
        early.lockTime(true);
        TaskInspection earlyInspection = inspect(List.of(early), List.of(), 51, PROJECT_START);
        DriverFactor earlyFactor = factor(earlyInspection, FactorKind.TIME_LOCK);
        assertThat(earlyFactor).as("锁定早于推导也要列出（用户得知道是锁定在管它）").isNotNull();
        assertThat(earlyFactor.gainMinutes()).as("不得给出负提前量").isZero();
        assertThat(earlyInspection.dominantSource())
            .as("锁定不是推迟原因，归因不能落到 TIME_LOCK").isNotEqualTo(DelaySource.TIME_LOCK);
    }

    @Test
    @DisplayName("未排期任务：不给因素、不给 0 时刻，避免前端把它画在项目起点上")
    void unscheduledTaskHasNoFactors() {
        Task t = task(60, null, null);

        TaskInspection inspection = inspect(List.of(t), List.of(), 60, PROJECT_START);

        assertThat(inspection.scheduled()).isFalse();
        assertThat(inspection.plannedStart()).isNull();
        assertThat(inspection.plannedFinish()).isNull();
        assertThat(inspection.factors()).isEmpty();
        assertThat(inspection.dominantSource()).isNull();
        assertThat(inspection.totalDelayMinutes()).isZero();
    }

    @Test
    @DisplayName("约束未造成推后仍要列出且提前量为 0：SNET 早于推导值时不能算成人工推迟")
    void constraintNotDelayingStillListed() {
        Task t = task(70, "2027-01-06T09:00", "2027-01-06T10:00");
        t.changeConstraint(ConstraintType.SNET, cst("2027-01-04T09:00"));

        TaskInspection inspection = inspect(List.of(t), List.of(), 70, PROJECT_START);

        DriverFactor manual = factor(inspection, FactorKind.MANUAL_CONSTRAINT);
        assertThat(manual).as("约束存在就要让用户看见").isNotNull();
        assertThat(manual.gainMinutes()).isZero();
        assertThat(manual.detail()).contains("未造成推后");
        assertThat(factor(inspection, FactorKind.PROJECT_START))
            .as("SNET 没生效时下界仍是项目起点").isNotNull();
        assertThat(inspection.dominantSource()).isNotEqualTo(DelaySource.MANUAL_CONSTRAINT);
    }

    @Test
    @DisplayName("前置在任务表里缺失时必须跳过：不得 NPE，也不得把它当驱动前置")
    void predecessorMissingFromTaskMapIsSkipped() {
        Task t = task(80, "2027-01-04T09:00", "2027-01-04T10:00");
        DependencyGraph graph = DependencyGraph.build(List.of(80L, 81L),
            List.of(fs(81, 80, 0)));
        Map<Long, Task> byPk = new LinkedHashMap<>();
        byPk.put(80L, t);
        CalendarCalculator clock = workCalendar();

        TaskInspection inspection = new TaskInspector(clock, new ConstraintResolver(clock))
            .inspect(t, graph, byPk, List.of(fs(81, 80, 0)), PROJECT_START);

        assertThat(factor(inspection, FactorKind.DRIVEN_PREDECESSOR)).isNull();
        assertThat(factor(inspection, FactorKind.PROJECT_START)).isNotNull();
        assertThat(inspection.dominantSource()).isEqualTo(DelaySource.PROJECT_START);
    }
}
