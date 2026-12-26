package com.bank.cutplan.schedule.domain.service;

import com.bank.cutplan.schedule.domain.model.TaskInspection;
import com.bank.cutplan.schedule.domain.model.TaskInspection.DelaySource;
import com.bank.cutplan.schedule.domain.model.TaskInspection.DriverFactor;
import com.bank.cutplan.schedule.domain.model.TaskInspection.FactorKind;
import com.bank.cutplan.task.domain.model.Dependency;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TimeRange;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 任务检查器（需求 V2.0 · 4.15 / F-4.15.1 ~ F-4.15.3）。
 *
 * <p>回答「这个任务为什么排在这里」，按优先级给出五类驱动因素，并对每条给出反事实
 * 「若无此因素可提前多少分钟」。计算链路与 {@link Scheduler} 的正推严格同构，否则
 * 解释与排程会各说一套：
 * <pre>
 * raw      = max(各前置完成 + lag, 项目起点)
 * aligned  = clock.alignStart(raw)              —— 日历顺延
 * constrained = constraints.adjustStart(task, aligned) —— 人工约束
 * </pre>
 *
 * <p>三条口径（改动会让解释整体失真）：
 * <ul>
 *   <li><b>前置因素只认「真正决定开始」的那一条</b>：取 (完成 + lag) 最大者；
 *       其它前置早于项目起点时不列，否则用户会看到一串「可提前 0 分钟」的噪声；</li>
 *   <li><b>日历顺延按自然分钟计提前量</b>：周五 18:00 顺延到周一 09:00 挡了 3780 自然分钟，
 *       其中工作分钟为 0。只报工作分钟会让日历因素永远显示 0，用户看不出是日历在拖；</li>
 *   <li><b>锁定晚于推导才叫「推后」</b>：锁定值早于推导时锁定反而是提前，不能报成推迟。</li>
 * </ul>
 *
 * <p>已知缺口（登记在切片 S-08 文档）：约束的「操作人」在 {@code sch_task} 无列、在审计里
 * 也不是按任务可直接取的，需应用层查 {@code audit_entry} 后回填，本类不返回（随 S-08e）。
 * 「跨了哪些非工作日」已由 {@link WorkingTimeCalculator#nonWorkingDatesBetween} 提供，
 * 挂在 CALENDAR_SHIFT 因素的 {@code nonWorkingDates} 上。
 */
public final class TaskInspector {

    private final WorkingTimeCalculator clock;
    private final ConstraintPolicy constraints;

    public TaskInspector(WorkingTimeCalculator clock, ConstraintPolicy constraints) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.constraints = Objects.requireNonNull(constraints, "constraints");
    }

    /**
     * 检查一个任务。
     *
     * @param task         被检查任务
     * @param graph        依赖图（取前置用）
     * @param tasksByPk    计划内全部任务（读前置当前完成时间，与正推同源）
     * @param deps         全部依赖（取 lag 用）
     * @param projectStart 计划开始时刻
     */
    public TaskInspection inspect(Task task, DependencyGraph graph, Map<Long, Task> tasksByPk,
                                  List<Dependency> deps, Instant projectStart) {
        Objects.requireNonNull(task, "task");
        Objects.requireNonNull(graph, "graph");
        Objects.requireNonNull(tasksByPk, "tasksByPk");
        Objects.requireNonNull(deps, "deps");
        Objects.requireNonNull(projectStart, "projectStart");

        TimeRange planned = task.planTime();
        if (planned == null) {
            return TaskInspection.unscheduled(task.id());
        }

        long pk = task.id();
        Long calendarId = task.calendarId();
        PredScan scan = scanPredecessors(pk, graph, tasksByPk, deps, projectStart);

        Instant raw = scan.required == null || scan.required.isBefore(projectStart)
            ? projectStart : scan.required;
        Instant aligned = clock.alignStart(raw, calendarId);
        Instant constrained = constraints.adjustStart(task, aligned);

        List<DriverFactor> factors = new ArrayList<>(5);
        long constraintGain = 0;
        long predWall = 0;
        long calendarGain = 0;
        long lockGain = 0;

        Step manual = manualStep(task, aligned, constrained, calendarId);
        if (manual != null) {
            constraintGain = manual.gain;
            factors.add(manual.factor);
        }
        Step pred = predStep(task, scan, raw, deps, tasksByPk, calendarId, projectStart);
        if (pred != null) {
            predWall = pred.wall;
            factors.add(pred.factor);
        }
        if (aligned.isAfter(raw)) {
            calendarGain = Duration.between(raw, aligned).toMinutes();
            factors.add(new DriverFactor(FactorKind.CALENDAR_SHIFT, null, aligned,
                calendarGain, calendarGain,
                clock.nonWorkingDatesBetween(raw, aligned, calendarId),
                "候选开工 " + raw + " 落在非工作时段，顺延到 " + aligned
                    + "，跨 " + calendarGain + " 自然分钟（其中工作分钟 "
                    + clock.workingMinutesBetween(raw, aligned, calendarId) + "）"));
        }
        if (task.isTimeLocked()) {
            lockGain = gainMinutes(aligned, planned.start(), calendarId);
            factors.add(new DriverFactor(FactorKind.TIME_LOCK, null, planned.start(), lockGain, 0,
                lockGain > 0
                    ? "时间锁定在 " + planned.start() + "，较推导值 " + aligned + " 推后 "
                        + lockGain + " 工作分钟"
                    : "时间锁定在 " + planned.start() + "，未造成推后"));
        }
        boolean predDrives = pred != null;
        if (!predDrives && constraintGain == 0 && lockGain == 0) {
            factors.add(new DriverFactor(FactorKind.PROJECT_START, null, projectStart, 0, 0,
                "无前置与约束驱动，由项目起点 " + projectStart + " 决定"));
        }

        DelaySource dominant = dominantSource(constraintGain, lockGain, predWall, calendarGain,
            predDrives);
        long totalDelay = planned.start().isAfter(projectStart)
            ? clock.workingMinutesBetween(projectStart, planned.start(), calendarId) : 0;
        return new TaskInspection(pk, planned.start(), planned.finish(), List.copyOf(factors),
            dominant, totalDelay);
    }

    /** 人工约束（SNET/MSO/MFO）：只有约束值确实与日历顺延结果不同才列；FNLT 只管告警不列。 */
    private Step manualStep(Task task, Instant aligned, Instant constrained, Long calendarId) {
        if (task.constraintType() == null || task.constraintDate() == null
            || !task.constraintType().requiresDate()) {
            return null;
        }
        long gain = gainMinutes(aligned, constrained, calendarId);
        String detail = gain > 0
            ? task.constraintType() + " 指定 " + task.constraintDate() + "，较推导值 " + aligned
                + " 推后 " + gain + " 工作分钟"
            : task.constraintType() + " 为 " + task.constraintDate() + "，未造成推后（推导值 "
                + aligned + "）";
        return new Step(constrained, gain, 0, new DriverFactor(FactorKind.MANUAL_CONSTRAINT, null,
            task.constraintDate(), gain, 0, detail));
    }

    /** 驱动前置：只有 (完成 + lag) 不早于项目起点时才叫驱动，反事实用次大前置重算。 */
    private Step predStep(Task task, PredScan scan, Instant raw, List<Dependency> deps,
                          Map<Long, Task> tasksByPk, Long calendarId, Instant projectStart) {
        if (scan.driverPk == null || scan.required == null
            || scan.required.isBefore(projectStart)) {
            return null;
        }
        Instant altAligned = clock.alignStart(scan.second, calendarId);
        long gain = gainMinutes(altAligned, raw, calendarId);
        long wall = raw.isAfter(altAligned) ? Duration.between(altAligned, raw).toMinutes() : 0;
        int lag = lagOf(deps, scan.driverPk, task.id());
        String detail = "前置 " + scan.driverPk + " 完成于 "
            + tasksByPk.get(scan.driverPk).planTime().finish() + "，加 lag " + lag
            + " 后要求不早于 " + scan.required
            + (gain > 0 ? "；若无此前置可提前 " + gain + " 工作分钟" : "");
        return new Step(scan.required, gain, wall,
            new DriverFactor(FactorKind.DRIVEN_PREDECESSOR, scan.driverPk, scan.required,
                gain, 0, detail));
    }

    /**
     * 整体推后来源（4.15.3 要求分清改依赖还是改日历）。
     *
     * <p>前置与日历的「谁更大」按<b>自然分钟</b>比：前置把它从项目起点推到周五 18:00、
     * 日历再推到周一 09:00，两者单位必须一致，否则拿工作分钟（2400）比自然分钟（3780）
     * 会把「前置推到周五」误判成「日历推的」——处置建议就指错方向。
     */
    private static DelaySource dominantSource(long constraintGain, long lockGain, long predWall,
                                              long calendarWall, boolean predDrives) {
        if (constraintGain > 0) {
            return DelaySource.MANUAL_CONSTRAINT;
        }
        if (lockGain > 0) {
            return DelaySource.TIME_LOCK;
        }
        if (predWall >= calendarWall && predWall > 0) {
            return DelaySource.PREDECESSOR;
        }
        if (calendarWall > 0) {
            return DelaySource.CALENDAR;
        }
        return predDrives ? DelaySource.PREDECESSOR : DelaySource.PROJECT_START;
    }

    /** 扫描前置：取 (完成 + lag) 最大者为驱动前置，并保留次大者给反事实用（缺省为项目起点）。 */
    private PredScan scanPredecessors(long pk, DependencyGraph graph, Map<Long, Task> tasksByPk,
                                      List<Dependency> deps, Instant projectStart) {
        Long driverPk = null;
        Instant required = null;
        Instant second = projectStart;
        for (Long predPk : graph.predecessorsOf(pk)) {
            Task pred = tasksByPk.get(predPk);
            if (pred == null || pred.planTime() == null) {
                continue;
            }
            Instant candidate = pred.planTime().finish()
                .plus(Duration.ofMinutes(lagOf(deps, predPk, pk)));
            if (required == null || candidate.isAfter(required)) {
                if (required != null && required.isAfter(second)) {
                    second = required;
                }
                required = candidate;
                driverPk = predPk;
            } else if (candidate.isAfter(second)) {
                second = candidate;
            }
        }
        return new PredScan(driverPk, required, second);
    }

    /** {@code from} → {@code to} 的工作分钟；{@code to} 不晚于 {@code from} 时为 0（无提前量）。 */
    private long gainMinutes(Instant from, Instant to, Long calendarId) {
        if (from == null || to == null || !to.isAfter(from)) {
            return 0;
        }
        return clock.workingMinutesBetween(from, to, calendarId);
    }

    private static int lagOf(List<Dependency> deps, Long predPk, Long succPk) {
        for (Dependency dep : deps) {
            if (dep != null && predPk.equals(dep.predecessorId()) && succPk.equals(dep.successorId())) {
                return dep.lagMinutes();
            }
        }
        return 0;
    }

    /** 前置扫描结果：驱动前置主键、它的要求时刻、次大要求时刻。 */
    private record PredScan(Long driverPk, Instant required, Instant second) {
    }

    /** 单步结果：调整后的时刻、工作分钟提前量、自然分钟推迟量、对外因素。 */
    private record Step(Instant value, long gain, long wall, DriverFactor factor) {
    }
}
