package com.bank.cutplan.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.domain.shared.BusinessException;
import com.bank.cutplan.domain.shared.ErrorCode;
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
}