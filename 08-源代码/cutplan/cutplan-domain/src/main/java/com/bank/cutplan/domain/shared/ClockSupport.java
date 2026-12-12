package com.bank.cutplan.domain.shared;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;

/**
 * 时间取值唯一入口。
 *
 * <p>为什么不让业务代码直接 {@code OffsetDateTime.now()}：
 * <ol>
 *   <li>排程算法必须可重放——同一输入同一时刻必须得到同一结果，测试要能固定"现在"</li>
 *   <li>割接窗口常跨零点，时区一旦写死就会出现"23:59 算成次日"的事故</li>
 *   <li>全系统统一走 Asia/Shanghai，仅在展示层做本地化</li>
 * </ol>
 *
 * <p>注入方式：Spring 单例注入 {@link Clock}（bootstrap 层声明 Bean），
 * domain 内一律通过本类方法取时间，禁止静态调用 {@code now()}。
 */
public final class ClockSupport {

    private static Clock clock = Clock.systemDefaultZone();

    private ClockSupport() {
    }

    /** 仅由 bootstrap 在启动时调用一次。测试可用它注入固定时钟。 */
    public static void install(Clock newClock) {
        if (newClock == null) {
            throw new IllegalArgumentException("clock 不能为空");
        }
        clock = newClock;
    }

    public static Clock clock() {
        return clock;
    }

    public static OffsetDateTime now() {
        return OffsetDateTime.now(clock);
    }

    public static LocalDateTime nowLocal() {
        return LocalDateTime.now(clock);
    }

    public static LocalDate today() {
        return LocalDate.now(clock);
    }
}
