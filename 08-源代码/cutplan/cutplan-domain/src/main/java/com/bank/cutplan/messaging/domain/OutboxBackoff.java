package com.bank.cutplan.messaging.domain;

import java.time.Duration;
import java.util.List;

/**
 * 出箱退避策略（T-S4-09，设计 §8.5：失败按 1s/5s/30s/5min 退避）。
 *
 * <p>退避序列是「阶梯式」而不是指数式：指数退避（1s/2s/4s/8s）在下游只是短暂抖动时
 * 会反复打它，几分钟才退到分钟级；阶梯式让前三次重试很快覆盖「刚重启/刚发版」
 * 这类瞬时故障，之后再拉长到 5 分钟，避免持续给下游加压。
 *
 * <p>最后一级 5 分钟会一直沿用，而不是继续往上翻：出箱消息不是高价值低延迟业务，
 * 真需要尽快处理时走人工置位（把 next_retry_at 改到当前时间），不必为此背指数爆炸的账。
 */
public final class OutboxBackoff {

    private static final List<Duration> DELAYS = List.of(
        Duration.ofSeconds(1),
        Duration.ofSeconds(5),
        Duration.ofSeconds(30),
        Duration.ofMinutes(5));

    private OutboxBackoff() {
    }

    /**
     * 第 {@code retryCount} 次失败后应等待多久。
     *
     * @param retryCount 已经失败过几次，从 1 开始
     * @return 等待时长；小于 1 的入参按 1 处理
     */
    public static Duration delayFor(int retryCount) {
        int index = Math.min(Math.max(retryCount, 1), DELAYS.size()) - 1;
        return DELAYS.get(index);
    }

    /** 退避序列长度（测试用：确认阶梯没有被悄悄改长）。 */
    public static int steps() {
        return DELAYS.size();
    }
}
