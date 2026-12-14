package com.bank.cutplan.infrastructure.io.persistence;

import com.bank.cutplan.io.domain.model.ImportJob;
import java.time.OffsetDateTime;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Result;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 导入任务持久化（T-S4-04）。
 *
 * <p>{@code errors} 是 jsonb：行错误是「一次解析的产物」，只整体读、不按字段查，
 * 拆成子表除了多一次连接没有收益。
 */
@Mapper
public interface ImportJobMapper {

    String COLUMNS = "id, plan_id, file_token, status, strategy, total_rows, error_rows,"
        + " errors::text AS errors, preview_token, created_at, created_by";

    @Insert("INSERT INTO io_import_job (plan_id, file_token, status, strategy, total_rows,"
        + " error_rows, errors, preview_token, created_at, created_by)"
        + " VALUES (#{row.planId}, #{row.fileToken}, #{row.status}, #{row.strategy},"
        + " #{row.totalRows}, #{row.errorRows}, CAST(#{row.errors} AS jsonb), #{row.previewToken},"
        + " #{row.createdAt}, #{row.createdBy})")
    @Options(useGeneratedKeys = true, keyProperty = "row.id", keyColumn = "id")
    int insert(@Param("row") ImportJobRow row);

    @Select("SELECT " + COLUMNS + " FROM io_import_job WHERE id = #{id}")
    @Results({
        @Result(column = "id", property = "id"),
        @Result(column = "plan_id", property = "planId"),
        @Result(column = "file_token", property = "fileToken"),
        @Result(column = "status", property = "status"),
        @Result(column = "strategy", property = "strategy"),
        @Result(column = "total_rows", property = "totalRows"),
        @Result(column = "error_rows", property = "errorRows"),
        @Result(column = "errors", property = "errors"),
        @Result(column = "preview_token", property = "previewToken"),
        @Result(column = "created_at", property = "createdAt"),
        @Result(column = "created_by", property = "createdBy")
    })
    ImportJobRow findById(@Param("id") long id);

    /**
     * 推进状态。
     *
     * <p>刻意不加原状态条件：导入解析是「上传 → 解析 → 预览」一条线走到底，
     * 没有并发推进同一任务的场景（并发上传是两个不同的任务），
     * 加条件反而会让「解析失败置 FAILED」这类更新被静默丢掉。
     */
    @Update("UPDATE io_import_job SET status = #{status}, total_rows = #{totalRows},"
        + " error_rows = #{errorRows}, errors = CAST(#{errors} AS jsonb),"
        + " preview_token = #{previewToken}"
        + " WHERE id = #{id}")
    int updateState(@Param("id") long id, @Param("status") String status,
                    @Param("totalRows") Integer totalRows, @Param("errorRows") Integer errorRows,
                    @Param("errors") String errors, @Param("previewToken") String previewToken);

    /** 行载体：与 {@code io_import_job} 列一一对应；errors 保持 jsonb 文本。 */
    class ImportJobRow {
        public Long id;
        public Long planId;
        public String fileToken;
        public String status;
        public String strategy;
        public Integer totalRows;
        public Integer errorRows;
        public String errors;
        public String previewToken;
        public OffsetDateTime createdAt;
        public Long createdBy;
    }
}
