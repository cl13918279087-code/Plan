package com.bank.cutplan.integration.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.integration.domain.model.ExternalSystem;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 外部调用守卫（T-S5-01）：熔断 + 有限重试 + 错误翻译。
 *
 * <p>三条约定：
 *
 * <ul>
 *   <li>重试**最多 3 次**（含首次）：再多会把请求线程占到前端超时，反而制造更多重试；</li>
 *   <li>熔断打开时**直接拒**，不占线程、不重试——对端已挂，等 30 秒再超时毫无意义；</li>
 *   <li>最终错误统一翻译成 E10006 并带上对端名：用户看到的是「变更单系统不可用」，
 *       不是某个适配器的异常类名。</li>
 * </ul>
 */
@DisplayName("ExternalCallGuard")
class ExternalCallGuardTest {

    private static final ExternalSystem SYSTEM = ExternalSystem.CHANGE_TICKET;

    private CircuitBreaker breaker;
    private ExternalCallGuard guard;

    @BeforeEach
    void setUp() {
        breaker = new CircuitBreaker();
        guard = new ExternalCallGuard(breaker);
    }

    @Test
    @DisplayName("一次成功：直接返回结果，且不累计失败")
    void returnsOnFirstSuccess() {
        AtomicInteger calls = new AtomicInteger();

        String value = guard.execute(SYSTEM, () -> {
            calls.incrementAndGet();
            return "CHG-1";
        });

        assertThat(value).isEqualTo("CHG-1");
        assertThat(calls).hasValue(1);
        assertThat(breaker.isOpen(SYSTEM)).isFalse();
    }

    @Test
    @DisplayName("抖动一次后成功：重试 2 次即返回，不算失败")
    void retriesThenSucceeds() {
        AtomicInteger calls = new AtomicInteger();

        String value = guard.execute(SYSTEM, () -> {
            if (calls.incrementAndGet() < 2) {
                throw new IllegalStateException("连接重置");
            }
            return "CHG-2";
        });

        assertThat(value).isEqualTo("CHG-2");
        assertThat(calls).hasValue(2);
        assertThat(breaker.isOpen(SYSTEM)).isFalse();
    }

    @Test
    @DisplayName("一直失败：恰好尝试 MAX_ATTEMPTS 次后抛 E10006，并累计一次熔断失败")
    void exhaustsAttemptsThenFails() {
        AtomicInteger calls = new AtomicInteger();

        assertThatThrownBy(() -> guard.execute(SYSTEM, () -> {
            calls.incrementAndGet();
            throw new IllegalStateException("对端 500");
        }))
            .isInstanceOf(BusinessException.class)
            .extracting(e -> ((BusinessException) e).code())
            .isEqualTo(ErrorCode.E10006);

        // 3 次是上限：4 次会显著拉长用户等待，1 次则失去抖动容错
        assertThat(calls).hasValue(ExternalCallGuard.MAX_ATTEMPTS);
        assertThat(calls).hasValue(3);
    }

    @Test
    @DisplayName("最终错误的文案带对端名与原始原因：用户要知道是谁不可用、为什么")
    void failureMessageCarriesSystemAndCause() {
        BusinessException error = org.assertj.core.api.Assertions.catchThrowableOfType(
            () -> guard.execute(SYSTEM, () -> {
                throw new IllegalStateException("读取超时");
            }),
            BusinessException.class);

        assertThat(error).isNotNull();
        assertThat(error.renderMessage())
            .contains(SYSTEM.displayName())
            .contains("读取超时");
    }

    @Test
    @DisplayName("原始异常没有 message 时也要能翻译：只有对端名，不出现「null」字样")
    void failureWithoutMessageIsStillTranslated() {
        BusinessException error = org.assertj.core.api.Assertions.catchThrowableOfType(
            () -> guard.execute(SYSTEM, () -> {
                throw new IllegalStateException();
            }),
            BusinessException.class);

        assertThat(error).isNotNull();
        assertThat(error.renderMessage()).contains(SYSTEM.displayName()).doesNotContain("null");
    }

    @Test
    @DisplayName("熔断打开时直接拒：不调用对端、不重试，省下线程与 3 次退避")
    void rejectsImmediatelyWhenOpen() {
        for (int i = 0; i < CircuitBreaker.FAILURE_THRESHOLD; i++) {
            breaker.onFailure(SYSTEM);
        }
        AtomicInteger calls = new AtomicInteger();

        assertThatThrownBy(() -> guard.execute(SYSTEM, () -> {
            calls.incrementAndGet();
            return "不该执行";
        }))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> assertThat(((BusinessException) e).renderMessage())
                .contains("熔断中"));

        assertThat(calls).hasValue(0);
    }

    @Test
    @DisplayName("重试耗尽后累计熔断失败：连续 5 轮全失败即跳闸（否则熔断永远不触发）")
    void repeatedExhaustionOpensBreaker() {
        for (int round = 0; round < CircuitBreaker.FAILURE_THRESHOLD; round++) {
            assertThatThrownBy(() -> guard.execute(SYSTEM, () -> {
                throw new IllegalStateException("挂了");
            })).isInstanceOf(BusinessException.class);
        }

        assertThat(breaker.isOpen(SYSTEM)).isTrue();
    }

    @Test
    @DisplayName("对端明确拒绝（业务异常）：原样上抛，code 与原因不被改写成通用 E10006")
    void businessFailureIsRethrownUnchanged() {
        BusinessException error = org.assertj.core.api.Assertions.catchThrowableOfType(
            () -> guard.execute(SYSTEM, () -> {
                throw new BusinessException(ErrorCode.E10001, "变更单不存在：CHG-404");
            }),
            BusinessException.class);

        assertThat(error).isNotNull();
        // code 决定前端提示与是否引导重试；翻成 E10006 会把「单据不存在」说成「系统不可用」
        assertThat(error.code()).isEqualTo(ErrorCode.E10001);
        assertThat(error.renderMessage()).contains("CHG-404");
    }

    @Test
    @DisplayName("退避期间被中断：立刻抛 E10005 并恢复中断标记，不吞掉中断继续重试")
    void interruptDuringBackoffStopsRetrying() throws Exception {
        java.util.concurrent.atomic.AtomicReference<Throwable> caught =
            new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicBoolean interruptFlagKept =
            new java.util.concurrent.atomic.AtomicBoolean();

        Thread worker = new Thread(() -> {
            try {
                guard.execute(SYSTEM, () -> {
                    throw new IllegalStateException("第一次就失败");
                });
            } catch (Throwable e) {
                caught.set(e);
                interruptFlagKept.set(Thread.currentThread().isInterrupted());
            }
        });
        worker.start();
        // 让线程进入第一次退避（200ms）再打断
        Thread.sleep(100);
        worker.interrupt();
        worker.join(3000);

        assertThat(caught.get()).isInstanceOf(BusinessException.class);
        assertThat(((BusinessException) caught.get()).code()).isEqualTo(ErrorCode.E10005);
        // 中断标记必须保留：吞掉中断会让线程池的关闭信号丢失
        assertThat(interruptFlagKept).isTrue();
    }
}
