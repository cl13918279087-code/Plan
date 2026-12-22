package com.bank.cutplan.integration.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.integration.domain.model.ExternalSystem;
import com.bank.cutplan.shared.ClockSupport;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 外部依赖熔断器（T-S5-01）。
 *
 * <p>状态机只有三态，但每一态的误判都有具体代价：
 *
 * <ul>
 *   <li>该跳不跳 → 对端已挂，本系统的 Web 线程被一批超时占满，连带自己也挂；</li>
 *   <li>不跳硬跳 → 对端只是抖一下，排期功能却被停一分钟；</li>
 *   <li>半开态放多个探针 → 对端刚恢复就被打回原形。</li>
 * </ul>
 *
 * <p>因此本测试**用固定时钟推进时间**，不 Thread.sleep：熔断窗口是 60 秒，
 * 真等一分钟的测试没人愿意跑。
 */
@DisplayName("CircuitBreaker")
class CircuitBreakerTest {

    private static final ExternalSystem SYSTEM = ExternalSystem.CHANGE_TICKET;
    private static final ZoneId ZONE = CircuitBreaker.class.getSimpleName().isEmpty()
        ? ZoneId.systemDefault() : ZoneId.of("Asia/Shanghai");
    private static final Instant T0 = Instant.parse("2026-12-22T10:00:00Z");

    private CircuitBreaker breaker;

    @BeforeEach
    void setUp() {
        breaker = new CircuitBreaker();
        ClockSupport.install(Clock.fixed(T0, ZONE));
    }

    @AfterEach
    void tearDown() {
        ClockSupport.install(Clock.systemDefaultZone());
    }

    /** 推进到相对 T0 的某一刻（重新注入固定时钟）。 */
    private static void atSeconds(long seconds) {
        ClockSupport.install(Clock.fixed(T0.plusSeconds(seconds), ZONE));
    }

    @Test
    @DisplayName("初始为闭合：放行且 isOpen 为假")
    void startsClosed() {
        assertThat(breaker.tryAcquire(SYSTEM)).isTrue();
        assertThat(breaker.isOpen(SYSTEM)).isFalse();
    }

    @Test
    @DisplayName("连续失败到阈值才跳闸：第 4 次仍放行，第 5 次之后拒绝（少一次就白跳）")
    void opensOnlyAfterThreshold() {
        for (int i = 1; i < CircuitBreaker.FAILURE_THRESHOLD; i++) {
            breaker.onFailure(SYSTEM);
            assertThat(breaker.isOpen(SYSTEM)).as("第 %d 次失败后仍应闭合", i).isFalse();
            assertThat(breaker.tryAcquire(SYSTEM)).isTrue();
        }

        breaker.onFailure(SYSTEM);
        assertThat(breaker.isOpen(SYSTEM)).isTrue();
        assertThat(breaker.tryAcquire(SYSTEM)).isFalse();
    }

    @Test
    @DisplayName("成功一次即清零：抖一下不该累计成跳闸")
    void successResetsFailures() {
        for (int i = 0; i < CircuitBreaker.FAILURE_THRESHOLD - 1; i++) {
            breaker.onFailure(SYSTEM);
        }
        breaker.onSuccess(SYSTEM);
        // 清零后再失败 4 次仍不该跳闸
        for (int i = 0; i < CircuitBreaker.FAILURE_THRESHOLD - 1; i++) {
            breaker.onFailure(SYSTEM);
        }

        assertThat(breaker.isOpen(SYSTEM)).isFalse();
        assertThat(breaker.tryAcquire(SYSTEM)).isTrue();
    }

    @Test
    @DisplayName("跳闸窗口内一律拒绝；窗口过后放行一个探针，探针在飞时不再放第二个")
    void halfOpenAllowsSingleProbe() {
        for (int i = 0; i < CircuitBreaker.FAILURE_THRESHOLD; i++) {
            breaker.onFailure(SYSTEM);
        }
        assertThat(breaker.tryAcquire(SYSTEM)).isFalse();

        // 窗口内（59 秒）仍拒绝
        atSeconds(CircuitBreaker.OPEN_DURATION.toSeconds() - 1);
        assertThat(breaker.tryAcquire(SYSTEM)).isFalse();

        // 窗口过后：第一个探针放行，第二个被拒
        atSeconds(CircuitBreaker.OPEN_DURATION.toSeconds() + 1);
        assertThat(breaker.tryAcquire(SYSTEM)).isTrue();
        assertThat(breaker.tryAcquire(SYSTEM)).isFalse();
    }

    @Test
    @DisplayName("探针成功则闭合；探针失败则重新计时（不能立刻再放探针）")
    void probeFailureReopens() {
        for (int i = 0; i < CircuitBreaker.FAILURE_THRESHOLD; i++) {
            breaker.onFailure(SYSTEM);
        }
        atSeconds(CircuitBreaker.OPEN_DURATION.toSeconds() + 1);
        assertThat(breaker.tryAcquire(SYSTEM)).isTrue();

        // 探针失败：重新计时，当前时刻仍处于新窗口内
        breaker.onFailure(SYSTEM);
        assertThat(breaker.isOpen(SYSTEM)).isTrue();
        assertThat(breaker.tryAcquire(SYSTEM)).isFalse();

        // 探针成功则回到闭合
        atSeconds(CircuitBreaker.OPEN_DURATION.toSeconds() * 2 + 2);
        assertThat(breaker.tryAcquire(SYSTEM)).isTrue();
        breaker.onSuccess(SYSTEM);
        assertThat(breaker.isOpen(SYSTEM)).isFalse();
        assertThat(breaker.tryAcquire(SYSTEM)).isTrue();
    }

    @Test
    @DisplayName("手工复位：立刻回到闭合，未到阈值的失败计数一并清空（运维接口用）")
    void resetClearsState() {
        for (int i = 0; i < CircuitBreaker.FAILURE_THRESHOLD; i++) {
            breaker.onFailure(SYSTEM);
        }
        assertThat(breaker.isOpen(SYSTEM)).isTrue();

        breaker.reset(SYSTEM);

        assertThat(breaker.isOpen(SYSTEM)).isFalse();
        assertThat(breaker.tryAcquire(SYSTEM)).isTrue();
        // 复位后计数从零开始：再失败 4 次仍不跳
        for (int i = 0; i < CircuitBreaker.FAILURE_THRESHOLD - 1; i++) {
            breaker.onFailure(SYSTEM);
        }
        assertThat(breaker.isOpen(SYSTEM)).isFalse();
    }

    @Test
    @DisplayName("按系统隔离：变更单系统跳闸不影响消息推送")
    void statesArePerSystem() {
        for (int i = 0; i < CircuitBreaker.FAILURE_THRESHOLD; i++) {
            breaker.onFailure(ExternalSystem.CHANGE_TICKET);
        }

        assertThat(breaker.isOpen(ExternalSystem.CHANGE_TICKET)).isTrue();
        assertThat(breaker.isOpen(ExternalSystem.MESSAGE_PUSH)).isFalse();
        assertThat(breaker.tryAcquire(ExternalSystem.MESSAGE_PUSH)).isTrue();
    }

    @Test
    @DisplayName("跳闸后 onSuccess 也能立刻闭合：对端恢复时不该还卡着")
    void successWhileOpenCloses() {
        for (int i = 0; i < CircuitBreaker.FAILURE_THRESHOLD; i++) {
            breaker.onFailure(SYSTEM);
        }
        breaker.onSuccess(SYSTEM);

        assertThat(breaker.isOpen(SYSTEM)).isFalse();
        assertThat(breaker.tryAcquire(SYSTEM)).isTrue();
    }

    @Test
    @DisplayName("跳闸窗口长度是 60 秒：改为其它值会改变前端「稍后再试」的实际等待")
    void openDurationIsOneMinute() {
        assertThat(CircuitBreaker.OPEN_DURATION).isEqualTo(Duration.ofSeconds(60));
        assertThat(CircuitBreaker.FAILURE_THRESHOLD).isEqualTo(5);
    }

    @Test
    @DisplayName("全新熔断器直接报成功或失败：按需建档，不因「没有状态」而异常")
    void callbacksOnFreshBreakerCreateState() {
        // 首次回调就发生在 tryAcquire 之前（如并发下先报结果）：必须能自己建档
        CircuitBreaker fresh = new CircuitBreaker();
        fresh.onSuccess(ExternalSystem.MESSAGE_PUSH);
        fresh.onFailure(ExternalSystem.ORG_DIRECTORY);

        assertThat(fresh.isOpen(ExternalSystem.MESSAGE_PUSH)).isFalse();
        assertThat(fresh.isOpen(ExternalSystem.ORG_DIRECTORY)).isFalse();
        assertThat(fresh.tryAcquire(ExternalSystem.MESSAGE_PUSH)).isTrue();
    }
}
