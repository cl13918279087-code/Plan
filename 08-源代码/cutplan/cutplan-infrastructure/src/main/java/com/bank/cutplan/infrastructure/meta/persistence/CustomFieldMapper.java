package com.bank.cutplan.infrastructure.meta.persistence;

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
 * {@code meta_custom_field} 表映射（需求 4.19，S-18b）。
 *
 * <p>三处只有真库才验得出的写法：
 * <ul>
 *   <li>{@code validation} 是 jsonb：写入必须显式 {@code CAST(... AS jsonb)}，读取用
 *       {@code validation::text}。PG 不会把 varchar 隐式转 jsonb（同 {@code sch_baseline.snapshot}）</li>
 *   <li>只勾手工四类（TEXT/NUMBER/DATE/ENUM）：FORMULA 归公式列模型，SELECT/DURATION 是存量类型。
 *       不过滤的话 {@code CustomFieldType.fromDb} 会因脏类型整条列表抛 E30505</li>
 *   <li>所有读都带 {@code deleted_at IS NULL}：软删行对外不可见（历史任务值仍能按 fieldKey 追溯）</li>
 * </ul>
 */
@Mapper
public interface CustomFieldMapper {

    /** 手工录入的字段类型白名单（不含 FORMULA/SELECT/DURATION）。 */
    String MANUAL_TYPES = "'TEXT', 'NUMBER', 'DATE', 'ENUM'";

    String COLUMNS = "id AS id, plan_id AS planId, field_key AS fieldKey,"
        + " field_name AS fieldName, field_type AS fieldType,"
        + " is_required AS isRequired, validation::text AS validation, sort_no AS sortNo";

    String ALIVE_MANUAL = " deleted_at IS NULL AND plan_id IS NOT NULL"
        + " AND field_type IN (" + MANUAL_TYPES + ")";

    /** 按主键取未删手工字段。 */
    @Select("SELECT " + COLUMNS + " FROM meta_custom_field WHERE id = #{id} AND" + ALIVE_MANUAL)
    @Results(id = "customFieldRow", value = {
        @Result(column = "id", property = "id"),
        @Result(column = "planId", property = "planId"),
        @Result(column = "fieldKey", property = "fieldKey"),
        @Result(column = "fieldName", property = "fieldName"),
        @Result(column = "fieldType", property = "fieldType"),
        @Result(column = "isRequired", property = "isRequired"),
        @Result(column = "validation", property = "validation"),
        @Result(column = "sortNo", property = "sortNo")
    })
    CustomFieldRow findById(@Param("id") long id);

    /** 按「计划 + 列键」取未删手工字段。 */
    @Select("SELECT " + COLUMNS + " FROM meta_custom_field WHERE plan_id = #{planId}"
        + " AND field_key = #{fieldKey} AND" + ALIVE_MANUAL)
    @ResultMap("com.bank.cutplan.infrastructure.meta.persistence.CustomFieldMapper.customFieldRow")
    CustomFieldRow findByPlanAndKey(@Param("planId") long planId,
                                    @Param("fieldKey") String fieldKey);

    /** 某计划的全部未删手工字段，按展示顺序。 */
    @Select("SELECT " + COLUMNS + " FROM meta_custom_field WHERE plan_id = #{planId} AND"
        + ALIVE_MANUAL + " ORDER BY sort_no, id")
    @ResultMap("com.bank.cutplan.infrastructure.meta.persistence.CustomFieldMapper.customFieldRow")
    java.util.List<CustomFieldRow> listByPlan(@Param("planId") long planId);

    /**
     * 插入一行。{@code field_scope} 恒为 {@code PLAN}（本片只落计划级定义，
     * 约束 ck_field_plan 也要求 PLAN 必须有 plan_id）。
     */
    @Insert("INSERT INTO meta_custom_field (field_key, field_name, field_type, field_scope,"
        + " plan_id, is_required, validation, sort_no, created_by, updated_by)"
        + " VALUES (#{row.fieldKey}, #{row.fieldName}, #{row.fieldType}, 'PLAN',"
        + " #{row.planId}, #{row.isRequired}, CAST(#{row.validation} AS jsonb), #{row.sortNo},"
        + " #{operatorId}, #{operatorId})")
    @Options(useGeneratedKeys = true, keyProperty = "row.id", keyColumn = "id")
    int insert(@Param("row") CustomFieldRow row, @Param("operatorId") long operatorId);

    /** 软删：只改 deleted_at 与更新人/时间，历史行仍在。 */
    @Update("UPDATE meta_custom_field SET deleted_at = now(), updated_by = #{operatorId},"
        + " updated_at = now() WHERE id = #{id} AND deleted_at IS NULL")
    int softDelete(@Param("id") long id, @Param("operatorId") long operatorId);

    /** 行载体：与 {@code meta_custom_field} 手工字段相关列对应，{@code validation} 为 JSON 文本。 */
    class CustomFieldRow {
        public Long id;
        public Long planId;
        public String fieldKey;
        public String fieldName;
        public String fieldType;
        public Boolean isRequired;
        public String validation;
        public Integer sortNo;
    }
}