package com.bank.cutplan.integration.domain.service;

import com.bank.cutplan.integration.domain.model.ExternalSystem;
import com.bank.cutplan.shared.ClockSupport;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 外部依赖熔断器（T-S5-01）。
 *
 * <p>为什么自己写而不是引 Resilience4j：全系统只需要"连续失败 N 次后停 M 秒"这一条规则，
 * 引框架要带注解、要配 AOP 顺序、要和 Spring 事务顺序对齐，出错时排查成本远大于收益。
 * 与项目现有的"不引缓存框架"口径一致。
 *
 * <p>状态机只有三个：{@code CLOSED} 正常放行；{@code OPEN} 直接拒绝不占线程；
 * {@code HALF_OPEN} 放一个探针过去，成功则闭合、失败则重新计时。
 *
 * <p>为什么 {@code OPEN} 时不排队等恢复：变更单系统挂掉时，前端要的是"现在不可用"这个
 * 明确答复，而不是挂 30 秒后超时——超时会把 Web 线程池拖满，连带本系统一起不可用。
 */
public final class CircuitBreaker {

    /** 连续失败多少次后跳闸。 */
    public static final int FAILURE_THRESHOLD = 5;

    /** 跳闸后多久允许探针。 */
    public static final Duration OPEN_DURATION = Duration.ofSeconds(60);

    private final Map<ExternalSystem, State> states = new ConcurrentHashMap<>();

    /** 是否允许本次调用通过；{@code HALF_OPEN} 只放一个探针。 */
    public boolean tryAcquire(ExternalSystem system) {
        State state = states.computeIfAbsent(system, key -> new State());
        synchronized (state) {
            if (state.openedAt == null) {
                return true;
            }
            Instant now = ClockSupport.instant();
            if (now.isBefore(state.openedAt.plus(OPEN_DURATION))) {
                return false;
            }
            if (state.probeInFlight) {
                return false;
            }
            state.probeInFlight = true;
            return true;
        }
    }

    /** 调用成功：清零并闭合。 */
    public void onSuccess(ExternalSystem system) {
        State state = states.computeIfAbsent(system, key -> new State());
        synchronized (state) {
            state.failures = 0;
            state.openedAt = null;
            state.probeInFlight = false;
        }
    }

    /** 调用失败：累计到阈值则跳闸。 */
    public void onFailure(ExternalSystem system) {
        State state = states.computeIfAbsent(system, key -> new State());
        synchronized (state) {
            state.probeInFlight = false;
            state.failures++;
            if (state.failures >= FAILURE_THRESHOLD) {
                state.openedAt = ClockSupport.instant();
            }
        }
    }

    /** 当前是否处于开断状态（供监控与测试断言）。 */
    public boolean isOpen(ExternalSystem system) {
        State state = states.get(system);
        if (state == null || state.openedAt == null) {
            return false;
        }
        return ClockSupport.instant()
            .isBefore(state.openedAt.plus(OPEN_DURATION));
    }

    /** 手工复位（运维接口用）。 */
    public void reset(ExternalSystem system) {
        states.remove(system);
    }

    /** 单系统状态。 */
    private static final class State {
        private int failures;
        private Instant openedAt;
        private boolean probeInFlight;
    }
}