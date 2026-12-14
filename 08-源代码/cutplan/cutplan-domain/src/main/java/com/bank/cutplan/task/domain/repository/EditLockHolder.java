package com.bank.cutplan.task.domain.repository;

import java.time.Instant;

/**
 * 编辑锁持有者（设计 §8.3）。
 *
 * @param taskPk    被锁定的任务
 * @param ownerId   持有者用户标识（来自 {@code X-User-Id}）
 * @param ownerName 持有者显示名；拿不到时前端回退成「用户 {ownerId}」
 * @param expiresAt 过期时刻；前端用它算「还剩多少秒可编辑」
 */
public record EditLockHolder(Long taskPk, String ownerId, String ownerName, Instant expiresAt) {

    /** 显示名兜底：没有名字也要让用户看得懂「有人在编辑」。 */
    public String displayName() {
        if (ownerName == null || ownerName.isBlank()) {
            return "用户 " + ownerId;
        }
        return ownerName;
    }
}
