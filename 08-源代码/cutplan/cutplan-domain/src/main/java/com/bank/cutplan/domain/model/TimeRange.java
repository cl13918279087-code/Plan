package com.bank.cutplan.domain.model;

import com.bank.cutplan.domain.shared.BusinessException;
import com.bank.cutplan.domain.shared.ErrorCode;
import java.time.Duration;
import java.time.Instant;

/**
 * 半开时间区间 {@code [start, finish)}。
 *
 * <p>为什么半开：割接任务首尾相接是常态（A 08:00–10:00，B 10:00 开始），
 * 用闭区间会让相邻任务被判为"重叠"；半开区间下 {@code [08:00,10:00)} 与
 * {@code [10:00,12:00)} 天然不冲突，业务语义也更准确。
 *
 * <p>不变量：{@code start <= finish}；里程碑允许 {@code start == finish}（零长）。
 */
public final class TimeRange {

    private final Instant start;
    private final Instant finish;

    private TimeRange(Instant start, Instant finish) {
        this.start = start;
        this.finish = finish;
    }

    public static TimeRange of(Instant start, Instant finish) {
        if (start == null || finish == null) {
            throw new BusinessException(ErrorCode.E30225);
        }
        if (start.isAfter(finish)) {
            throw new BusinessException(ErrorCode.E30226,
                start + " > " + finish);
        }
        return new TimeRange(start, finish);
    }

    /** 从起点推进一段工期。 */
    public static TimeRange startingAt(Instant start, Duration duration) {
        if (duration.isNegative()) {
            throw new BusinessException(ErrorCode.E30501, String.valueOf(duration));
        }
        return new TimeRange(start, start.plus(duration));
    }

    /** 是否与该区间重叠。半开区间：端点相接不算重叠。 */
    public boolean overlaps(TimeRange other) {
        return start.isBefore(other.finish) && other.start.isBefore(finish);
    }

    public boolean contains(Instant t) {
        return !t.isBefore(start) && t.isBefore(finish);
    }

    public Duration duration() {
        return Duration.between(start, finish);
    }

    public long durationMinutes() {
        return duration().toMinutes();
    }

    public boolean isMilestone() {
        return start.equals(finish);
    }

    public TimeRange shift(Duration delta) {
        return new TimeRange(start.plus(delta), finish.plus(delta));
    }

    public Instant start() {
        return start;
    }

    public Instant finish() {
        return finish;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        return o instanceof TimeRange other
            && start.equals(other.start) && finish.equals(other.finish);
    }

    @Override
    public int hashCode() {
        return 31 * start.hashCode() + finish.hashCode();
    }

    @Override
    public String toString() {
        return "[" + start + ", " + finish + ")";
    }
}
