package com.bank.cutplan.plan.domain;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.time.LocalTime;
import java.util.Objects;

/**
 * 日历中的一个工作时段，如夜间窗口 20:00–23:59。
 *
 * <p>用「一天内的起止时刻」而非绝对时间：工作时段是按天重复的模板，
 * 具体日期由 {@code CalendarCalculator} 套用，这样调整一次窗口
 * 就能影响整个计划期，不必逐天改数据。
 *
 * <p>刻意不支持跨零点时段（如 22:00–02:00）：跨零点会让「第 N 天的工作时长」
 * 出现两种解释，排程结果无法复现。割接跨零点请拆成两个时段，
 * 这是数据约定，不是实现限制。
 */
public record WorkPeriod(LocalTime start, LocalTime end) {

    public WorkPeriod {
        if (start == null || end == null) {
            throw new BusinessException(ErrorCode.E20004);
        }
        if (!start.isBefore(end)) {
            throw new BusinessException(ErrorCode.E20004);
        }
    }

    public static WorkPeriod of(String start, String end) {
        return new WorkPeriod(LocalTime.parse(start), LocalTime.parse(end));
    }

    /** 本时段的分钟数。 */
    public int minutes() {
        return (int) (end.toSecondOfDay() - start.toSecondOfDay()) / 60;
    }

    /** 两时段是否重叠。首尾相接（20:00–22:00 与 22:00–23:00）不算重叠。 */
    public boolean overlaps(WorkPeriod other) {
        Objects.requireNonNull(other, "other");
        return start.isBefore(other.end) && other.start.isBefore(end);
    }
}