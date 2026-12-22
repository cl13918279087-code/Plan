package com.bank.cutplan.task.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.Test;

class TimeRangeTest {

    private static final Instant T0 = Instant.parse("2026-12-20T00:00:00Z");

    private static Instant h(int hours) {
        return T0.plus(hours, ChronoUnit.HOURS);
    }

    @Test
    void 起点晚于终点被拒() {
        assertThatThrownBy(() -> TimeRange.of(h(2), h(1)))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30226);
    }

    @Test
    void 空值被拒() {
        assertThatThrownBy(() -> TimeRange.of(null, h(1)))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30225);
    }

    @Test
    void 首尾相接不算重叠() {
        TimeRange a = TimeRange.of(h(0), h(2));
        TimeRange b = TimeRange.of(h(2), h(4));
        assertThat(a.overlaps(b)).isFalse();
        assertThat(b.overlaps(a)).isFalse();
    }

    @Test
    void 相交算重叠() {
        assertThat(TimeRange.of(h(0), h(3)).overlaps(TimeRange.of(h(2), h(5)))).isTrue();
    }

    @Test
    void 包含关系算重叠() {
        assertThat(TimeRange.of(h(0), h(10)).overlaps(TimeRange.of(h(2), h(3)))).isTrue();
    }

    @Test
    void 里程碑为零长() {
        TimeRange m = TimeRange.of(h(5), h(5));
        assertThat(m.isMilestone()).isTrue();
        assertThat(m.durationMinutes()).isZero();
    }

    @Test
    void 从起点推进工期() {
        TimeRange r = TimeRange.startingAt(h(0), java.time.Duration.ofMinutes(90));
        assertThat(r.finish()).isEqualTo(h(1).plus(30, ChronoUnit.MINUTES));
        assertThat(r.durationMinutes()).isEqualTo(90);
    }

    @Test
    void 平移() {
        TimeRange r = TimeRange.of(h(0), h(2)).shift(java.time.Duration.ofHours(3));
        assertThat(r.start()).isEqualTo(h(3));
        assertThat(r.finish()).isEqualTo(h(5));
    }

    @Test
    void 端点归属() {
        TimeRange r = TimeRange.of(h(0), h(2));
        assertThat(r.contains(h(0))).isTrue();
        assertThat(r.contains(h(2))).isFalse();
    }

    @Test
    void 负工期推进被拒() {
        assertThatThrownBy(() -> TimeRange.startingAt(h(0), java.time.Duration.ofMinutes(-1)))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30501);
        // 零工期合法：里程碑任务时长为 0
        assertThat(TimeRange.startingAt(h(0), java.time.Duration.ZERO).finish()).isEqualTo(h(0));
    }

    @Test
    void 判等与打印() {
        TimeRange a = TimeRange.of(h(0), h(2));
        TimeRange b = TimeRange.of(h(0), h(2));

        assertThat(a.equals(a)).isTrue();
        assertThat(a.equals(null)).isFalse();
        assertThat(a.equals("x")).isFalse();
        assertThat(a).isEqualTo(b).hasSameHashCodeAs(b);
        // 半开区间记号，日志里一眼能看出端点归属
        assertThat(a.toString()).startsWith("[").endsWith(")");
    }
}
