package com.bank.cutplan.integration.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bank.cutplan.integration.domain.model.ExternalSystem;
import com.bank.cutplan.integration.domain.service.CircuitBreaker;
import com.bank.cutplan.integration.domain.service.ExternalCallGuard;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ClockSupport;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 熔断与重试测试（T-S5-01）。
 *
 * <p>考三件事：抖动重试能成功、连续失败会跳闸、跳闸期间不再打对端；
 * 另外验放行探针后能恢复。时钟用固定值推进，避免用 {@code Thread.sleep} 等一分钟。
 */
class ExternalCallGuardTest {

    private static final ExternalSystem SYSTEM = ExternalSystem.CHANGE_TICKET;

    private CircuitBreaker breaker;
    private ExternalCallGuard guard;
    private MutableClock clock;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(Instant.parse("2026-12-14T01:00:00Z"));
        ClockSupport.install(clock);
        breaker = new CircuitBreaker();
        guard = new ExternalCallGuard(breaker);
    }

    @AfterEach
    void tearDown() {
        ClockSupport.install(Clock.systemDefaultZone());
    }

    @Test
    @DisplayName("首次失败后重试成功：返回结果且不跳闸")
    void retriesTransientFailure() {
        AtomicInteger calls = new AtomicInteger();
        String value = guard.execute(SYSTEM, () -> {
            if (calls.incrementAndGet() == 1) {
                throw new IllegalStateException("连接超时");
            }
            return "ok";
        });

        assertEquals("ok", value);
        assertEquals(2, calls.get());
        assertFalse(breaker.isOpen(SYSTEM));
    }

    @Test
    @DisplayName("重试耗尽：抛 E10006 且带上系统中文名")
    void exhaustsRetriesWithE10006() {
        BusinessException ex = assertThrows(BusinessException.class,
            () -> guard.execute(SYSTEM, () -> {
                throw new IllegalStateException("connection refused");
            }));

        assertEquals("E10006", ex.code().name());
        assertTrue(String.valueOf(ex.args()[0]).contains("变更单系统"));
    }

    @Test
    @DisplayName("连续失败达阈值后跳闸，跳闸期间不再调用对端")
    void opensAfterThreshold() {
        for (int i = 0; i < CircuitBreaker.FAILURE_THRESHOLD; i++) {
            assertThrows(BusinessException.class,
                () -> guard.execute(SYSTEM, () -> {
                    throw new IllegalStateException("boom");
                }));
        }
        assertTrue(breaker.isOpen(SYSTEM));

        AtomicInteger calls = new AtomicInteger();
        assertThrows(BusinessException.class, () -> guard.execute(SYSTEM, () -> {
            calls.incrementAndGet();
            return "never";
        }));
        assertEquals(0, calls.get(), "熔断打开时不应再打对端");
    }

    @Test
    @DisplayName("开断窗口过后放探针，成功即闭合")
    void closesAfterProbeSucceeds() {
        for (int i = 0; i < CircuitBreaker.FAILURE_THRESHOLD; i++) {
            assertThrows(BusinessException.class,
                () -> guard.execute(SYSTEM, () -> {
                    throw new IllegalStateException("boom");
                }));
        }
        clock.advance(CircuitBreaker.OPEN_DURATION.plusSeconds(1));

        assertEquals("ok", guard.execute(SYSTEM, () -> "ok"));
        assertFalse(breaker.isOpen(SYSTEM));
    }

    @Test
    @DisplayName("熔断按系统分维度：一个系统跳闸不影响另一个")
    void breakerIsPerSystem() {
        for (int i = 0; i < CircuitBreaker.FAILURE_THRESHOLD; i++) {
            assertThrows(BusinessException.class,
                () -> guard.execute(SYSTEM, () -> {
                    throw new IllegalStateException("boom");
                }));
        }

        assertTrue(breaker.isOpen(SYSTEM));
        assertFalse(breaker.isOpen(ExternalSystem.MESSAGE_PUSH));
    }

    /** 可推进的固定时钟。 */
    private static final class MutableClock extends Clock {

        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(java.time.Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("Asia/Shanghai");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}