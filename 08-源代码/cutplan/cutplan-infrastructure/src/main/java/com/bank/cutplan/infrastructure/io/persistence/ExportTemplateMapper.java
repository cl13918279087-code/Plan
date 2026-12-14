package com.bank.cutplan.infrastructure.io.persistence;

import com.bank.cutplan.io.domain.model.ExportTemplate;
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

/**
 * 导出模板持久化（T-S4-01）。
 *
 * <p>模板是只增的：用户改模板就是传一份新的（指纹会变），旧模板留着当历史凭证，
 * 所以这里没有 update 与 delete。
 */
@Mapper
public interface ExportTemplateMapper {

    String COLUMNS = "id, template_name, plan_id, file_token, anchor_cell, header_row,"
        + " fingerprint, created_at, created_by";

    @Insert("INSERT INTO io_export_template (template_name, plan_id, file_token, anchor_cell,"
        + " header_row, fingerprint, created_at, created_by)"
        + " VALUES (#{row.templateName}, #{row.planId}, #{row.fileToken}, #{row.anchorCell},"
        + " #{row.headerRow}, #{row.fingerprint}, #{row.createdAt}, #{row.createdBy})")
    @Options(useGeneratedKeys = true, keyProperty = "row.id", keyColumn = "id")
    int insert(@Param("row") ExportTemplateRow row);

    @Select("SELECT " + COLUMNS + " FROM io_export_template WHERE id = #{id}")
    @Results({
        @Result(column = "id", property = "id"),
        @Result(column = "template_name", property = "templateName"),
        @Result(column = "plan_id", property = "planId"),
        @Result(column = "file_token", property = "fileToken"),
        @Result(column = "anchor_cell", property = "anchorCell"),
        @Result(column = "header_row", property = "headerRow"),
        @Result(column = "fingerprint", property = "fingerprint"),
        @Result(column = "created_at", property = "createdAt"),
        @Result(column = "created_by", property = "createdBy")
    })
    ExportTemplateRow findById(@Param("id") long id);

    /**
     * 列某个计划的模板。
     *
     * <p>不用 {@code (#{planId} IS NULL AND ...)} 那种写法：MyBatis 传 null 参数时
     * 没有类型信息，PG 会报「could not determine data type of parameter」。
     */
    @Select("SELECT " + COLUMNS + " FROM io_export_template WHERE plan_id = #{planId}"
        + " ORDER BY id DESC")
    @Results({
        @Result(column = "id", property = "id"),
        @Result(column = "template_name", property = "templateName"),
        @Result(column = "plan_id", property = "planId"),
        @Result(column = "file_token", property = "fileToken"),
        @Result(column = "anchor_cell", property = "anchorCell"),
        @Result(column = "header_row", property = "headerRow"),
        @Result(column = "fingerprint", property = "fingerprint"),
        @Result(column = "created_at", property = "createdAt"),
        @Result(column = "created_by", property = "createdBy")
    })
    List<ExportTemplateRow> findByPlan(@Param("planId") long planId);

    /** 列全局模板（不属于任何计划）。 */
    @Select("SELECT " + COLUMNS + " FROM io_export_template WHERE plan_id IS NULL"
        + " ORDER BY id DESC")
    @Results({
        @Result(column = "id", property = "id"),
        @Result(column = "template_name", property = "templateName"),
        @Result(column = "plan_id", property = "planId"),
        @Result(column = "file_token", property = "fileToken"),
        @Result(column = "anchor_cell", property = "anchorCell"),
        @Result(column = "header_row", property = "headerRow"),
        @Result(column = "fingerprint", property = "fingerprint"),
        @Result(column = "created_at", property = "createdAt"),
        @Result(column = "created_by", property = "createdBy")
    })
    List<ExportTemplateRow> findGlobal();

    /** 行载体：与 {@code io_export_template} 列一一对应。 */
    class ExportTemplateRow {
        public Long id;
        public String templateName;
        public Long planId;
        public String fileToken;
        public String anchorCell;
        public Integer headerRow;
        public String fingerprint;
        public OffsetDateTime createdAt;
        public Long createdBy;

        public static ExportTemplateRow of(ExportTemplate template) {
            ExportTemplateRow row = new ExportTemplateRow();
            row.id = template.id();
            row.templateName = template.templateName();
            row.planId = template.planId();
            row.fileToken = template.fileToken();
            row.anchorCell = template.anchorCell();
            row.headerRow = template.headerRow();
            row.fingerprint = template.fingerprint();
            row.createdAt = template.created() == null || template.created().at() == null
                ? null : template.created().at().atOffset(ZoneOffset.UTC);
            row.createdBy = template.created() == null ? null : template.created().by();
            return row;
        }

        public ExportTemplate toDomain() {
            ExportTemplate.Descriptor descriptor = new ExportTemplate.Descriptor(templateName, planId,
                fileToken, anchorCell, headerRow == null ? 0 : headerRow, fingerprint);
            ExportTemplate.Created created = new ExportTemplate.Created(
                createdAt == null ? null : createdAt.toInstant(),
                createdBy == null ? 0L : createdBy);
            return ExportTemplate.restore(id, descriptor, created);
        }
    }
}
