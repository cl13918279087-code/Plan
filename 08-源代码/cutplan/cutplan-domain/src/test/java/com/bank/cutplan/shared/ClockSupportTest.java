package com.bank.cutplan.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 时间取值唯一入口。
 *
 * <p>这个类的存在理由是「排程必须可重放」：同一输入、同一时刻必须得到同一结果。
 * 所以测试的重点不是"能取到时间"，而是**注入固定时钟后每个方法都跟着走**：
 * 只要有一个方法漏了用注入的 clock，那段逻辑在测试里就永远不可重现。
 *
 * <p>注意本测试会改全局单例，@AfterEach 必须还原，否则会污染同 JVM 内的其它用例。
 */
@DisplayName("ClockSupport")
class ClockSupportTest {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    /** 割接常跨零点：特意选 23:59，验证时区解释不出错。 */
    private static final Instant FIXED = Instant.parse("2026-12-22T15:59:00Z");

    @AfterEach
    void restoreDefaultClock() {
        ClockSupport.install(Clock.systemDefaultZone());
    }

    @Test
    @DisplayName("install 传 null：拒——时钟为空会让所有取时间的地方 NPE，且很难定位")
    void installRejectsNull() {
        assertThatThrownBy(() -> ClockSupport.install(null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("clock");
    }

    @Test
    @DisplayName("注入固定时钟后，五个取时间方法全都跟着走（漏一个就不可重放）")
    void allAccessorsFollowInjectedClock() {
        ClockSupport.install(Clock.fixed(FIXED, SHANGHAI));

        assertThat(ClockSupport.clock().instant()).isEqualTo(FIXED);
        assertThat(ClockSupport.instant()).isEqualTo(FIXED);
        // 15:59Z 在 Asia/Shanghai 是 23:59：跨零点判断靠的就是这条时区解释
        assertThat(ClockSupport.now().toInstant()).isEqualTo(FIXED);
        assertThat(ClockSupport.now().getOffset()).isEqualTo(ZoneOffset.ofHours(8));
        assertThat(ClockSupport.nowLocal()).isEqualTo(LocalDateTime.of(2026, 12, 22, 23, 59));
        assertThat(ClockSupport.today()).isEqualTo(LocalDate.of(2026, 12, 22));
    }

    @Test
    @DisplayName("换一个时区注入：today() 跟着时钟时区变，不是跟系统时区")
    void todayFollowsClockZone() {
        // UTC 下同一瞬间仍是 12-22 15:59，而上海已经是 23:59；换成 UTC+13 就跨到 23 日
        ClockSupport.install(Clock.fixed(FIXED, ZoneOffset.ofHours(13)));

        assertThat(ClockSupport.today()).isEqualTo(LocalDate.of(2026, 12, 23));
        assertThat(ClockSupport.instant()).isEqualTo(FIXED);
    }

    @Test
    @DisplayName("还原默认时钟后不再等于固定值：@AfterEach 的保护确实生效")
    void defaultClockIsRestored() {
        assertThat(ClockSupport.clock()).isNotSameAs(Clock.fixed(FIXED, SHANGHAI));
        assertThat(ClockSupport.instant()).isNotEqualTo(FIXED);
    }
}