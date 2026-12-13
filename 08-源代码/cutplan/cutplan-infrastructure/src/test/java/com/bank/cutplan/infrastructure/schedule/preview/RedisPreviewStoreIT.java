package com.bank.cutplan.infrastructure.schedule.preview;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.schedule.domain.model.ChangeField;
import com.bank.cutplan.schedule.domain.model.PreviewItem;
import com.bank.cutplan.schedule.domain.model.SchedulePreview;
import com.bank.cutplan.schedule.domain.model.ScheduleResult.ScheduleConflict;
import com.bank.cutplan.schedule.domain.model.ScheduleResult.ConflictType;
import com.bank.cutplan.task.domain.model.ChangeCause;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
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
 * Redis 预览令牌存储集成测试（T-S2-09），跑真实 Redis。
 *
 * <p>要验的是三件只有真 Redis 才能确认的事：TTL 到点真的过期、
 * {@code GETDEL} 的取值与删除是原子的（令牌不会被用两次）、预览内容往返不丢字段。
 *
 * <p>本机没跑 Redis 时整体跳过，而不是伪装通过：Redis 的过期与原子性
 * 在内存实现上验不出来，跳过时会在报告里留下明确的记录。
 */
class RedisPreviewStoreIT {

    private static final String HOST = System.getProperty("it.redis.host", "localhost");
    private static final int PORT = Integer.getInteger("it.redis.port", 6379);

    private LettuceConnectionFactory factory;
    private StringRedisTemplate template;
    private RedisPreviewStore<SchedulePreview> store;

    @BeforeEach
    void setUp() {
        Assumptions.assumeTrue(redisReachable(),
            "本机未运行 Redis（" + HOST + ":" + PORT + "），跳过 Redis 集成测试");
        factory = new LettuceConnectionFactory(
            new RedisStandaloneConfiguration(HOST, PORT));
        factory.afterPropertiesSet();
        template = new StringRedisTemplate(factory);
        template.afterPropertiesSet();
        store = RedisPreviewStore.of(template, SchedulePreview.class);
    }

    @AfterEach
    void tearDown() {
        if (factory != null) {
            factory.destroy();
        }
    }

    @Test
    @DisplayName("写入后能读回：字段、版本快照、冲突清单都保真")
    void roundTripKeepsContent() {
        SchedulePreview preview = sample();

        store.put("preview:1", "pv_test", preview, Duration.ofMinutes(5));

        SchedulePreview loaded = store.peek("preview:1", "pv_test").orElseThrow();
        assertThat(loaded.planId()).isEqualTo(1L);
        assertThat(loaded.cause()).isEqualTo(ChangeCause.CASCADE);
        assertThat(loaded.items()).hasSize(1);
        assertThat(loaded.items().get(0).field()).isEqualTo(ChangeField.PLAN_START);
        assertThat(loaded.items().get(0).before()).isEqualTo("2026-12-20T09:00:00Z");
        assertThat(loaded.baseVersions()).containsEntry(2L, 7);
        assertThat(loaded.conflicts()).hasSize(1);
        assertThat(loaded.conflicts().get(0).type()).isEqualTo(ConflictType.CONSTRAINT_BROKEN);
        assertThat(loaded.changedTaskCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("取即删：第一次拿到，第二次拿不到（防重放）")
    void takeIsAtomic() {
        store.put("preview:1", "pv_take", sample(), Duration.ofMinutes(5));

        Optional<SchedulePreview> first = store.take("preview:1", "pv_take");
        Optional<SchedulePreview> second = store.take("preview:1", "pv_take");

        assertThat(first).isPresent();
        assertThat(second).isEmpty();
    }

    @Test
    @DisplayName("TTL 到期：令牌自动失效")
    void tokenExpires() throws Exception {
        store.put("preview:1", "pv_ttl", sample(), Duration.ofSeconds(1));

        assertThat(store.peek("preview:1", "pv_ttl")).isPresent();
        Thread.sleep(1500);
        assertThat(store.peek("preview:1", "pv_ttl")).isEmpty();
        assertThat(store.take("preview:1", "pv_ttl")).isEmpty();
    }

    @Test
    @DisplayName("不同 scope 的令牌互不干扰")
    void scopesAreIsolated() {
        store.put("preview:1", "pv_same", sample(), Duration.ofMinutes(5));
        store.put("undo:1", "pv_same", sample(), Duration.ofMinutes(5));

        assertThat(store.peek("preview:1", "pv_same")).isPresent();
        assertThat(store.take("preview:1", "pv_same")).isPresent();
        assertThat(store.peek("undo:1", "pv_same")).isPresent();
    }

    private static SchedulePreview sample() {
        return new SchedulePreview(1L, ChangeCause.CASCADE,
            List.of(new PreviewItem(2L, "000002", ChangeField.PLAN_START,
                "2026-12-20T09:00:00Z", "2026-12-20T10:00:00Z")),
            List.of(new ScheduleConflict(3L, ConflictType.CONSTRAINT_BROKEN, "锁定节点被挤")),
            List.of(),
            Map.of(2L, 7),
            Instant.parse("2026-12-20T08:00:00Z"));
    }

    private static boolean redisReachable() {
        try (java.net.Socket socket = new java.net.Socket()) {
            socket.connect(new java.net.InetSocketAddress(HOST, PORT), 500);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
