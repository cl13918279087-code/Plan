package com.bank.cutplan.infrastructure.schedule.preview;

import com.bank.cutplan.schedule.domain.repository.PreviewStore;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import org.springframework.dao.DataAccessException;

/**
 * 预览存储的降级外壳（T-S5-06 缺陷修复）。
 *
 * <p>为什么需要它：压测里 Redis 掉线时，{@code /reschedule/preview} 直接抛
 * {@code RedisConnectionFailureException}，被全局异常处理器兜成 500「系统繁忙」。
 * 对用户来说这和「计划算不过来」没有区别，运维也拿不到可行动的信息；
 * 而它实际是**一个依赖不可用**，导出的应是 503 + 明确的依赖名。
 *
 * <p>刻意不做「Redis 挂了就用本地内存顶」的降级：预览令牌在多实例之间要共享，
 * 单机内存兜底会让 A 实例发的令牌在 B 实例上查不到，表现为「偶发令牌无效」，
 * 比直接报错更难查。
 *
 * @param <T> 载荷类型
 */
public class ResilientPreviewStore<T> implements PreviewStore<T> {

    /** 依赖名，出现在错误消息里。 */
    static final String DEPENDENCY = "预览缓存（Redis）";

    private final PreviewStore<T> delegate;

    public ResilientPreviewStore(PreviewStore<T> delegate) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
    }

    @Override
    public void put(String scope, String token, T payload, Duration ttl) {
        try {
            delegate.put(scope, token, payload, ttl);
        } catch (DataAccessException e) {
            throw unavailable(e);
        }
    }

    @Override
    public Optional<T> take(String scope, String token) {
        try {
            return delegate.take(scope, token);
        } catch (DataAccessException e) {
            throw unavailable(e);
        }
    }

    @Override
    public Optional<T> peek(String scope, String token) {
        try {
            return delegate.peek(scope, token);
        } catch (DataAccessException e) {
            throw unavailable(e);
        }
    }

    private static BusinessException unavailable(DataAccessException cause) {
        return new BusinessException(ErrorCode.E10006, cause, DEPENDENCY);
    }
}
