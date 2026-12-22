package com.bank.cutplan.task.domain.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 编辑锁的端口契约（设计 §8.3）。
 *
 * <p>编辑锁是**体验优化**，乐观锁才是底线：锁错了最多让人白干一次，乐观锁失效才是数据被覆盖。
 * 正因为它是"软"的，显示名这类细节更要保——前端唯一的提示就是这句话，
 * 拼不出名字时必须退化成「用户 {ownerId}」，不能显示空白让人以为没人在编辑。
 */
@DisplayName("EditLockHolder / EditLockStore")
class EditLockHolderTest {

    private static final Instant EXPIRES = Instant.parse("2026-12-23T02:00:30Z");

    @Test
    @DisplayName("有名字时直接显示名字")
    void showsOwnerName() {
        EditLockHolder holder = new EditLockHolder(1L, "chenli", "陈黎", EXPIRES);

        assertThat(holder.displayName()).isEqualTo("陈黎");
        assertThat(holder.taskPk()).isEqualTo(1L);
        // 前端用它算「还剩多少秒可编辑」
        assertThat(holder.expiresAt()).isEqualTo(EXPIRES);
    }

    @Test
    @DisplayName("名字缺失或空白时退化为「用户 {ownerId}」：不能显示空白让人以为没人在编辑")
    void fallsBackToOwnerId() {
        assertThat(new EditLockHolder(1L, "u123", null, EXPIRES).displayName())
            .isEqualTo("用户 u123");
        assertThat(new EditLockHolder(1L, "u123", "", EXPIRES).displayName())
            .isEqualTo("用户 u123");
        assertThat(new EditLockHolder(1L, "u123", "   ", EXPIRES).displayName())
            .isEqualTo("用户 u123");
    }

    @Test
    @DisplayName("锁键格式固定为 lock:task:{pk}：实现与运维脚本都按它匹配，改名等于集体失联")
    void keyFormat() {
        assertThat(EditLockStore.key(42L)).isEqualTo("lock:task:42");
    }

    @Test
    @DisplayName("端口可被最小实现替代：降级为无锁模式时接口仍然完整")
    void portIsImplementable() {
        EditLockStore noLock = new EditLockStore() {
            @Override
            public Optional<EditLockHolder> tryAcquire(Long taskPk, String ownerId,
                                                       String ownerName, Duration ttl) {
                return Optional.empty();
            }

            @Override
            public boolean renew(Long taskPk, String ownerId, Duration ttl) {
                return false;
            }

            @Override
            public boolean release(Long taskPk, String ownerId) {
                return false;
            }

            @Override
            public Optional<EditLockHolder> holder(Long taskPk) {
                return Optional.empty();
            }
        };

        // Redis 不可用时就是这个形态：不抛异常，编辑功能照常，靠乐观锁兜底
        assertThat(noLock.tryAcquire(1L, "u1", "陈黎", Duration.ofSeconds(30))).isEmpty();
        assertThat(noLock.renew(1L, "u1", Duration.ofSeconds(30))).isFalse();
        assertThat(noLock.release(1L, "u1")).isFalse();
        assertThat(noLock.holder(1L)).isEmpty();
    }
}