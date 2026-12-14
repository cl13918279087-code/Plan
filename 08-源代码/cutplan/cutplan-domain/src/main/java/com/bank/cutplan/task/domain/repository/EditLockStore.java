package com.bank.cutplan.task.domain.repository;

import java.time.Duration;
import java.util.Optional;

/**
 * 编辑锁存储端口（设计 §8.3 / A-19 / A-20）。
 *
 * <p>编辑锁是**体验优化**，乐观锁是**底线**（设计 §7.2 表）：锁丢了最多让两个人白干一次，
 * 乐观锁失效才是数据被覆盖。所以本端口的实现允许在 Redis 不可用时降级为「无锁模式」，
 * 由实现自己兜住异常，而不是让整个编辑功能挂掉。
 *
 * <p>锁语义：
 * <ul>
 *   <li>键：{@code lock:task:{taskPk}}，TTL 30s，获取方每 10s 续期</li>
 *   <li>获取是原子的：已有持有者则失败，<b>不覆盖</b></li>
 *   <li>续期与释放都要校验持有者：A 不能释放 B 的锁</li>
 * </ul>
 */
public interface EditLockStore {

    /** 锁键名。 */
    static String key(Long taskPk) {
        return "lock:task:" + taskPk;
    }

    /**
     * 尝试获取锁。
     *
     * @return 拿到锁时返回持有者；已被他人持有时返回空
     */
    Optional<EditLockHolder> tryAcquire(Long taskPk, String ownerId, String ownerName,
                                         Duration ttl);

    /**
     * 续期。
     *
     * @return 续期成功返回 true；锁已过期被他人拿走返回 false（前端应提示「你的编辑已失效」）
     */
    boolean renew(Long taskPk, String ownerId, Duration ttl);

    /**
     * 释放。
     *
     * @return 确实由该持有者释放返回 true；否则 false
     */
    boolean release(Long taskPk, String ownerId);

    /** 当前持有者；没有锁或已过期返回空。 */
    Optional<EditLockHolder> holder(Long taskPk);
}
