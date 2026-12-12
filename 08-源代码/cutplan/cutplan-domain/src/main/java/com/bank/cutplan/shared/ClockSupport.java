package com.bank.cutplan.shared;

import java.time.Clock;
import java.time.Instant;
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

    /**
     * 当前时刻的瞬时值，领域对象（TimeRange / 事件时间戳）统一用这个。
     *
     * <p>为什么领域层用 Instant 而不是 OffsetDateTime：Instant 是时区无关的
     * 绝对时间点，两个 Instant 可大小比较不会出歧义；带偏移量的类型一旦
     * 参与比较，就要求全链路时区一致，而导入文件里的时间往往不带时区。
     * 时区解释只发生在两处：展示层格式化、导入解析。
     */
    public static Instant instant() {
        return clock.instant();
    }

    public static LocalDateTime nowLocal() {
        return LocalDateTime.now(clock);
    }

    public static LocalDate today() {
        return LocalDate.now(clock);
    }
}
