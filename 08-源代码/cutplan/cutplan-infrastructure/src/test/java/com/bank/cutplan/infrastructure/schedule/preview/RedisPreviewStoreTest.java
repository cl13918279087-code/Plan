package com.bank.cutplan.infrastructure.schedule.preview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Proxy;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

/**
 * 预览令牌存储（T-S2-09 / T-S2-11）。
 *
 * <p>这一层错一次的代价是不可逆的：令牌被用两次 = 同一份变更写两遍。
 * 所以用例盯的是三件事——<b>取即删是原子的</b>、<b>键按 scope 隔离</b>、
 * <b>空值不当成有效载荷</b>。
 *
 * <p>模块约定：手写替身，不引 Mockito。
 */
@DisplayName("RedisPreviewStore")
class RedisPreviewStoreTest {

    /** 与真实载荷同构：一个变更集摘要。 */
    public record SamplePayload(long planId, int changeCount, Instant generatedAt) {
    }

    private FakeRedis redis;
    private RedisPreviewStore<SamplePayload> store;

    @BeforeEach
    void setUp() {
        redis = new FakeRedis();
        store = RedisPreviewStore.of(redis, SamplePayload.class);
    }

    private static SamplePayload payload() {
        return new SamplePayload(9001L, 37, Instant.parse("2026-12-18T10:00:00Z"));
    }

    @Test
    @DisplayName("put：键是 scope:token，值是 JSON，TTL 原样交给 Redis")
    void putWritesScopedKeyWithTtl() {
        store.put("preview:9001", "tok-1", payload(), Duration.ofMinutes(5));

        assertThat(redis.lastKey).isEqualTo("preview:9001:tok-1");
        assertThat(redis.lastTtl).isEqualTo(Duration.ofMinutes(5));
        assertThat(redis.lastValue).contains("\"planId\":9001").contains("\"changeCount\":37");
    }

    @Test
    @DisplayName("撤销与重算是两种令牌：scope 不同，键不互相顶掉")
    void scopesAreIsolated() {
        store.put("preview:9001", "tok", payload(), Duration.ofMinutes(5));
        String previewKey = redis.lastKey;
        store.put("undo:9001", "tok", payload(), Duration.ofMinutes(5));

        assertThat(previewKey).isNotEqualTo(redis.lastKey);
        assertThat(redis.lastKey).isEqualTo("undo:9001:tok");
    }

    @Test
    @DisplayName("put 拒绝 null 载荷与 null TTL：宁可在写入侧报错，也不要写进一个无主令牌")
    void putRejectsNulls() {
        assertThatThrownBy(() -> store.put("preview:1", "tok", null, Duration.ofMinutes(5)))
            .isInstanceOf(NullPointerException.class).hasMessageContaining("payload");
        assertThatThrownBy(() -> store.put("preview:1", "tok", payload(), null))
            .isInstanceOf(NullPointerException.class).hasMessageContaining("ttl");
    }

    @Test
    @DisplayName("take 走 GETDEL：取值与删除是一次原子操作，不是 GET 再 DEL")
    void takeUsesAtomicGetAndDelete() {
        redis.stored = "{\"planId\":9001,\"changeCount\":37,"
            + "\"generatedAt\":\"2026-12-18T10:00:00Z\"}";

        assertThat(store.take("preview:9001", "tok-1")).contains(payload());
        assertThat(redis.lastKey).isEqualTo("preview:9001:tok-1");
        assertThat(redis.getAndDeleteCalls).isEqualTo(1);
        assertThat(redis.getCalls).isZero();
    }

    @Test
    @DisplayName("take 读到不存在的令牌：返回空，不抛")
    void takeMissingTokenIsEmpty() {
        redis.stored = null;

        assertThat(store.take("preview:1", "gone")).isEmpty();
    }

    @Test
    @DisplayName("take 读到空串/纯空白：当成不存在（Redis 里可能有空的占位键）")
    void takeBlankValueIsEmpty() {
        redis.stored = "   ";

        assertThat(store.take("preview:1", "blank")).isEmpty();
    }

    @Test
    @DisplayName("peek 只读不删，令牌还能继续用")
    void peekDoesNotConsumeToken() {
        redis.stored = "{\"planId\":9001,\"changeCount\":37,"
            + "\"generatedAt\":\"2026-12-18T10:00:00Z\"}";

        assertThat(store.peek("preview:9001", "tok-1")).contains(payload());
        assertThat(redis.getCalls).isEqualTo(1);
        assertThat(redis.getAndDeleteCalls).isZero();
    }

    @Test
    @DisplayName("坏正文（被截断/被别的版本写过）：抛 IllegalStateException，不静默返回空")
    void corruptPayloadFailsLoudly() {
        redis.stored = "{\"planId\":9001,\"changeCount\":"; // 截断

        assertThatThrownBy(() -> store.peek("preview:1", "tok"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("预览反序列化失败");
    }

    @Test
    @DisplayName("载荷含无法序列化的内容：抛 IllegalStateException，不让半个 JSON 落进 Redis")
    void unserializablePayloadFailsLoudly() {
        RedisPreviewStore<Object> raw = RedisPreviewStore.of(redis, Object.class);
        // 自引用 Map：Jackson 会因循环引用失败
        Map<String, Object> loop = new java.util.HashMap<>();
        loop.put("self", loop);

        assertThatThrownBy(() -> raw.put("preview:1", "tok", loop, Duration.ofMinutes(1)))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("预览序列化失败");
    }

    @Test
    @DisplayName("of() 用共享 mapper：时间序列化成 ISO 文本，不是数字数组")
    void ofUsesIsoTimeSerialization() {
        store.put("preview:1", "tok", payload(), Duration.ofMinutes(1));

        assertThat(redis.lastValue).contains("\"generatedAt\":\"2026-12-18T10:00:00Z\"")
            .doesNotContain("[");
    }

    // ---------- 替身 ----------

    private static final class FakeRedis extends StringRedisTemplate {

        String stored;
        String lastKey;
        String lastValue;
        Duration lastTtl;
        int getCalls;
        int getAndDeleteCalls;

        @Override
        @SuppressWarnings("unchecked")
        public ValueOperations<String, String> opsForValue() {
            return (ValueOperations<String, String>) Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {ValueOperations.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("set".equals(name) && args != null && args.length == 3) {
                        lastKey = (String) args[0];
                        lastValue = (String) args[1];
                        lastTtl = (Duration) args[2];
                        return null;
                    }
                    if ("get".equals(name) && args != null && args.length == 1) {
                        getCalls++;
                        lastKey = (String) args[0];
                        return stored;
                    }
                    if ("getAndDelete".equals(name) && args != null && args.length == 1) {
                        getAndDeleteCalls++;
                        lastKey = (String) args[0];
                        String value = stored;
                        stored = null;
                        return value;
                    }
                    throw new UnsupportedOperationException("FakeRedis 未实现: " + name);
                });
        }

    }
}
