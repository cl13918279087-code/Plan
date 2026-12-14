package com.bank.cutplan.infrastructure.mq;

import java.time.OffsetDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Result;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 本地消息表持久化（T-S4-09）。
 *
 * <p>认领用 {@code FOR UPDATE SKIP LOCKED}：两个实例同时扫到同一批待投消息时，
 * 后扫的那个直接跳过被行锁锁住的行，两边各投各的，不会重复消费
 * （设计 §8.5 / §8.8 并发场景验证矩阵最后一行）。
 *
 * <p>{@code payload} 是 jsonb 列：插入要显式 CAST（PG 不做 varchar→jsonb 的隐式转换），
 * 读取显式 {@code ::text}（否则驱动回传 PGobject，映射成 String 会拿到对象字面量）。
 */
@Mapper
public interface OutboxMapper {

    String COLUMNS = "id, topic, payload::text AS payload, retry_count, next_retry_at, created_at";

    @Insert("INSERT INTO msg_outbox (topic, payload) VALUES (#{row.topic},"
        + " CAST(#{row.payload} AS jsonb))")
    @Options(useGeneratedKeys = true, keyProperty = "row.id", keyColumn = "id")
    int insert(@Param("row") OutboxRow row);

    @Select("SELECT " + COLUMNS + " FROM msg_outbox WHERE status = 'PENDING'"
        + " AND next_retry_at <= #{now} ORDER BY id LIMIT #{limit}"
        + " FOR UPDATE SKIP LOCKED")
    @Results({
        @Result(column = "id", property = "id"),
        @Result(column = "topic", property = "topic"),
        @Result(column = "payload", property = "payload"),
        @Result(column = "retry_count", property = "retryCount"),
        @Result(column = "next_retry_at", property = "nextRetryAt"),
        @Result(column = "created_at", property = "createdAt")
    })
    List<OutboxRow> claimPending(@Param("now") OffsetDateTime now, @Param("limit") int limit);

    @Update("UPDATE msg_outbox SET status = 'SENT' WHERE id = #{id} AND status = 'PENDING'")
    int markSent(@Param("id") long id);

    @Update("UPDATE msg_outbox SET retry_count = #{retryCount}, next_retry_at = #{nextRetryAt}"
        + " WHERE id = #{id} AND status = 'PENDING'")
    int reschedule(@Param("id") long id, @Param("retryCount") int retryCount,
                   @Param("nextRetryAt") OffsetDateTime nextRetryAt);

    @Update("UPDATE msg_outbox SET status = 'FAILED', retry_count = #{retryCount}"
        + " WHERE id = #{id} AND status = 'PENDING'")
    int markFailed(@Param("id") long id, @Param("retryCount") int retryCount);

    @Select("SELECT COUNT(*) FROM msg_outbox WHERE status = 'PENDING' AND next_retry_at <= #{now}")
    long countPending(@Param("now") OffsetDateTime now);

    /** 行载体：与 {@code msg_outbox} 列一一对应，时间统一用 {@link OffsetDateTime}。 */
    class OutboxRow {
        public Long id;
        public String topic;
        public String payload;
        public Integer retryCount;
        public OffsetDateTime nextRetryAt;
        public OffsetDateTime createdAt;
    }
}
