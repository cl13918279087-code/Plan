package com.bank.cutplan.integration.domain.service;

import com.bank.cutplan.integration.domain.model.ExternalSystem;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.util.function.Supplier;

/**
 * 外部调用守卫（T-S5-01）：熔断 + 有限重试 + 统一错误翻译，一处实现三处复用。
 *
 * <p>重试只对"可能是抖动"的失败有意义，所以策略是**最多 3 次、退避 200ms/600ms**：
 * 再长就会把请求线程占到前端超时，反而制造更多重试。
 *
 * <p>错误翻译放在这里而不是各适配器里：对端超时、连接拒绝、返回非 200，
 * 对用户来说都是"变更单系统不可用"，没必要让每个适配器各写一遍 try/catch 再各错一处。
 */
public final class ExternalCallGuard {

    /** 最大尝试次数（含首次）。 */
    public static final int MAX_ATTEMPTS = 3;

    /** 第 n 次失败后的退避毫秒数。 */
    private static final long[] BACKOFF_MILLIS = {200L, 600L};

    private final CircuitBreaker breaker;

    public ExternalCallGuard(CircuitBreaker breaker) {
        this.breaker = breaker;
    }

    /**
     * 在熔断与重试保护下执行一次外部调用。
     *
     * @param system 目标系统（决定熔断维度与错误文案）
     * @param action 真正的调用
     * @return 调用结果
     * @throws BusinessException 熔断打开或重试耗尽时抛 E10006
     */
    public <T> T execute(ExternalSystem system, Supplier<T> action) {
        if (!breaker.tryAcquire(system)) {
            throw new BusinessException(ErrorCode.E10006,
                system.displayName() + "（熔断中，请稍后再试）");
        }
        RuntimeException last = null;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                T value = action.get();
                breaker.onSuccess(system);
                return value;
            } catch (RuntimeException e) {
                last = e;
                if (attempt < MAX_ATTEMPTS) {
                    sleep(BACKOFF_MILLIS[attempt - 1]);
                }
            }
        }
        breaker.onFailure(system);
        // 业务性失败（对端明确拒绝/单据不存在）不能被改写成通用 E10006：
        // code 决定前端提示与重试引导，args 里是值班定位唯一的线索。
        // 重试本身仍按幂等键复用，对端保证同键只受理一次。
        if (last instanceof BusinessException business) {
            throw business;
        }
        throw new BusinessException(ErrorCode.E10006, system.displayName()
            + (last == null || last.getMessage() == null ? "" : "：" + last.getMessage()));
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ErrorCode.E10005);
        }
    }
}