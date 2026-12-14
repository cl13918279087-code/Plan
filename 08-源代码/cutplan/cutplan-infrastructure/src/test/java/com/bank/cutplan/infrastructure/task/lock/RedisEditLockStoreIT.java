package com.bank.cutplan.infrastructure.task.lock;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.task.domain.repository.EditLockHolder;
import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Redis 编辑锁存储集成测试（T-S3-10），跑真实 Redis。
 *
 * <p>要验的是内存实现验不出来的三件事：{@code SET NX} 真的互斥、
 * 续期/释放的 Lua 脚本只放行持有者、TTL 到点锁真的消失。
 *
 * <p>本机没跑 Redis 时整体跳过而非伪装通过——这些性质在内存 Map 上无从验证。
 */
class RedisEditLockStoreIT {

    private static final String HOST = System.getProperty("it.redis.host", "localhost");
    private static final int PORT = Integer.getInteger("it.redis.port", 6379);
    private static final Long TASK_PK = 987_654_321L;

    private LettuceConnectionFactory factory;
    private StringRedisTemplate template;
    private RedisEditLockStore store;

    @BeforeEach
    void setUp() {
        Assumptions.assumeTrue(redisReachable(),
            "本机未运行 Redis（" + HOST + ":" + PORT + "），跳过 Redis 集成测试");
        factory = new LettuceConnectionFactory(new RedisStandaloneConfiguration(HOST, PORT));
        factory.afterPropertiesSet();
        template = new StringRedisTemplate(factory);
        template.afterPropertiesSet();
        store = new RedisEditLockStore(template);
        store.release(TASK_PK, "1001");
        store.release(TASK_PK, "1002");
    }

    @AfterEach
    void tearDown() {
        if (template != null) {
            template.delete("lock:task:" + TASK_PK);
        }
        if (factory != null) {
            factory.destroy();
        }
    }

    @Test
    @DisplayName("SET NX 互斥：第二个人拿不到，且能查到是第一个人持有")
    void acquireIsExclusive() {
        Optional<EditLockHolder> first = store.tryAcquire(TASK_PK, "1001", "张三",
            Duration.ofSeconds(30));
        Optional<EditLockHolder> second = store.tryAcquire(TASK_PK, "1002", "李四",
            Duration.ofSeconds(30));

        assertThat(first).isPresent();
        assertThat(second).isEmpty();
        assertThat(store.holder(TASK_PK))
            .get()
            .satisfies(h -> {
                assertThat(h.ownerId()).isEqualTo("1001");
                assertThat(h.ownerName()).isEqualTo("张三");
            });
    }

    @Test
    @DisplayName("TTL 真的生效：1 秒后锁自然消失，别人随即可以拿到")
    void ttlExpires() throws InterruptedException {
        store.tryAcquire(TASK_PK, "1001", "张三", Duration.ofMillis(300));

        Thread.sleep(600);

        assertThat(store.holder(TASK_PK)).isEmpty();
        assertThat(store.tryAcquire(TASK_PK, "1002", "李四", Duration.ofSeconds(30)))
            .isPresent();
    }

    @Test
    @DisplayName("续期只放行持有者，且把过期时间往后推")
    void renewOnlyByHolder() {
        store.tryAcquire(TASK_PK, "1001", "张三", Duration.ofSeconds(3));
        long before = store.holder(TASK_PK).orElseThrow().expiresAt().toEpochMilli();

        assertThat(store.renew(TASK_PK, "1002", Duration.ofSeconds(30))).isFalse();
        assertThat(store.renew(TASK_PK, "1001", Duration.ofSeconds(30))).isTrue();

        EditLockHolder renewed = store.holder(TASK_PK).orElseThrow();
        assertThat(renewed.ownerId()).isEqualTo("1001");
        assertThat(renewed.expiresAt().toEpochMilli()).isGreaterThan(before);
    }

    @Test
    @DisplayName("释放只放行持有者：他人释放不动别人的锁")
    void releaseOnlyByHolder() {
        store.tryAcquire(TASK_PK, "1001", "张三", Duration.ofSeconds(30));

        assertThat(store.release(TASK_PK, "1002")).isFalse();
        assertThat(store.holder(TASK_PK)).isPresent();

        assertThat(store.release(TASK_PK, "1001")).isTrue();
        assertThat(store.holder(TASK_PK)).isEmpty();
    }

    @Test
    @DisplayName("显示名里的竖线不会把锁值解析串位")
    void pipeInNameDoesNotBreakParsing() {
        store.tryAcquire(TASK_PK, "1001", "张|三", Duration.ofSeconds(30));

        assertThat(store.holder(TASK_PK))
            .get()
            .extracting(EditLockHolder::ownerName)
            .isEqualTo("张三");
    }

    private static boolean redisReachable() {
        try (java.net.Socket socket = new java.net.Socket()) {
            socket.connect(new java.net.InetSocketAddress(HOST, PORT), 300);
            return true;
        } catch (java.io.IOException e) {
            return false;
        }
    }
}