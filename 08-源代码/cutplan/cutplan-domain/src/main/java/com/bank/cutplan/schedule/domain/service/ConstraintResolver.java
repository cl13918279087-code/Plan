package com.bank.cutplan.schedule.domain.service;

import com.bank.cutplan.task.domain.model.ConstraintType;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TimeRange;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * 约束处理（T-S2-07）：SNET / MSO / MFO / FNLT。
 *
 * <p>四种约束按语义分两类，不能一概而论：
 * <ul>
 *   <li>SNET「不早于」：只抬高下界，与前置推导取较晚者</li>
 *   <li>MSO「必须开始于」、MFO「必须完成于」：用户明确的硬约束，直接覆盖推导结果</li>
 *   <li>FNLT「不晚于完成」：只检测并告警，不自动前移——自动前移会沿着依赖链
 *       把一批任务整体拽前，现场看不懂结果，必须由人决定（业务确认 2026-12-12）</li>
 * </ul>
 *
 * <p>开始时刻在顺延前后都要过一次日历：约束日期可能落在午休或周末上，
 * 直接采用会排出「12:30 开工」这种不存在的时刻。
 */
public final class ConstraintResolver implements ConstraintPolicy {

    private final WorkingTimeCalculator clock;

    public ConstraintResolver(WorkingTimeCalculator clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public Instant adjustStart(Task task, Instant start) {
        ConstraintType type = task.constraintType();
        Instant date = task.constraintDate();
        if (type == null || date == null || !type.requiresDate()) {
            return start;
        }
        return switch (type) {
            case SNET -> pushLater(start, date, task);
            case MSO -> clock.alignStart(date, task.calendarId());
            case MFO -> forceFinish(date, task);
            case ASAP, FNLT -> start;
        };
    }

    @Override
    public List<String> violations(Task task, TimeRange planned) {
        ConstraintType type = task.constraintType();
        if (type == null || task.constraintDate() == null || planned == null) {
            return List.of();
        }
        Instant date = task.constraintDate();
        return switch (type) {
            // FNLT：超过截止时刻才告警（原有口径，不动排程）
            case FNLT -> {
                if (!planned.finish().isAfter(date)) {
                    yield List.of();
                }
                yield List.of("不晚于完成约束为 " + date + "，当前排到 " + planned.finish()
                    + "，超出 " + Duration.between(date, planned.finish()).toMinutes() + " 分钟");
            }
            // MSO：约束要求「必须开始于」该日工作时刻，排出来却晚于它（典型：约束日早于前置
            // 要求，或倒推早于计划开始被 notBeforeProject 抬起）→ 只告警，不改排程
            case MSO -> {
                Instant expected = clock.alignStart(date, task.calendarId());
                if (!planned.start().isAfter(expected)) {
                    yield List.of();
                }
                yield List.of("必须开始于约束为 " + expected + "，当前排到 " + planned.start()
                    + "，晚 " + Duration.between(expected, planned.start()).toMinutes() + " 分钟");
            }
            // MFO：约束要求「必须完成于」该时刻，排出来却晚于它（典型：约束日早于计划开始）
            case MFO -> {
                if (!planned.finish().isAfter(date)) {
                    yield List.of();
                }
                yield List.of("必须完成于约束为 " + date + "，当前排到 " + planned.finish()
                    + "，晚 " + Duration.between(date, planned.finish()).toMinutes() + " 分钟");
            }
            // SNET/ASAP：只抬下界或自由排，不存在「被违反」的语义
            case SNET, ASAP -> List.of();
        };
    }

    /** SNET：取较晚者，再顺延到工作时刻。 */
    private Instant pushLater(Instant start, Instant date, Task task) {
        Instant later = date.isAfter(start) ? date : start;
        return clock.alignStart(later, task.calendarId());
    }

    /** MFO：用户给的是完成时刻，倒推开工时刻，倒推结果再对齐日历。 */
    private Instant forceFinish(Instant finish, Task task) {
        long minutes = task.duration() == null ? 0 : task.duration().minutes();
        Instant start = clock.subtractWorking(finish, Duration.ofMinutes(minutes), task.calendarId());
        return clock.alignStart(start, task.calendarId());
    }
}
