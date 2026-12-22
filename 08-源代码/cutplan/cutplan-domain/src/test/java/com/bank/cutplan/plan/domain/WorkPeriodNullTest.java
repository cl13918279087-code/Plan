package com.bank.cutplan.plan.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.time.LocalTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 日历工作时段。
 *
 * <p>两条数据约定必须当场拒绝，不能"顺手帮忙修一下"：
 * <ul>
 *   <li>起止为空 → 整个日历不可用，越早发现越好；</li>
 *   <li>{@code start >= end} → 零长或倒置时段会让「第 N 天的工作量」出现两种解释，
 *       排程结果无法复现。跨零点（22:00–02:00）一律拆成两个时段，这是数据约定。</li>
 * </ul>
 */
@DisplayName("WorkPeriod 空值校验")
class WorkPeriodNullTest {

    @Test
    @DisplayName("起止任一为空：拒（E20004），消息由错误码表固定")
    void nullEndpointsRejected() {
        assertThatThrownBy(() -> new WorkPeriod(null, LocalTime.of(18, 0)))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E20004);

        assertThatThrownBy(() -> new WorkPeriod(LocalTime.of(9, 0), null))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E20004);

        assertThatThrownBy(() -> new WorkPeriod(null, null))
            .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("正常时段可构造，分钟数按首尾差算（23:59 是 LCM 口径的上限，不是 24:00）")
    void normalPeriod() {
        WorkPeriod night = WorkPeriod.of("20:00", "23:59");

        assertThat(night.minutes()).isEqualTo(239);
        assertThat(night.start()).isEqualTo(LocalTime.of(20, 0));
        assertThat(night.end()).isEqualTo(LocalTime.of(23, 59));
    }
}