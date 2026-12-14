package com.bank.cutplan.infrastructure.task.lock;

import com.bank.cutplan.task.domain.repository.EditLockHolder;
import com.bank.cutplan.task.domain.repository.EditLockStore;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;

/**
 * Redis 版编辑锁（T-S3-10，设计 §8.3）。
 *
 * <p>值格式 {@code ownerId|ownerName|token}。续期与释放都用 Lua 做
 * 「GET 比对前缀 → PEXPIRE / DEL」，比对的是 ownerId 前缀而不是整串：
 * 持有者换过一次显示名时，整串比对会把本人的锁判成别人的锁，续期直接失败。
 *
 * <p>获取用 {@code SET NX PX}（{@code setIfAbsent} 带过期时间），是单条命令的原子操作；
 * 拆成「GET 再 SET」会让两个同时到达的请求都以为拿到了锁。
 *
 * <p><b>Redis 不可用时降级为无锁模式</b>（设计 §8.3 表）：编辑锁是体验优化，
 * 锁没了最多让两个人白干一次；乐观锁仍然兜底，不该因为 Redis 抖动就把整个编辑功能弄挂。
 */
public class RedisEditLockStore implements EditLockStore {

    private static final Logger log = LoggerFactory.getLogger(RedisEditLockStore.class);

    /** 续期：持有者匹配才刷新 TTL。 */
    private static final RedisScript<Long> RENEW_SCRIPT = new DefaultRedisScript<>("""
        local v = redis.call('GET', KEYS[1])
        if v and string.sub(v, 1, string.len(ARGV[1])) == ARGV[1] then
          return redis.call('PEXPIRE', KEYS[1], ARGV[2])
        end
        return 0
        """, Long.class);

    /** 释放：持有者匹配才删。 */
    private static final RedisScript<Long> RELEASE_SCRIPT = new DefaultRedisScript<>("""
        local v = redis.call('GET', KEYS[1])
        if v and string.sub(v, 1, string.len(ARGV[1])) == ARGV[1] then
          return redis.call('DEL', KEYS[1])
        end
        return 0
        """, Long.class);

    private final StringRedisTemplate redis;

    public RedisEditLockStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public Optional<EditLockHolder> tryAcquire(Long taskPk, String ownerId, String ownerName,
                                                Duration ttl) {
        String value = encode(ownerId, ownerName);
        try {
            Boolean acquired = redis.opsForValue().setIfAbsent(key(taskPk), value, ttl);
            if (Boolean.TRUE.equals(acquired)) {
                return Optional.of(new EditLockHolder(taskPk, ownerId, ownerName,
                    Instant.now().plus(ttl)));
            }
            return Optional.empty();
        } catch (DataAccessException e) {
            // 降级：无锁模式。返回一个只存在于本次响应里的持有者，
            // 本端以为拿到了锁（不会反复抢），其他端看不到（不会误提示「有人在编辑」）
            log.warn("Redis 不可用，编辑锁降级为无锁模式 taskPk={} err={}", taskPk, e.getMessage());
            return Optional.of(new EditLockHolder(taskPk, ownerId, ownerName,
                Instant.now().plus(ttl)));
        }
    }

    @Override
    public boolean renew(Long taskPk, String ownerId, Duration ttl) {
        try {
            Long ok = redis.execute(RENEW_SCRIPT, java.util.List.of(key(taskPk)),
                ownerId + "|", String.valueOf(ttl.toMillis()));
            return ok != null && ok > 0;
        } catch (DataAccessException e) {
            log.warn("Redis 不可用，编辑锁续期失败（降级） taskPk={} err={}", taskPk, e.getMessage());
            return true;
        }
    }

    @Override
    public boolean release(Long taskPk, String ownerId) {
        try {
            Long ok = redis.execute(RELEASE_SCRIPT, java.util.List.of(key(taskPk)), ownerId + "|");
            return ok != null && ok > 0;
        } catch (DataAccessException e) {
            log.warn("Redis 不可用，编辑锁释放失败（降级） taskPk={} err={}", taskPk, e.getMessage());
            return false;
        }
    }

    @Override
    public Optional<EditLockHolder> holder(Long taskPk) {
        try {
            String value = redis.opsForValue().get(key(taskPk));
            if (value == null || value.isBlank()) {
                return Optional.empty();
            }
            Long ttlMillis = redis.getExpire(key(taskPk), java.util.concurrent.TimeUnit.MILLISECONDS);
            if (ttlMillis == null || ttlMillis <= 0) {
                return Optional.empty();
            }
            String[] parts = value.split("\\|", 3);
            String ownerId = parts.length > 0 ? parts[0] : "";
            String ownerName = parts.length > 1 ? parts[1] : "";
            return Optional.of(new EditLockHolder(taskPk, ownerId, ownerName,
                Instant.now().plusMillis(ttlMillis)));
        } catch (DataAccessException e) {
            log.warn("Redis 不可用，编辑锁状态查询失败（降级） taskPk={} err={}", taskPk,
                e.getMessage());
            return Optional.empty();
        }
    }

    /** 锁键名（端口上定义，这里转发一下：静态接口方法不能被子类继承）。 */
    private static String key(Long taskPk) {
        return EditLockStore.key(taskPk);
    }

    /** 拼装锁值；显示名里的分隔符要洗掉，否则解析会错位。 */
    private static String encode(String ownerId, String ownerName) {
        // 竖线是字段分隔符：显示名里出现会把解析切错行，直接删掉（人名里本来也不该有它）
        String safeName = ownerName == null ? "" : ownerName.replace("|", "").trim();
        return ownerId + "|" + safeName + "|" + UUID.randomUUID();
    }
}
