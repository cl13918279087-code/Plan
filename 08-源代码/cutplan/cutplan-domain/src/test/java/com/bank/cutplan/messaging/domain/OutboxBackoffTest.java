package com.bank.cutplan.messaging.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 出箱退避策略（T-S4-09，设计 §8.5：1s/5s/30s/5min）。
 */
class OutboxBackoffTest {

    @Test
    @DisplayName("退避阶梯为 1s/5s/30s/5min")
    void backoffLadder() {
        assertThat(OutboxBackoff.delayFor(1)).isEqualTo(Duration.ofSeconds(1));
        assertThat(OutboxBackoff.delayFor(2)).isEqualTo(Duration.ofSeconds(5));
        assertThat(OutboxBackoff.delayFor(3)).isEqualTo(Duration.ofSeconds(30));
        assertThat(OutboxBackoff.delayFor(4)).isEqualTo(Duration.ofMinutes(5));
    }

    @Test
    @DisplayName("超过阶梯长度后固定用 5 分钟，不做指数增长")
    void ladderDoesNotGrowBeyondLastStep() {
        assertThat(OutboxBackoff.delayFor(5)).isEqualTo(Duration.ofMinutes(5));
        assertThat(OutboxBackoff.delayFor(50)).isEqualTo(Duration.ofMinutes(5));
        assertThat(OutboxBackoff.steps()).isEqualTo(4);
    }

    @Test
    @DisplayName("非法重试次数按第 1 级处理，不返回零等待")
    void illegalRetryCountFallsBackToFirstStep() {
        assertThat(OutboxBackoff.delayFor(0)).isEqualTo(Duration.ofSeconds(1));
        assertThat(OutboxBackoff.delayFor(-3)).isEqualTo(Duration.ofSeconds(1));
    }
}
