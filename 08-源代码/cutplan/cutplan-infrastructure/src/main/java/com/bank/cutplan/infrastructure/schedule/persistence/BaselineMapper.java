package com.bank.cutplan.infrastructure.schedule.persistence;

import com.bank.cutplan.schedule.domain.model.Baseline;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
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
 * 基线持久化（T-S4-06）。
 *
 * <p>{@code snapshot} 是 jsonb 列，插入时显式 CAST：PG 不会把 varchar 隐式转 jsonb，
 * 不 CAST 直接报 {@code column "snapshot" is of type jsonb but expression is of type character varying}。
 *
 * <p>撤销用条件 {@code status='ACTIVE'}：并发发布时两个人都会尝试撤销同一条，
 * 靠受影响行数区分「我撤销成功」与「别人先动了手」，不需要额外加锁。
 */
@Mapper
public interface BaselineMapper {

    String COLUMNS = "id, plan_id, baseline_no, snapshot, task_count, status, published_by,"
        + " published_at, revoked_by, revoked_at, revoke_reason";

    @Select("SELECT " + COLUMNS + " FROM sch_baseline WHERE plan_id = #{planId}"
        + " AND status = 'ACTIVE' ORDER BY baseline_no DESC LIMIT 1")
    @Results({
        @Result(column = "id", property = "id"),
        @Result(column = "plan_id", property = "planId"),
        @Result(column = "baseline_no", property = "baselineNo"),
        @Result(column = "snapshot", property = "snapshot"),
        @Result(column = "task_count", property = "taskCount"),
        @Result(column = "status", property = "status"),
        @Result(column = "published_by", property = "publishedBy"),
        @Result(column = "published_at", property = "publishedAt"),
        @Result(column = "revoked_by", property = "revokedBy"),
        @Result(column = "revoked_at", property = "revokedAt"),
        @Result(column = "revoke_reason", property = "revokeReason")
    })
    BaselineRow findActive(@Param("planId") long planId);

    @Select("SELECT COALESCE(MAX(baseline_no), 0) + 1 FROM sch_baseline WHERE plan_id = #{planId}")
    int nextBaselineNo(@Param("planId") long planId);

    @Insert("INSERT INTO sch_baseline (plan_id, baseline_no, snapshot, task_count, status,"
        + " published_by, published_at) VALUES (#{row.planId}, #{row.baselineNo},"
        + " CAST(#{row.snapshot} AS jsonb), #{row.taskCount}, #{row.status},"
        + " #{row.publishedBy}, #{row.publishedAt})")
    @Options(useGeneratedKeys = true, keyProperty = "row.id", keyColumn = "id")
    int insert(@Param("row") BaselineRow row);

    @Update("UPDATE sch_baseline SET status = 'REVOKED', revoked_by = #{operatorId},"
        + " revoked_at = #{at}, revoke_reason = #{reason}"
        + " WHERE id = #{id} AND status = 'ACTIVE'")
    int revoke(@Param("id") long id, @Param("operatorId") long operatorId,
               @Param("at") OffsetDateTime at, @Param("reason") String reason);

    @Select("SELECT " + COLUMNS + " FROM sch_baseline WHERE plan_id = #{planId}"
        + " ORDER BY baseline_no DESC")
    @Results({
        @Result(column = "id", property = "id"),
        @Result(column = "plan_id", property = "planId"),
        @Result(column = "baseline_no", property = "baselineNo"),
        @Result(column = "snapshot", property = "snapshot"),
        @Result(column = "task_count", property = "taskCount"),
        @Result(column = "status", property = "status"),
        @Result(column = "published_by", property = "publishedBy"),
        @Result(column = "published_at", property = "publishedAt"),
        @Result(column = "revoked_by", property = "revokedBy"),
        @Result(column = "revoked_at", property = "revokedAt"),
        @Result(column = "revoke_reason", property = "revokeReason")
    })
    List<BaselineRow> listByPlan(@Param("planId") long planId);

    /** 行载体：与 {@code sch_baseline} 列一一对应，时间统一用 {@link OffsetDateTime}。 */
    class BaselineRow {
        public Long id;
        public Long planId;
        public Integer baselineNo;
        public String snapshot;
        public Integer taskCount;
        public String status;
        public Long publishedBy;
        public OffsetDateTime publishedAt;
        public Long revokedBy;
        public OffsetDateTime revokedAt;
        public String revokeReason;

        public static BaselineRow of(Baseline baseline) {
            BaselineRow row = new BaselineRow();
            row.id = baseline.id();
            row.planId = baseline.planId();
            row.baselineNo = baseline.baselineNo();
            row.snapshot = baseline.snapshot();
            row.taskCount = baseline.taskCount();
            row.status = baseline.status();
            row.publishedBy = baseline.publishedBy();
            row.publishedAt = baseline.publishedAt() == null
                ? null : baseline.publishedAt().atOffset(ZoneOffset.UTC);
            row.revokedBy = baseline.revokedBy();
            row.revokedAt = baseline.revokedAt() == null
                ? null : baseline.revokedAt().atOffset(ZoneOffset.UTC);
            row.revokeReason = baseline.revokeReason();
            return row;
        }

        public Baseline toDomain() {
            Baseline.Data data = new Baseline.Data(
                planId == null ? 0L : planId,
                baselineNo == null ? 0 : baselineNo,
                snapshot,
                taskCount == null ? 0 : taskCount,
                status,
                publishedBy == null ? 0L : publishedBy,
                toInstant(publishedAt));
            Baseline.Revocation revocation = revokedBy == null
                ? null
                : new Baseline.Revocation(revokedBy, toInstant(revokedAt), revokeReason);
            return Baseline.restore(id, data, revocation);
        }

        private static Instant toInstant(OffsetDateTime time) {
            return time == null ? null : time.toInstant();
        }
    }
}
