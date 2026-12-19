package com.bank.cutplan.task.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class DurationTest {

    @Test
    void 分钟为唯一口径() {
        assertThat(Duration.of(2, DurationUnit.HOUR).minutes()).isEqualTo(120);
        assertThat(Duration.of(1, DurationUnit.DAY).minutes()).isEqualTo(1440);
        assertThat(Duration.of(1, DurationUnit.WEEK).minutes()).isEqualTo(10080);
    }

    @Test
    void 负数被拒() {
        assertThatThrownBy(() -> Duration.ofMinutes(-1))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30501);
    }

    @Test
    void 加减() {
        Duration a = Duration.ofMinutes(90);
        Duration b = Duration.ofMinutes(30);
        assertThat(a.plus(b).minutes()).isEqualTo(120);
        assertThat(a.minus(b).minutes()).isEqualTo(60);
    }

    @Test
    void 减出负数被拒() {
        assertThatThrownBy(() -> Duration.ofMinutes(10).minus(Duration.ofMinutes(20)))
            .isInstanceOf(BusinessException.class);
    }

    @Test
    void 溢出被拒() {
        Duration big = Duration.ofMinutes(Integer.MAX_VALUE);
        assertThatThrownBy(() -> big.plus(Duration.ofMinutes(1)))
            .isInstanceOf(BusinessException.class);
    }

    @Test
    void 倍数() {
        assertThat(Duration.ofMinutes(15).times(4).minutes()).isEqualTo(60);
    }

    @Test
    void 零值判定() {
        assertThat(Duration.zero().isZero()).isTrue();
        assertThat(Duration.ofMinutes(1).isZero()).isFalse();
    }

    @Test
    void 展示换算四舍五入() {
        assertThat(Duration.ofMinutes(90).display(DurationUnit.HOUR)).isEqualTo(2);
        assertThat(Duration.ofMinutes(100).display(DurationUnit.HOUR)).isEqualTo(2);
        assertThat(Duration.ofMinutes(150).display(DurationUnit.HOUR)).isEqualTo(3);
        assertThat(Duration.ofMinutes(1440).display(DurationUnit.DAY)).isEqualTo(1);
    }

    @Test
    void 值相等() {
        assertThat(Duration.ofMinutes(60)).isEqualTo(Duration.of(1, DurationUnit.HOUR));
    }

    @Test
    @DisplayName("按单位入参：负数与超上限都在换算前被拒，不静默截断")
    void 按单位入参的边界() {
        assertThatThrownBy(() -> Duration.of(-1, DurationUnit.HOUR))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30501);
        // 3 周已超 int 上限（3×10080 = 30240 没事，用 214748 周去撞）
        assertThatThrownBy(() -> Duration.of(214748, DurationUnit.WEEK))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30501);
        // 刚好不溢出：2147483 分钟就是 int 上限附近，仍可构造
        assertThat(Duration.of(Integer.MAX_VALUE, DurationUnit.MINUTE).minutes())
            .isEqualTo(Integer.MAX_VALUE);
    }

    @Test
    @DisplayName("相乘：负因子与溢出都被拒，正常倍数不出偏差")
    void 相乘的边界() {
        assertThatThrownBy(() -> Duration.ofMinutes(10).times(-1))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30501);
        assertThatThrownBy(() -> Duration.ofMinutes(Integer.MAX_VALUE).times(2))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30501);
        assertThat(Duration.ofMinutes(0).times(999_999).minutes()).isZero();
    }

    @Test
    @DisplayName("比较：严格大于才算大，相等不算")
    void 严格大于() {
        assertThat(Duration.ofMinutes(61).isGreaterThan(Duration.ofMinutes(60))).isTrue();
        assertThat(Duration.ofMinutes(60).isGreaterThan(Duration.ofMinutes(60))).isFalse();
        assertThat(Duration.ofMinutes(59).isGreaterThan(Duration.ofMinutes(60))).isFalse();
    }

    @Test
    @DisplayName("展示换算：分钟原值、周按 10080 四舍五入、半天向下取整")
    void 展示换算其余单位() {
        assertThat(Duration.ofMinutes(90).display(DurationUnit.MINUTE)).isEqualTo(90);
        assertThat(Duration.ofMinutes(10080).display(DurationUnit.WEEK)).isEqualTo(1);
        assertThat(Duration.ofMinutes(15120).display(DurationUnit.WEEK)).isEqualTo(2);
        // 720 分钟 = 半天，按四舍五入成 1 天
        assertThat(Duration.ofMinutes(720).display(DurationUnit.DAY)).isEqualTo(1);
        assertThat(Duration.ofMinutes(719).display(DurationUnit.DAY)).isZero();
    }

    @Test
    @DisplayName("判等与打印：同一引用直接相等，非工期对象不相等，toString 带单位")
    void 判等与打印() {
        Duration sixty = Duration.ofMinutes(60);

        assertThat(sixty.equals(sixty)).isTrue();
        assertThat(sixty.equals(null)).isFalse();
        assertThat(sixty.equals("60")).isFalse();
        assertThat(sixty).hasSameHashCodeAs(Duration.ofMinutes(60));
        assertThat(sixty.hashCode()).isEqualTo(Integer.hashCode(60));
        assertThat(sixty.toString()).isEqualTo("60min");
        assertThat(Duration.zero().toString()).isEqualTo("0min");
    }
}