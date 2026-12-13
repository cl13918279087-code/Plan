package com.bank.cutplan.schedule.domain.repository;

import com.bank.cutplan.schedule.domain.model.SchedulePreview;
import com.bank.cutplan.shared.ClockSupport;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 预览令牌存储的内存实现（测试替身）。
 *
 * <p>语义与 Redis 实现严格一致：写入带 TTL、{@code take} 取即删、
 * 过期即不可见。放在 domain 的测试源里，是为了让应用层单测不必依赖 Redis
 * （test-jar 随 domain 一起发布，各模块共用一份）。
 *
 * <p>过期判定走 {@link ClockSupport#instant()}：测试可以注入固定时钟，
 * 把时间往前拨 5 分钟就能验证「令牌过期」，不必真的睡 5 分钟。
 */
public class InMemoryPreviewStore implements PreviewStore {

    private final Map<String, Entry> entries = new ConcurrentHashMap<>();

    @Override
    public void put(String scope, String token, SchedulePreview preview, Duration ttl) {
        entries.put(key(scope, token),
            new Entry(preview, ClockSupport.instant().plus(ttl)));
    }

    @Override
    public Optional<SchedulePreview> take(String scope, String token) {
        Entry entry = entries.remove(key(scope, token));
        if (entry == null || entry.isExpired()) {
            return Optional.empty();
        }
        return Optional.of(entry.preview);
    }

    @Override
    public Optional<SchedulePreview> peek(String scope, String token) {
        Entry entry = entries.get(key(scope, token));
        if (entry == null || entry.isExpired()) {
            return Optional.empty();
        }
        return Optional.of(entry.preview);
    }

    /** 当前存着的令牌数（测试观测用）。 */
    public int size() {
        return entries.size();
    }

    private static String key(String scope, String token) {
        return scope + ":" + token;
    }

    /** 一条预览及其到期时刻。 */
    private static final class Entry {

        private final SchedulePreview preview;
        private final Instant expiresAt;

        private Entry(SchedulePreview preview, Instant expiresAt) {
            this.preview = preview;
            this.expiresAt = expiresAt;
        }

        /** 到点即失效：有效期是「至少这么久」，不是「这么久之后还能用」。 */
        private boolean isExpired() {
            return !expiresAt.isAfter(ClockSupport.instant());
        }
    }
}
