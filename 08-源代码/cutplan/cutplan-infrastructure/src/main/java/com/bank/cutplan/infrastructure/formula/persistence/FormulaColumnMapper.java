package com.bank.cutplan.infrastructure.formula.persistence;

import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Result;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 公式列持久化（T-S5-02），复用 {@code meta_custom_field}。
 *
 * <p>保存走"按键原地更新 + 缺失键软删"而不是"全删再全插"：
 * 表上有 {@code UNIQUE (plan_id, field_key)}，软删的行仍占着键，
 * 全删再插同键会直接撞唯一约束；原地更新还能保住 {@code id}，
 * 让前端正在展示的列不会因为保存一次就换了身份。
 */
@Mapper
public interface FormulaColumnMapper {

    String COLUMNS = "id, plan_id, field_key, field_name, formula_expr, decimals, sort_no,"
        + " formula_version, summary_rule, summary_aggregation";

    /** 某计划当前生效的公式列。 */
    @Select("SELECT " + COLUMNS + " FROM meta_custom_field"
        + " WHERE plan_id = #{planId} AND field_type = 'FORMULA' AND deleted_at IS NULL"
        + " ORDER BY sort_no, id")
    @Results({
        @Result(column = "id", property = "id"),
        @Result(column = "plan_id", property = "planId"),
        @Result(column = "field_key", property = "fieldKey"),
        @Result(column = "field_name", property = "fieldName"),
        @Result(column = "formula_expr", property = "formulaExpr"),
        @Result(column = "formula_version", property = "formulaVersion"),
        @Result(column = "summary_rule", property = "summaryRule"),
        @Result(column = "summary_aggregation", property = "summaryAggregation")
    })
    List<FormulaColumnRow> findByPlan(@Param("planId") long planId);

    /**
     * 某计划的公式列，**含软删行**。
     *
     * <p>对账必须看得见软删行：表上有 {@code UNIQUE (plan_id, field_key)}，
     * 软删的行仍占着键。只看未删行的话，用户「删掉一列再加回来」会被当成新增，
     * 直接撞唯一约束报 500（L-72）。
     */
    @Select("SELECT " + COLUMNS + ", deleted_at FROM meta_custom_field"
        + " WHERE plan_id = #{planId} AND field_type = 'FORMULA'"
        + " ORDER BY sort_no, id")
    @Results({
        @Result(column = "id", property = "id"),
        @Result(column = "plan_id", property = "planId"),
        @Result(column = "field_key", property = "fieldKey"),
        @Result(column = "field_name", property = "fieldName"),
        @Result(column = "formula_expr", property = "formulaExpr"),
        @Result(column = "formula_version", property = "formulaVersion"),
        @Result(column = "summary_rule", property = "summaryRule"),
        @Result(column = "summary_aggregation", property = "summaryAggregation"),
        @Result(column = "deleted_at", property = "deletedAt")
    })
    List<FormulaColumnRow> findByPlanIncludingDeleted(@Param("planId") long planId);

    /** 新增一列（版本从 1 起）。 */
    @Insert("INSERT INTO meta_custom_field (field_key, field_name, field_type, field_scope,"
        + " plan_id, formula_expr, decimals, sort_no, formula_version,"
        + " summary_rule, summary_aggregation, created_by, updated_by)"
        + " VALUES (#{row.fieldKey}, #{row.fieldName}, 'FORMULA', 'PLAN', #{row.planId},"
        + " #{row.formulaExpr}, #{row.decimals}, #{row.sortNo}, 1,"
        + " #{row.summaryRule}, #{row.summaryAggregation}, #{operatorId}, #{operatorId})")
    int insert(@Param("row") FormulaColumnRow row, @Param("operatorId") long operatorId);

    /** 原地更新；表达式变化时版本 +1，由调用方决定是否 +1。 */
    @Update("UPDATE meta_custom_field SET field_name = #{row.fieldName},"
        + " formula_expr = #{row.formulaExpr}, decimals = #{row.decimals},"
        + " sort_no = #{row.sortNo},"
        + " summary_rule = #{row.summaryRule},"
        + " summary_aggregation = #{row.summaryAggregation},"
        + " formula_version = formula_version + #{versionDelta},"
        + " updated_at = now(), updated_by = #{operatorId}"
        + " WHERE id = #{row.id} AND deleted_at IS NULL")
    int update(@Param("row") FormulaColumnRow row, @Param("versionDelta") int versionDelta,
               @Param("operatorId") long operatorId);

    /** 软删一列（保留行，历史导出记录还能解析出列名）。 */
    @Update("UPDATE meta_custom_field SET deleted_at = now(), updated_at = now(),"
        + " updated_by = #{operatorId} WHERE id = #{id} AND deleted_at IS NULL")
    int softDelete(@Param("id") long id, @Param("operatorId") long operatorId);

    /**
     * 复活一条软删的列：清掉 {@code deleted_at} 并写入新值，版本重置为 1。
     *
     * <p>为什么重置版本：对下游缓存来说这是一条「新出现」的列，
     * 沿用旧版本号会让「表达式没变」的判断基于已废弃的历史。
     */
    @Update("UPDATE meta_custom_field SET field_name = #{row.fieldName},"
        + " formula_expr = #{row.formulaExpr}, decimals = #{row.decimals},"
        + " sort_no = #{row.sortNo}, summary_rule = #{row.summaryRule},"
        + " summary_aggregation = #{row.summaryAggregation}, formula_version = 1,"
        + " deleted_at = NULL, updated_at = now(), updated_by = #{operatorId}"
        + " WHERE id = #{row.id}")
    int revive(@Param("row") FormulaColumnRow row, @Param("operatorId") long operatorId);

    /** 公式列持久化行。 */
    class FormulaColumnRow {
        private Long id;
        private Long planId;
        private String fieldKey;
        private String fieldName;
        private String formulaExpr;
        private Integer decimals;
        private Integer sortNo;
        private Integer formulaVersion;
        private String summaryRule;
        private String summaryAggregation;
        private java.sql.Timestamp deletedAt;

        public String getSummaryRule() {
            return summaryRule;
        }

        public void setSummaryRule(String summaryRule) {
            this.summaryRule = summaryRule;
        }

        public String getSummaryAggregation() {
            return summaryAggregation;
        }

        public void setSummaryAggregation(String summaryAggregation) {
            this.summaryAggregation = summaryAggregation;
        }

        public java.sql.Timestamp getDeletedAt() {
            return deletedAt;
        }

        public void setDeletedAt(java.sql.Timestamp deletedAt) {
            this.deletedAt = deletedAt;
        }

        public Long getId() {
            return id;
        }

        public void setId(Long id) {
            this.id = id;
        }

        public Long getPlanId() {
            return planId;
        }

        public void setPlanId(Long planId) {
            this.planId = planId;
        }

        public String getFieldKey() {
            return fieldKey;
        }

        public void setFieldKey(String fieldKey) {
            this.fieldKey = fieldKey;
        }

        public String getFieldName() {
            return fieldName;
        }

        public void setFieldName(String fieldName) {
            this.fieldName = fieldName;
        }

        public String getFormulaExpr() {
            return formulaExpr;
        }

        public void setFormulaExpr(String formulaExpr) {
            this.formulaExpr = formulaExpr;
        }

        public Integer getDecimals() {
            return decimals;
        }

        public void setDecimals(Integer decimals) {
            this.decimals = decimals;
        }

        public Integer getSortNo() {
            return sortNo;
        }

        public void setSortNo(Integer sortNo) {
            this.sortNo = sortNo;
        }

        public Integer getFormulaVersion() {
            return formulaVersion;
        }

        public void setFormulaVersion(Integer formulaVersion) {
            this.formulaVersion = formulaVersion;
        }
    }
}