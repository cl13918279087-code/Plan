package com.bank.cutplan.task.domain.repository;

import com.bank.cutplan.task.domain.repository.EditLockHolder;
import com.bank.cutplan.task.domain.repository.EditLockStore;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 内存版编辑锁（测试替身）。
 *
 * <p>行为与 Redis 版一致（同进程内有效）：够用来验证「别人持有锁时写操作被拒」
 * 这类应用层规则，不需要真的连 Redis。
 *
 * <p>生产实现是 {@code RedisEditLockStore}；本类只活在测试里，
 * 多实例部署时的限制对它不适用。
 */
public class InMemoryEditLockStore implements EditLockStore {

    /** 任务主键 → 持有者。 */
    private final Map<Long, EditLockHolder> holders = new ConcurrentHashMap<>();

    @Override
    public Optional<EditLockHolder> tryAcquire(Long taskPk, String ownerId, String ownerName,
                                                Duration ttl) {
        Instant expiresAt = Instant.now().plus(ttl);
        EditLockHolder mine = new EditLockHolder(taskPk, ownerId, ownerName, expiresAt);
        EditLockHolder existing = holders.putIfAbsent(taskPk, mine);
        if (existing == null) {
            return Optional.of(mine);
        }
        if (isExpired(existing)) {
            // 过期锁当成没有：先占位再校验，避免两个线程同时判定「过期」而双双成功
            holders.replace(taskPk, existing, mine);
            return Optional.of(mine);
        }
        return Optional.empty();
    }

    @Override
    public boolean renew(Long taskPk, String ownerId, Duration ttl) {
        EditLockHolder current = holders.get(taskPk);
        if (current == null || !ownerId.equals(current.ownerId())) {
            return false;
        }
        holders.put(taskPk, new EditLockHolder(taskPk, current.ownerId(), current.ownerName(),
            Instant.now().plus(ttl)));
        return true;
    }

    @Override
    public boolean release(Long taskPk, String ownerId) {
        EditLockHolder current = holders.get(taskPk);
        if (current == null || !ownerId.equals(current.ownerId())) {
            return false;
        }
        holders.remove(taskPk);
        return true;
    }

    @Override
    public Optional<EditLockHolder> holder(Long taskPk) {
        EditLockHolder current = holders.get(taskPk);
        if (current == null) {
            return Optional.empty();
        }
        if (isExpired(current)) {
            holders.remove(taskPk, current);
            return Optional.empty();
        }
        return Optional.of(current);
    }

    private static boolean isExpired(EditLockHolder holder) {
        return holder.expiresAt().isBefore(Instant.now());
    }
}
