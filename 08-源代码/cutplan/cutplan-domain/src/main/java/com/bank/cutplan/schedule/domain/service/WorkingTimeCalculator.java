package com.bank.cutplan.schedule.domain.service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 工作时间换算端口（正推计算的日历依赖）。
 *
 * <p>正推要回答两个问题：「这个时刻是否可开工」和「这段工期在工作日历里到哪结束」。
 * 把这两个问题抽成端口，是为了让调度算法本身与 {@code PlanCalendar} 的具体形态解耦：
 * S2-06 之前可以用 {@link #continuous()} 做基准（24×7），之后换成真实的日历实现，
 * 调度算法一行不改。
 *
 * <p>实现必须是纯函数：同样的入参永远得到同样的结果。重算不可重复是最难排查的一类问题。
 */
public interface WorkingTimeCalculator {

    /**
     * 把候选开始时刻顺延到最近的可工作时刻（含自身）。
     *
     * @param candidate 候选开始时刻
     * @param calendarId 任务绑定的日历；null 表示使用计划默认日历（由实现决定）
     */
    Instant alignStart(Instant candidate, Long calendarId);

    /**
     * 从 {@code start} 起累加 {@code working} 的工作时长，跳过非工作时段与节假日。
     *
     * @param start     已经开始工作的时刻（调用方应先用 {@link #alignStart} 对齐）
     * @param working   工期，必须非负
     * @param calendarId 任务绑定的日历
     */
    Instant addWorking(Instant start, Duration working, Long calendarId);

    /**
     * 从 {@code finish} 往回推算「要在哪儿开工才能在此刻收工」。
     *
     * <p>只给 MFO（必须完成于）用：用户给的是完成时刻，排程需要的是开始时刻。
     * 不能简单地 {@code finish - 工期}，因为区间里可能夹着午休、夜间和周末。
     *
     * @param finish    期望的完成时刻
     * @param working   工期，必须非负
     * @param calendarId 任务绑定的日历
     */
    Instant subtractWorking(Instant finish, Duration working, Long calendarId);

    /**
     * 统计半开区间 {@code [from, to)} 内的工作分钟数（只算工作日的工作时段）。
     *
     * <p>关键路径的总时差必须按工作日计：跨周末的两个时刻用自然分钟相减会把周六周日
     * 算进时差，TF=0 的关键任务会被误判成非关键。{@code to} 不晚于 {@code from} 时返回 0；
     * 需要负值时由调用方取反。
     *
     * @param from       区间起点（含）
     * @param to         区间终点（不含）
     * @param calendarId 任务绑定的日历；null 表示使用计划默认日历
     */
    long workingMinutesBetween(Instant from, Instant to, Long calendarId);

    /**
     * 列出半开区间 {@code [from, to)} 内被日历挡掉的自然日（周末不在工作日集合、或落在节假日）。
     *
     * <p>给检查器的「跨了哪些非工作日」用（需求 4.15.1 第 3 项）。只列<b>整天</b>：
     * 工作日里的午休、夜间属于「非工作时段」但不是非工作日，不在此列（分钟数见
     * {@link #workingMinutesBetween} 与顺延说明）。
     *
     * <p>实现必须如实反映日历：24×7 全天候返回空表，不得对非全天候日历返回空表冒充「没跨」。
     * {@code to} 不晚于 {@code from} 时返回空表。
     */
    List<LocalDate> nonWorkingDatesBetween(Instant from, Instant to, Long calendarId);

    /** 24×7 连续日历：不做顺延，工期按自然时间累加。用于无日历场景与算法基准。 */
    static WorkingTimeCalculator continuous() {
        return new WorkingTimeCalculator() {
            @Override
            public Instant alignStart(Instant candidate, Long calendarId) {
                return candidate;
            }

            @Override
            public Instant addWorking(Instant start, Duration working, Long calendarId) {
                return start.plus(working);
            }

            @Override
            public Instant subtractWorking(Instant finish, Duration working, Long calendarId) {
                return finish.minus(working);
            }

            @Override
            public long workingMinutesBetween(Instant from, Instant to, Long calendarId) {
                java.util.Objects.requireNonNull(from, "from");
                java.util.Objects.requireNonNull(to, "to");
                if (!to.isAfter(from)) {
                    return 0;
                }
                return Duration.between(from, to).toMinutes();
            }

            @Override
            public List<LocalDate> nonWorkingDatesBetween(Instant from, Instant to,
                                                          Long calendarId) {
                java.util.Objects.requireNonNull(from, "from");
                java.util.Objects.requireNonNull(to, "to");
                // 7×24 无休：确实没有任何非工作日
                return List.of();
            }
        };
    }
}
