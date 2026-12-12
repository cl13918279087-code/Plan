package com.bank.cutplan.domain.model;

import com.bank.cutplan.domain.shared.BusinessException;
import com.bank.cutplan.domain.shared.ErrorCode;

/**
 * 工期，唯一口径为分钟。里程碑为 0。
 *
 * <p>为什么只用分钟：割接计划里「3 小时 20 分」这类混合单位随处可见，
 * 一旦允许按天存，跨零点、跨时段（一天不等于 1440 分钟的业务解释）就会打架。
 * 存分钟、展示时再按 {@link DurationUnit} 换算，是把复杂度关进一个类里。
 */
public final class Duration {

    private static final int MINUTES_PER_HOUR = 60;
    private static final int MINUTES_PER_DAY = 1440;      // 业务确认（DD-5）：一天 = 1440 分钟
    private static final int MINUTES_PER_WEEK = 10080;

    private final int minutes;

    private Duration(int minutes) {
        this.minutes = minutes;
    }

    public static Duration ofMinutes(int minutes) {
        if (minutes < 0) {
            throw new BusinessException(ErrorCode.E30501, String.valueOf(minutes));
        }
        return new Duration(minutes);
    }

    public static Duration zero() {
        return new Duration(0);
    }

    /** 按单位换算为分钟。用于接口入参（前端传 2 + "DAY"）。 */
    public static Duration of(int amount, DurationUnit unit) {
        if (amount < 0) {
            throw new BusinessException(ErrorCode.E30501, String.valueOf(amount));
        }
        long m = switch (unit) {
            case MINUTE -> amount;
            case HOUR -> (long) amount * MINUTES_PER_HOUR;
            case DAY -> (long) amount * MINUTES_PER_DAY;
            case WEEK -> (long) amount * MINUTES_PER_WEEK;
        };
        if (m > Integer.MAX_VALUE) {
            throw new BusinessException(ErrorCode.E30501, amount + " " + unit);
        }
        return new Duration((int) m);
    }

    public Duration plus(Duration other) {
        long sum = (long) minutes + other.minutes;
        if (sum > Integer.MAX_VALUE) {
            throw new BusinessException(ErrorCode.E30501, "溢出");
        }
        return new Duration((int) sum);
    }

    /** 相减。结果为负说明前置关系已不成立，直接拒绝而不是静默取 0。 */
    public Duration minus(Duration other) {
        int diff = minutes - other.minutes;
        if (diff < 0) {
            throw new BusinessException(ErrorCode.E30501, String.valueOf(diff));
        }
        return new Duration(diff);
    }

    public Duration times(int factor) {
        if (factor < 0) {
            throw new BusinessException(ErrorCode.E30501, String.valueOf(factor));
        }
        long p = (long) minutes * factor;
        if (p > Integer.MAX_VALUE) {
            throw new BusinessException(ErrorCode.E30501, "溢出");
        }
        return new Duration((int) p);
    }

    public boolean isZero() {
        return minutes == 0;
    }

    public boolean isGreaterThan(Duration other) {
        return minutes > other.minutes;
    }

    public int minutes() {
        return minutes;
    }

    /** 按单位四舍五入展示，仅用于界面，不参与计算。 */
    public long display(DurationUnit unit) {
        return switch (unit) {
            case MINUTE -> minutes;
            case HOUR -> Math.round(minutes / (double) MINUTES_PER_HOUR);
            case DAY -> Math.round(minutes / (double) MINUTES_PER_DAY);
            case WEEK -> Math.round(minutes / (double) MINUTES_PER_WEEK);
        };
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        return o instanceof Duration other && minutes == other.minutes;
    }

    @Override
    public int hashCode() {
        return Integer.hashCode(minutes);
    }

    @Override
    public String toString() {
        return minutes + "min";
    }
}
