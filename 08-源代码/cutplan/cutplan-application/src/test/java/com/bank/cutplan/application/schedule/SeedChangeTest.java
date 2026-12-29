package com.bank.cutplan.application.schedule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 切片 S-38：重算种子的构造守卫（T-S2-09）。
 *
 * <p>这些守卫若失守都不会立刻报错，而是把半截种子带进排程：只给开始没有完成，
 * 调度器拿到一半时间窗只能按空值推算或抛出 NPE；负工期更会被当成「零工期之前」
 * 一路传到派生字段。故逐条钉死。
 */
class SeedChangeTest {

    private static final Instant START = Instant.parse("2026-12-21T09:00:00Z");
    private static final Instant FINISH = Instant.parse("2026-12-21T10:00:00Z");

    @Test
    @DisplayName("taskPk 为空：构造即 NPE，不允许生成无主种子")
    void nullTaskPkIsRejected() {
        assertThatThrownBy(() -> new SeedChange(null, START, FINISH, null))
            .isInstanceOf(NullPointerException.class);
    }

    @Test
    @DisplayName("只给开始不给完成：E30225，不把半个时间窗带去排程")
    void halfTimeWindowIsRejected() {
        assertThatThrownBy(() -> new SeedChange(1L, START, null, null))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30225);
    }

    @Test
    @DisplayName("只给完成不给开始：同样 E30225（任一侧缺失都不行）")
    void finishOnlyIsRejected() {
        assertThatThrownBy(() -> new SeedChange(1L, null, FINISH, null))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30225);
    }

    @Test
    @DisplayName("负工期：E30501 且点名该值；零工期允许（里程碑口径）")
    void negativeDurationIsRejectedButZeroAllowed() {
        assertThatThrownBy(() -> SeedChange.withDuration(1L, -1))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E30501);

        SeedChange zero = SeedChange.withDuration(1L, 0);
        assertThat(zero.hasProposedDuration()).isTrue();
        assertThat(zero.hasProposedTime()).isFalse();
    }

    @Test
    @DisplayName("时间与工期同给：两个来源都保留（优先级由调度侧决定，构造不静默丢弃）")
    void bothTimeAndDurationKept() {
        SeedChange both = new SeedChange(1L, START, FINISH, 120);
        assertThat(both.hasProposedTime()).isTrue();
        assertThat(both.hasProposedDuration()).isTrue();
        assertThat(both.durationMinutes()).isEqualTo(120);
    }
}
