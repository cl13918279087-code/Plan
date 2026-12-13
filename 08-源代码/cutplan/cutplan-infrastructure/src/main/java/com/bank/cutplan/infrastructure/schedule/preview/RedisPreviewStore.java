package com.bank.cutplan.infrastructure.schedule.preview;

import com.bank.cutplan.infrastructure.support.InfrastructureJson;
import com.bank.cutplan.schedule.domain.model.SchedulePreview;
import com.bank.cutplan.schedule.domain.repository.PreviewStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Redis 版预览令牌存储（T-S2-09）。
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
 */
public class RedisPreviewStore implements PreviewStore {

    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;

    public RedisPreviewStore(StringRedisTemplate redis) {
        this(redis, InfrastructureJson.mapper());
    }

    public RedisPreviewStore(StringRedisTemplate redis, ObjectMapper mapper) {
        this.redis = Objects.requireNonNull(redis, "redis");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @Override
    public void put(String scope, String token, SchedulePreview preview, Duration ttl) {
        Objects.requireNonNull(preview, "preview");
        Objects.requireNonNull(ttl, "ttl");
        redis.opsForValue().set(key(scope, token), write(preview), ttl);
    }

    @Override
    public Optional<SchedulePreview> take(String scope, String token) {
        return read(redis.opsForValue().getAndDelete(key(scope, token)));
    }

    @Override
    public Optional<SchedulePreview> peek(String scope, String token) {
        return read(redis.opsForValue().get(key(scope, token)));
    }

    private static String key(String scope, String token) {
        return scope + ":" + token;
    }

    private String write(SchedulePreview preview) {
        try {
            return mapper.writeValueAsString(preview);
        } catch (Exception e) {
            throw new IllegalStateException("预览序列化失败", e);
        }
    }

    private Optional<SchedulePreview> read(String json) {
        if (json == null || json.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(mapper.readValue(json, SchedulePreview.class));
        } catch (Exception e) {
            throw new IllegalStateException("预览反序列化失败", e);
        }
    }
}
