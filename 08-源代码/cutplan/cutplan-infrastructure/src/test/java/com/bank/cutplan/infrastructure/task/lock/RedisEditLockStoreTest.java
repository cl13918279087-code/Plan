package com.bank.cutplan.infrastructure.task.lock;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.task.domain.repository.EditLockHolder;
import com.bank.cutplan.task.domain.repository.EditLockStore;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

/**
 * 分布式编辑锁的规则面。
 *
 * <p>锁写错的两个经典姿势这里都覆盖了：
 * <ul>
 *   <li><b>释放/续期不带持有者比对</b> —— 自己超时后把别人的锁删了，两个人同时改同一行</li>
 *   <li><b>Redis 抖动就抛异常</b> —— 编辑功能整体不可用，而它只是体验优化</li>
 * </ul>
 *
 * <p>本模块测试约定是手写替身（不引 Mockito）：这里用 {@link FakeRedis} 子类
 * + {@code ValueOperations} 动态代理，只实现被测类真正调用的三个入口。
 */
@DisplayName("RedisEditLockStore")
class RedisEditLockStoreTest {

    private FakeRedis redis;
    private RedisEditLockStore store;

    @BeforeEach
    void setUp() {
        redis = new FakeRedis();
        store = new RedisEditLockStore(redis);
    }

    @Test
    @DisplayName("抢锁成功：SET NX + 过期时间，锁值是 ownerId|显示名|随机 token")
    void acquireUsesSetNxWithTtl() {
        Optional<EditLockHolder> holder =
            store.tryAcquire(88245L, "5001", "陈黎", Duration.ofSeconds(180));

        assertThat(redis.lastKey).isEqualTo(EditLockStore.key(88245L));
        assertThat(redis.lastTtl).isEqualTo(Duration.ofSeconds(180));
        assertThat(redis.lastValue).startsWith("5001|陈黎|")
            .hasSizeGreaterThan("5001|陈黎|".length());
        assertThat(holder).isPresent();
        assertThat(holder.get().ownerId()).isEqualTo("5001");
        assertThat(holder.get().ownerName()).isEqualTo("陈黎");
        assertThat(holder.get().expiresAt()).isAfter(Instant.now());
    }

    @Test
    @DisplayName("显示名里有竖线：写锁前洗掉，否则解析会错位成 token")
    void acquireSanitizesSeparator() {
        store.tryAcquire(1L, "5001", "陈|黎", Duration.ofSeconds(60));

        assertThat(redis.lastValue.split("\\|", 3)[1]).isEqualTo("陈黎");
    }

    @Test
    @DisplayName("显示名为 null：写成空串，不写出 \"null\" 字面量")
    void acquireHandlesNullName() {
        store.tryAcquire(1L, "5001", null, Duration.ofSeconds(60));

        assertThat(redis.lastValue).startsWith("5001||").doesNotContain("null");
    }

    @Test
    @DisplayName("锁已被占：返回 empty，不覆盖别人的锁")
    void acquireReturnsEmptyWhenHeld() {
        redis.setIfAbsentResult = false;

        assertThat(store.tryAcquire(88245L, "5001", "陈黎", Duration.ofSeconds(180))).isEmpty();
    }

    @Test
    @DisplayName("Redis 挂了：降级成「本端以为拿到锁」（present 而不是空，否则界面反复弹抢占）")
    void acquireDegradesToLocalHolder() {
        redis.failSet = new QueryTimeoutException("redis timeout");

        Optional<EditLockHolder> holder =
            store.tryAcquire(88245L, "5001", "陈黎", Duration.ofSeconds(180));

        assertThat(holder).as("宁可两个人白干一次，也不能让编辑功能整体不可用").isPresent();
        assertThat(holder.get().ownerId()).isEqualTo("5001");
    }

    @Test
    @DisplayName("续期：只把 ownerId + 「|」当比对前缀（换了显示名不该把自己的锁判成别人的）")
    void renewComparesOwnerPrefix() {
        assertThat(store.renew(88245L, "5001", Duration.ofSeconds(180))).isTrue();

        assertThat(redis.lastKeys).containsExactly(EditLockStore.key(88245L));
        assertThat(redis.lastArgs).hasSize(2);
        assertThat(redis.lastArgs[0]).isEqualTo("5001|");
        assertThat(redis.lastArgs[1]).isEqualTo("180000");
    }

    @Test
    @DisplayName("续期被拒（锁已易主）：返回 false，让上层提示「已在别处编辑」")
    void renewReturnsFalseWhenOwnerChanged() {
        redis.scriptResult = 0L;

        assertThat(store.renew(88245L, "5001", Duration.ofSeconds(180))).isFalse();
    }

    @Test
    @DisplayName("续期时 Redis 挂了：返回 true（降级放行，不打断正在编辑的人）")
    void renewDegradesToTrue() {
        redis.failScript = new QueryTimeoutException("redis timeout");

        assertThat(store.renew(88245L, "5001", Duration.ofSeconds(180))).isTrue();
    }

    @Test
    @DisplayName("释放：Lua 比对持有者，返回是否真删到")
    void releaseOnlyWhenOwner() {
        assertThat(store.release(88245L, "5001")).isTrue();
        assertThat(redis.lastArgs[0]).isEqualTo("5001|");

        redis.scriptResult = 0L;
        assertThat(store.release(88245L, "5001")).isFalse();
    }

    @Test
    @DisplayName("释放时 Redis 挂了：返回 false 且不抛（TTL 会兜底自然过期）")
    void releaseDegradesToFalse() {
        redis.failScript = new QueryTimeoutException("redis timeout");

        assertThat(store.release(88245L, "5001")).isFalse();
    }

    @Test
    @DisplayName("查持有者：拆成 ownerId / 显示名，到期时间按剩余 TTL 推算")
    void holderParsesValueAndTtl() {
        redis.stored = "5001|陈黎|tok-1";
        redis.expireMillis = 120_000L;

        Optional<EditLockHolder> holder = store.holder(88245L);

        assertThat(holder).isPresent();
        assertThat(holder.get().ownerId()).isEqualTo("5001");
        assertThat(holder.get().ownerName()).isEqualTo("陈黎");
        assertThat(holder.get().expiresAt()).isAfter(Instant.now().plusSeconds(100));
    }

    @Test
    @DisplayName("查持有者：键不存在 / 空白 / TTL 已到期或不存在 → empty（不能当成有人锁着）")
    void holderEmptyCases() {
        redis.stored = null;
        assertThat(store.holder(1L)).isEmpty();

        redis.stored = "   ";
        assertThat(store.holder(1L)).isEmpty();

        redis.stored = "5001|陈黎|tok";
        redis.expireMillis = 0L;
        assertThat(store.holder(1L)).isEmpty();

        redis.expireMillis = -2L;
        assertThat(store.holder(1L)).isEmpty();
    }

    @Test
    @DisplayName("查持有者：脏值不炸，且不会把半个字段当成人（无分隔符 / 空 ownerId / 缺 token）")
    void holderParsesMalformedValueWithoutInventingOwner() {
        redis.expireMillis = 60_000L;

        // 旧格式或人工改过的值：只有 ownerId。要有名字兜底，不能给前端一个空白的「正在编辑」。
        redis.stored = "5001";
        EditLockHolder onlyId = store.holder(1L).orElseThrow();
        assertThat(onlyId.ownerId()).isEqualTo("5001");
        assertThat(onlyId.ownerName()).isEmpty();
        assertThat(onlyId.displayName()).isEqualTo("用户 5001");

        // ownerId 被清空的脏值：解析出来必须是空串，**不能**被顺手填成某个真实用户，
        // 否则 isSelf 会把锁判给碰巧同号的人（上层据此直接续期/放行）。
        redis.stored = "|陈黎|tok";
        EditLockHolder noOwner = store.holder(1L).orElseThrow();
        assertThat(noOwner.ownerId()).isEmpty();
        assertThat(noOwner.ownerName()).isEqualTo("陈黎");
        assertThat(noOwner.displayName()).as("没 id 才回退，有名字就用名字").isEqualTo("陈黎");

        // 缺 token 的两段值：仍按「id|名字」解析，不能把名字段当 token 丢掉。
        redis.stored = "5001|陈黎";
        EditLockHolder noToken = store.holder(1L).orElseThrow();
        assertThat(noToken.ownerId()).isEqualTo("5001");
        assertThat(noToken.ownerName()).isEqualTo("陈黎");
    }

    @Test
    @DisplayName("查持有者时 Redis 挂了：返回 empty（界面显示「无人编辑」，不弹错）")
    void holderDegradesToEmpty() {
        redis.failGet = new QueryTimeoutException("redis timeout");

        assertThat(store.holder(1L)).isEmpty();
        assertThat(redis.getExpireCalled).isFalse();
    }

    /**
     * 假 Redis：只实现被测类真正用到的东西——{@code opsForValue().setIfAbsent/get}、
     * {@code execute(script,...)}、{@code getExpire}。
     */
    private static final class FakeRedis extends StringRedisTemplate {

        Boolean setIfAbsentResult = true;
        RuntimeException failSet;
        RuntimeException failScript;
        RuntimeException failGet;
        String stored;
        Long expireMillis = 60_000L;
        Long scriptResult = 1L;
        boolean getExpireCalled;

        String lastKey;
        String lastValue;
        Duration lastTtl;
        List<String> lastKeys = new ArrayList<>();
        Object[] lastArgs = new Object[0];

        @Override
        @SuppressWarnings("unchecked")
        public ValueOperations<String, String> opsForValue() {
            return (ValueOperations<String, String>) Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {ValueOperations.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("setIfAbsent".equals(name) && args != null && args.length == 3) {
                        if (failSet != null) {
                            throw failSet;
                        }
                        lastKey = (String) args[0];
                        lastValue = (String) args[1];
                        lastTtl = (Duration) args[2];
                        return setIfAbsentResult;
                    }
                    if ("get".equals(name) && args != null && args.length == 1) {
                        if (failGet != null) {
                            throw failGet;
                        }
                        lastKey = (String) args[0];
                        return stored;
                    }
                    throw new UnsupportedOperationException("FakeRedis 未实现: " + name);
                });
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T execute(RedisScript<T> script, List<String> keys, Object... args) {
            if (failScript != null) {
                throw failScript;
            }
            lastKeys = new ArrayList<>(keys);
            lastArgs = args;
            return (T) scriptResult;
        }

        @Override
        public Long getExpire(String key, TimeUnit timeUnit) {
            getExpireCalled = true;
            return expireMillis;
        }
    }
}
