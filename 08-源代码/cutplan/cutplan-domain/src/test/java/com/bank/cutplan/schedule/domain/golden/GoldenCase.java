package com.bank.cutplan.schedule.domain.golden;

import com.bank.cutplan.plan.domain.PlanCalendar;
import com.bank.cutplan.plan.domain.WorkPeriod;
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
import java.util.List;
import java.util.Map;

/**
 * 一条黄金用例（T-S2-13）。
 *
 * <p>设计 §6 的要求：每个用例含 input（任务 + 依赖 + 日历）、seeds、
 * expected（每个任务的 start/finish）。这三条正好对应下面三块内容——
 * 用例本身就是一份「需求歧义的裁决依据」，业务方逐条签字确认。
 *
 * <p>用例数据放在 JSON 里而不是写死在测试代码里：签字的对象是数据文件，
 * 不是一段 Java。规则改动时先改数据再跑，用例的「期望」与「实际」一眼可比。
 */
public record GoldenCase(
    String id,
    String name,
    String description,
    CalendarSpec calendar,
    Instant projectStart,
    List<TaskSpec> tasks,
    List<DepSpec> dependencies,
    List<Long> seeds,
    Map<Long, ExpectedTime> expected,
    List<Long> expectedConflictTasks,
    GenerateSpec generate,
    BudgetSpec budget
) {

    public GoldenCase {
        tasks = tasks == null ? List.of() : List.copyOf(tasks);
        dependencies = dependencies == null ? List.of() : List.copyOf(dependencies);
        seeds = seeds == null ? List.of() : List.copyOf(seeds);
        expected = expected == null ? Map.of() : Map.copyOf(expected);
        expectedConflictTasks = expectedConflictTasks == null
            ? List.of() : List.copyOf(expectedConflictTasks);
    }

    /** 黄金用例所属计划的固定主键（用例只关心排程规则，不关心计划身份）。 */
    public static final long PLAN_ID = 1L;

    /**
     * 构造用例里的日历。
     *
     * @param type {@code continuous} 表示 7×24 全天候；{@code work} 表示自定义工作日与时段
     */
    public PlanCalendar buildCalendar() {
        CalendarSpec spec = calendar == null ? defaultCalendar() : calendar;
        if ("continuous".equals(spec.type())) {
            PlanCalendar cal = PlanCalendar.continuous(PLAN_ID, "黄金用例 7×24");
            cal.restoreIdentity(1L);
            return cal;
        }
        List<WorkPeriod> periods = new ArrayList<>();
        for (PeriodSpec period : spec.workPeriods()) {
            periods.add(new WorkPeriod(LocalTime.parse(period.start()),
                LocalTime.parse(period.end())));
        }
        PlanCalendar cal = PlanCalendar.create(PLAN_ID, "黄金用例工作日历",
            spec.dayMinutes(), spec.workWeek(), periods, spec.holidays());
        cal.restoreIdentity(1L);
        return cal;
    }

    private static CalendarSpec defaultCalendar() {
        return new CalendarSpec("continuous", 1440, List.of(1, 2, 3, 4, 5, 6, 7),
            List.of(new PeriodSpec("00:00:00", "23:59:00")), List.of());
    }

    /** 构造用例里的任务。 */
    public List<Task> buildTasks() {
        if (generate != null) {
            return generateChainTasks();
        }
        List<Task> result = new ArrayList<>();
        for (TaskSpec spec : tasks) {
            Task task = Task.create(PLAN_ID, TaskId.ofSequence(spec.pk() + 1), spec.name(),
                null, WbsCode.root((int) spec.pk()), (int) spec.pk());
            task.restoreIdentity(spec.pk(), 0);
            if (spec.milestone()) {
                task.markMilestone(true);
            }
            if (spec.start() != null && spec.finish() != null) {
                task.changeTime(TimeRange.of(Instant.parse(spec.start()),
                    Instant.parse(spec.finish())), com.bank.cutplan.task.domain.model.ChangeCause.MANUAL,
                    true);
            } else if (spec.durationMinutes() > 0) {
                task.changeDuration(Duration.of(spec.durationMinutes(), DurationUnit.MINUTE),
                    DurationUnit.MINUTE);
            }
            if (spec.locked()) {
                task.lockTime(true);
            }
            if (spec.constraintType() != null) {
                task.changeConstraint(ConstraintType.valueOf(spec.constraintType()),
                    spec.constraintDate() == null ? null : Instant.parse(spec.constraintDate()));
            }
            result.add(task);
        }
        return result;
    }

    /** 构造用例里的依赖。 */
    public List<Dependency> buildDependencies() {
        List<Dependency> result = new ArrayList<>();
        if (generate != null) {
            for (int i = 0; i + 1 < generate.size(); i++) {
                result.add(Dependency.create(PLAN_ID, (long) i, (long) (i + 1),
                    DepType.FS, 0));
            }
            return result;
        }
        for (DepSpec spec : dependencies) {
            result.add(Dependency.create(PLAN_ID, spec.pred(), spec.succ(),
                spec.type(), spec.lagMinutes()));
        }
        return result;
    }

    /**
     * 生成基准用例的任务链。
     *
     * <p>全部任务从同一时刻起算，重算后第 i 个顺延 i 个工期——
     * 这条链是最长的下游闭包，能把闭包与正推的常数因子压出来。
     */
    private List<Task> generateChainTasks() {
        int size = generate.size();
        int duration = generate.durationMinutes();
        Instant start = projectStart;
        List<Task> result = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            Task task = Task.create(PLAN_ID, TaskId.ofSequence(i + 1), "N" + i, null,
                WbsCode.root(i + 1), i + 1);
            task.restoreIdentity((long) i, 0);
            task.changeTime(TimeRange.of(start, start.plusSeconds(duration * 60L)),
                com.bank.cutplan.task.domain.model.ChangeCause.MANUAL, true);
            result.add(task);
        }
        return result;
    }

    /** 日历规格。 */
    public record CalendarSpec(
        String type,
        int dayMinutes,
        List<Integer> workWeek,
        List<PeriodSpec> workPeriods,
        List<LocalDate> holidays
    ) {
    }

    /** 工作时段。 */
    public record PeriodSpec(String start, String end) {
    }

    /** 任务输入。 */
    public record TaskSpec(
        long pk,
        String name,
        String start,
        String finish,
        int durationMinutes,
        boolean locked,
        String constraintType,
        String constraintDate,
        boolean milestone
    ) {
    }

    /** 依赖输入。 */
    public record DepSpec(long pred, long succ, String type, int lagMinutes) {
    }

    /** 期望结果：某个任务重算后的开始与完成时刻。 */
    public record ExpectedTime(String start, String finish) {
    }

    /**
     * 生成的用例（5000 任务基准用）。
     *
     * <p>基准用例的输入有 5000 个任务，写成 JSON 文件既难读又难 diff，
     * 用「生成规则」描述更合适：规则变了，期望值要跟着改。
     */
    public record GenerateSpec(String kind, int size, int durationMinutes) {
    }

    /** 性能预算：墙钟总耗时与纯计算耗时的上限（毫秒）。 */
    public record BudgetSpec(Long totalMs, Long computeMs) {
    }
}
