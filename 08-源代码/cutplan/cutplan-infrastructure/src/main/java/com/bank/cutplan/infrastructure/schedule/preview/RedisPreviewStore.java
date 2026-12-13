package com.bank.cutplan.infrastructure.schedule.preview;

import com.bank.cutplan.infrastructure.support.InfrastructureJson;
import com.bank.cutplan.schedule.domain.repository.PreviewStore;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Redis 版预览令牌存储（T-S2-09 / T-S2-11）。
 *
 * <p>为什么预览结果必须放服务端（设计 §5.6.1）：5000 任务的变更集可能有上千项，
 * 回传给前端体积大且可被篡改；放服务端还能天然实现「5 分钟未确认自动失效」。
 *
 * <p>{@code take} 用的是 Redis 的 {@code GETDEL}：取值与删除是一个原子动作。
 * 若拆成「GET 再 DEL」，两次请求同时到达时可能都读到内容，令牌就被用了两次；
 * 令牌一旦被日志或浏览器历史带出去，重放就会真的把变更写两遍。
 *
 * <p>键的构成：{@code scope:token}，scope 形如 {@code preview:{planId}}。
 * 撤销预览与重算预览是两种令牌，混在一个命名空间里会互相顶掉。
 *
 * @param <T> 令牌承载的载荷类型
 */
public class RedisPreviewStore<T> implements PreviewStore<T> {

    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;
    private final JavaType payloadType;

    public RedisPreviewStore(StringRedisTemplate redis, ObjectMapper mapper, JavaType payloadType) {
        this.redis = Objects.requireNonNull(redis, "redis");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        this.payloadType = Objects.requireNonNull(payloadType, "payloadType");
    }

    /**
     * 按载荷类型建一个存储实例。
     *
     * <p>反序列化需要知道载荷的具体类型：{@code SchedulePreview} 与 {@code UndoTicket}
     * 结构完全不同，只按原始类型读回来会得到一堆空字段。
     */
    public static <T> RedisPreviewStore<T> of(StringRedisTemplate redis, Class<T> payloadType) {
        ObjectMapper mapper = InfrastructureJson.mapper();
        return new RedisPreviewStore<>(redis, mapper,
            mapper.getTypeFactory().constructType(payloadType));
    }

    @Override
    public void put(String scope, String token, T payload, Duration ttl) {
        Objects.requireNonNull(payload, "payload");
        Objects.requireNonNull(ttl, "ttl");
        redis.opsForValue().set(key(scope, token), write(payload), ttl);
    }

    @Override
    public Optional<T> take(String scope, String token) {
        return read(redis.opsForValue().getAndDelete(key(scope, token)));
    }

    @Override
    public Optional<T> peek(String scope, String token) {
        return read(redis.opsForValue().get(key(scope, token)));
    }

    private static String key(String scope, String token) {
        return scope + ":" + token;
    }

    private String write(T payload) {
        try {
            return mapper.writeValueAsString(payload);
        } catch (Exception e) {
            throw new IllegalStateException("预览序列化失败", e);
        }
    }

    private Optional<T> read(String json) {
        if (json == null || json.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(mapper.readValue(json, payloadType));
        } catch (Exception e) {
            throw new IllegalStateException("预览反序列化失败", e);
        }
    }
}
