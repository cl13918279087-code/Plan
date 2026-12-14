package com.bank.cutplan.infrastructure.io.persistence;

import com.bank.cutplan.io.domain.model.ExportJob;
import com.bank.cutplan.io.domain.model.ExportStatus;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Result;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 导出任务持久化（T-S4-03）。
 *
 * <p>状态推进用条件更新：{@code WHERE id = ? AND status = ?}，
 * 靠受影响行数判断「是不是我来推的」，避免两个 worker 同时把一个任务推进两次。
 */
@Mapper
public interface ExportJobMapper {

    String COLUMNS = "id, plan_id, template_id, status, file_token, total_rows, error_message,"
        + " created_at, created_by, finished_at";

    @Insert("INSERT INTO export_job (plan_id, template_id, status, created_at, created_by)"
        + " VALUES (#{row.planId}, #{row.templateId}, #{row.status}, #{row.createdAt},"
        + " #{row.createdBy})")
    @Options(useGeneratedKeys = true, keyProperty = "row.id", keyColumn = "id")
    int insert(@Param("row") ExportJobRow row);

    @Select("SELECT " + COLUMNS + " FROM export_job WHERE id = #{id}")
    @Results({
        @Result(column = "id", property = "id"),
        @Result(column = "plan_id", property = "planId"),
        @Result(column = "template_id", property = "templateId"),
        @Result(column = "status", property = "status"),
        @Result(column = "file_token", property = "fileToken"),
        @Result(column = "total_rows", property = "totalRows"),
        @Result(column = "error_message", property = "errorMessage"),
        @Result(column = "created_at", property = "createdAt"),
        @Result(column = "created_by", property = "createdBy"),
        @Result(column = "finished_at", property = "finishedAt")
    })
    ExportJobRow findById(@Param("id") long id);

    @Update("UPDATE export_job SET status = #{status}, file_token = #{fileToken},"
        + " total_rows = #{totalRows}, error_message = #{errorMessage}, finished_at = #{finishedAt}"
        + " WHERE id = #{id} AND status = #{fromStatus}")
    int updateState(@Param("id") long id, @Param("fromStatus") String fromStatus,
                    @Param("status") String status, @Param("fileToken") String fileToken,
                    @Param("totalRows") Integer totalRows,
                    @Param("errorMessage") String errorMessage,
                    @Param("finishedAt") OffsetDateTime finishedAt);

    /** 行载体：与 {@code export_job} 列一一对应。 */
    class ExportJobRow {
        public Long id;
        public Long planId;
        public Long templateId;
        public String status;
        public String fileToken;
        public Integer totalRows;
        public String errorMessage;
        public OffsetDateTime createdAt;
        public Long createdBy;
        public OffsetDateTime finishedAt;

        public static ExportJobRow of(ExportJob job) {
            ExportJobRow row = new ExportJobRow();
            row.id = job.id();
            row.planId = job.request().planId();
            row.templateId = job.request().templateId();
            row.status = job.state().status().name();
            row.fileToken = job.state().fileToken();
            row.totalRows = job.state().totalRows();
            row.errorMessage = job.state().errorMessage();
            row.createdAt = job.created().at() == null
                ? null : job.created().at().atOffset(ZoneOffset.UTC);
            row.createdBy = job.created().by();
            row.finishedAt = job.state().finishedAt() == null
                ? null : job.state().finishedAt().atOffset(ZoneOffset.UTC);
            return row;
        }

        public ExportJob toDomain() {
            ExportJob.Request request = new ExportJob.Request(
                planId == null ? 0L : planId, templateId);
            ExportJob.State state = new ExportJob.State(
                ExportStatus.valueOf(status), fileToken, totalRows, errorMessage,
                finishedAt == null ? null : finishedAt.toInstant());
            ExportJob.Created created = new ExportJob.Created(
                createdAt == null ? null : createdAt.toInstant(),
                createdBy == null ? 0L : createdBy);
            return ExportJob.restore(id, request, state, created);
        }
    }
}
