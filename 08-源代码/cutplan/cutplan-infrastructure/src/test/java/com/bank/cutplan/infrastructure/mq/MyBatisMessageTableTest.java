package com.bank.cutplan.infrastructure.mq;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.messaging.domain.model.OutboxMessage;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 本地消息表（T-S4-09，设计 §8.5）。
 *
 * <p>这一层是「事务消息」的地基：业务写库与消息入表在同一个事务里，
 * 投递失败由定时任务重试。用例盯三处——<b>入表要回填主键</b>（否则后续
 * markSent/reschedule 没有目标行）、<b>时间统一按 UTC 传给 SQL</b>
 * （服务器时区不是 Asia/Shanghai 时，next_retry_at 会偏几个小时）、
 * <b>行载体的 null 要被翻译成业务默认值</b>（DB 里 retry_count 允许 null）。
 *
 * <p>模块约定：手写替身，不引 Mockito。
 */
@DisplayName("MyBatisMessageTable")
class MyBatisMessageTableTest {

    private FakeOutboxMapper mapper;
    private MyBatisMessageTable table;

    @BeforeEach
    void setUp() {
        mapper = new FakeOutboxMapper();
        table = new MyBatisMessageTable(mapper.proxy());
    }

    @Test
    @DisplayName("入表回填主键：insert 后返回数据库生成的自增 id")
    void enqueueReturnsGeneratedId() {
        mapper.generatedId = 8848L;

        long id = table.enqueue("plan.recalc", "{\"planId\":9001}");

        assertThat(id).isEqualTo(8848L);
        assertThat(mapper.inserted.topic).isEqualTo("plan.recalc");
        assertThat(mapper.inserted.payload).isEqualTo("{\"planId\":9001}");
    }

    @Test
    @DisplayName("使用回填主键的 Mapper：入表后 id 落回行对象（不是靠再查一次）")
    void enqueueFillsRowId() {
        mapper.generatedId = 42L;

        assertThat(table.enqueue("t", "{}")).isEqualTo(42L);
        assertThat(mapper.inserted.id).isEqualTo(42L);
    }

    @Test
    @DisplayName("没有回填主键（极端情况）：返回 0 而不是 NPE，让上层能判定异常")
    void enqueueWithoutGeneratedKeyReturnsZero() {
        mapper.generatedId = null;

        assertThat(table.enqueue("t", "{}")).isZero();
    }

    @Test
    @DisplayName("认领待投消息：now 以 UTC 偏移传给 SQL，不受服务器时区影响")
    void claimPendingPassesUtcOffset() {
        Instant now = Instant.parse("2026-12-18T12:00:00Z");

        table.claimPending(now, 20);

        assertThat(mapper.claimNow.getOffset()).isEqualTo(ZoneOffset.UTC);
        assertThat(mapper.claimNow.toInstant()).isEqualTo(now);
        assertThat(mapper.claimLimit).isEqualTo(20);
    }

    @Test
    @DisplayName("行载体转领域对象：retry_count 为 null 时按 0，created_at 为 null 时留 null")
    void mapsRowsToDomain() {
        Instant created = Instant.parse("2026-12-18T11:00:00Z");
        mapper.rows = List.of(
            row(1L, "plan.recalc", "{\"a\":1}", null, created),
            row(2L, "plan.undo", "{\"b\":2}", 3, null));

        List<OutboxMessage> messages = table.claimPending(Instant.now(), 10);

        assertThat(messages).hasSize(2);
        assertThat(messages.get(0).id()).isEqualTo(1L);
        assertThat(messages.get(0).topic()).isEqualTo("plan.recalc");
        assertThat(messages.get(0).payload()).isEqualTo("{\"a\":1}");
        assertThat(messages.get(0).retryCount()).as("null 按 0，不传 null 给重试逻辑").isZero();
        assertThat(messages.get(0).createdAt()).isEqualTo(created);
        assertThat(messages.get(1).retryCount()).isEqualTo(3);
        assertThat(messages.get(1).createdAt()).isNull();
    }

    @Test
    @DisplayName("没有待投消息：返回空列表而不是 null")
    void claimPendingEmpty() {
        mapper.rows = List.of();

        assertThat(table.claimPending(Instant.now(), 5)).isEmpty();
    }

    @Test
    @DisplayName("markSent / markFailed 原样透传影响行数（上层据此判断是否被别人抢先处理）")
    void markPassesThroughAffectedRows() {
        mapper.affected = 1;

        assertThat(table.markSent(7L)).isEqualTo(1);
        assertThat(mapper.lastId).isEqualTo(7L);

        mapper.affected = 0;
        assertThat(table.markFailed(8L, 2)).isZero();
        assertThat(mapper.lastRetryCount).isEqualTo(2);
    }

    @Test
    @DisplayName("reschedule：重试时间按 UTC 偏移传给 SQL，retry_count 一起写回")
    void reschedulePassesUtcOffset() {
        mapper.affected = 1;
        Instant next = Instant.parse("2026-12-18T12:05:00Z");

        assertThat(table.reschedule(9L, 4, next)).isEqualTo(1);

        assertThat(mapper.lastRetryCount).isEqualTo(4);
        assertThat(mapper.lastNextRetryAt.toInstant()).isEqualTo(next);
        assertThat(mapper.lastNextRetryAt.getOffset()).isEqualTo(ZoneOffset.UTC);
    }

    @Test
    @DisplayName("countPending：积压计数按 UTC 偏移查询")
    void countPendingPassesUtcOffset() {
        mapper.pending = 37L;
        Instant now = Instant.parse("2026-12-18T12:00:00Z");

        assertThat(table.countPending(now)).isEqualTo(37L);
        assertThat(mapper.countNow.getOffset()).isEqualTo(ZoneOffset.UTC);
    }

    // ---------- 替身 ----------

    private static OutboxMapper.OutboxRow row(long id, String topic, String payload,
                                              Integer retryCount, Instant createdAt) {
        OutboxMapper.OutboxRow r = new OutboxMapper.OutboxRow();
        r.id = id;
        r.topic = topic;
        r.payload = payload;
        r.retryCount = retryCount;
        r.createdAt = createdAt == null ? null : createdAt.atOffset(ZoneOffset.UTC);
        return r;
    }

    /** 只实现被测类真正调用的入口，其余一律 UnsupportedOperationException。 */
    private static final class FakeOutboxMapper {

        Long generatedId = 1L;
        OutboxMapper.OutboxRow inserted;
        List<OutboxMapper.OutboxRow> rows = new ArrayList<>();
        int affected = 1;
        long pending = 0L;

        OffsetDateTime claimNow;
        int claimLimit;
        OffsetDateTime countNow;
        long lastId;
        int lastRetryCount;
        OffsetDateTime lastNextRetryAt;

        OutboxMapper proxy() {
            return (OutboxMapper) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[] {OutboxMapper.class},
                (p, method, args) -> switch (method.getName()) {
                    case "insert" -> {
                        inserted = (OutboxMapper.OutboxRow) args[0];
                        inserted.id = generatedId;
                        yield 1;
                    }
                    case "claimPending" -> {
                        claimNow = (OffsetDateTime) args[0];
                        claimLimit = (Integer) args[1];
                        yield rows;
                    }
                    case "markSent" -> {
                        lastId = (Long) args[0];
                        yield affected;
                    }
                    case "reschedule" -> {
                        lastId = (Long) args[0];
                        lastRetryCount = (Integer) args[1];
                        lastNextRetryAt = (OffsetDateTime) args[2];
                        yield affected;
                    }
                    case "markFailed" -> {
                        lastId = (Long) args[0];
                        lastRetryCount = (Integer) args[1];
                        yield affected;
                    }
                    case "countPending" -> {
                        countNow = (OffsetDateTime) args[0];
                        yield pending;
                    }
                    default -> throw new UnsupportedOperationException(
                        "FakeOutboxMapper 未实现: " + method.getName());
                });
        }
    }
}
