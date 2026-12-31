package com.bank.cutplan.infrastructure.plan.persistence;

import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Result;
import org.apache.ibatis.annotations.ResultMap;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * {@code plan_template} 表映射（需求 4.22，S-20a）。
 *
 * <p>只有真库才验得出的两处写法：
 * <ul>
 *   <li>{@code structure} 是 jsonb：写入必须显式 {@code CAST(... AS jsonb)}，读取用
 *       {@code structure::text}（PG 不会把 varchar 隐式转 jsonb，同 {@code sch_baseline.snapshot}）</li>
 *   <li>{@code nextVersion} 取 {@code max(version)} <b>不过滤 deleted_at</b>：
 *       {@code uk_plan_template_key_version} 覆盖软删行，过滤掉已删版本会让下一版
 *       撞唯一约束（真库会抛 23505，单测看不出来）</li>
 * </ul>
 */
@Mapper
public interface PlanTemplateMapper {

    String COLUMNS = "id AS id, template_key AS templateKey, template_name AS templateName,"
        + " version AS version, structure::text AS structure, remark AS remark";

    @Select("SELECT " + COLUMNS + " FROM plan_template WHERE id = #{id} AND deleted_at IS NULL")
    @Results(id = "planTemplateRow", value = {
        @Result(column = "id", property = "id"),
        @Result(column = "templateKey", property = "templateKey"),
        @Result(column = "templateName", property = "templateName"),
        @Result(column = "version", property = "version"),
        @Result(column = "structure", property = "structure"),
        @Result(column = "remark", property = "remark")
    })
    PlanTemplateRow findById(@Param("id") long id);

    @Select("SELECT " + COLUMNS + " FROM plan_template WHERE template_key = #{templateKey}"
        + " AND version = #{version} AND deleted_at IS NULL")
    @ResultMap("com.bank.cutplan.infrastructure.plan.persistence.PlanTemplateMapper.planTemplateRow")
    PlanTemplateRow findByKeyAndVersion(@Param("templateKey") String templateKey,
                                        @Param("version") int version);

    @Select("SELECT " + COLUMNS + " FROM plan_template WHERE template_key = #{templateKey}"
        + " AND deleted_at IS NULL ORDER BY version DESC LIMIT 1")
    @ResultMap("com.bank.cutplan.infrastructure.plan.persistence.PlanTemplateMapper.planTemplateRow")
    PlanTemplateRow findLatest(@Param("templateKey") String templateKey);

    /** 每个 template_key 的最新未删版本（DISTINCT ON）；排序键固定在 key 上，分页口径稳定。 */
    @Select("SELECT DISTINCT ON (template_key) " + COLUMNS + " FROM plan_template"
        + " WHERE deleted_at IS NULL ORDER BY template_key, version DESC")
    @ResultMap("com.bank.cutplan.infrastructure.plan.persistence.PlanTemplateMapper.planTemplateRow")
    List<PlanTemplateRow> listLatest();

    /** 同一 key 的全部未删版本，新→旧（S-79 版本列表）。 */
    @Select("SELECT " + COLUMNS + " FROM plan_template WHERE template_key = #{templateKey}"
        + " AND deleted_at IS NULL ORDER BY version DESC")
    @ResultMap("com.bank.cutplan.infrastructure.plan.persistence.PlanTemplateMapper.planTemplateRow")
    List<PlanTemplateRow> listByKey(@Param("templateKey") String templateKey);

    /** 含软删行的最大版本（版本号不复用）；无行时返回 0，由仓储 +1。 */
    @Select("SELECT COALESCE(max(version), 0) FROM plan_template WHERE template_key = #{templateKey}")
    int maxVersion(@Param("templateKey") String templateKey);

    @Insert("INSERT INTO plan_template (template_key, template_name, version, structure, remark,"
        + " created_by, updated_by) VALUES (#{row.templateKey}, #{row.templateName},"
        + " #{row.version}, CAST(#{row.structure} AS jsonb), #{row.remark,jdbcType=VARCHAR},"
        + " #{operatorId}, #{operatorId})")
    @Options(useGeneratedKeys = true, keyProperty = "row.id", keyColumn = "id")
    int insert(@Param("row") PlanTemplateRow row, @Param("operatorId") long operatorId);

    /** 软删：只改 deleted_at 与更新人/时间，历史版本内容仍可追溯。 */
    @Update("UPDATE plan_template SET deleted_at = now(), updated_by = #{operatorId},"
        + " updated_at = now() WHERE id = #{id} AND deleted_at IS NULL")
    int softDelete(@Param("id") long id, @Param("operatorId") long operatorId);

    /** 行载体：与 {@code plan_template} 列对应，{@code structure} 为 JSON 文本。 */
    class PlanTemplateRow {
        public Long id;
        public String templateKey;
        public String templateName;
        public Integer version;
        public String structure;
        public String remark;
    }
}
