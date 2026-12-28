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
 * {@code plan_view} 表映射（S-30c）。
 *
 * <p>真库才验得出的两处：
 * <ul>
 *   <li>{@code criteria} 是 jsonb：写入必须显式 {@code CAST(... AS jsonb)}，读取用
 *       {@code criteria::text}（与 plan_template.structure 同口径）</li>
 *   <li>update/delete 的 WHERE 都带 {@code owner_id}：不属于本人时影响 0 行，
 *       不靠上层先查再判（先查后判在并发下仍可越权，且会漏一处）</li>
 * </ul>
 */
@Mapper
public interface PlanViewMapper {

    String COLUMNS = "id AS id, plan_id AS planId, owner_id AS ownerId,"
        + " view_name AS viewName, criteria::text AS criteria";

    @Select("SELECT " + COLUMNS + " FROM plan_view WHERE plan_id = #{planId}"
        + " AND owner_id = #{ownerId} AND deleted_at IS NULL ORDER BY view_name")
    @Results(id = "planViewRow", value = {
        @Result(column = "id", property = "id"),
        @Result(column = "planId", property = "planId"),
        @Result(column = "ownerId", property = "ownerId"),
        @Result(column = "viewName", property = "viewName"),
        @Result(column = "criteria", property = "criteria")
    })
    List<PlanViewRow> listByOwner(@Param("planId") long planId, @Param("ownerId") long ownerId);

    @Select("SELECT " + COLUMNS + " FROM plan_view WHERE plan_id = #{planId}"
        + " AND owner_id = #{ownerId} AND view_name = #{viewName} AND deleted_at IS NULL")
    @ResultMap("com.bank.cutplan.infrastructure.plan.persistence.PlanViewMapper.planViewRow")
    PlanViewRow findByOwnerAndName(@Param("planId") long planId, @Param("ownerId") long ownerId,
                                   @Param("viewName") String viewName);

    @Insert("INSERT INTO plan_view (plan_id, owner_id, view_name, criteria,"
        + " created_by, updated_by) VALUES (#{row.planId}, #{row.ownerId}, #{row.viewName},"
        + " CAST(#{row.criteria} AS jsonb), #{operatorId}, #{operatorId})")
    @Options(useGeneratedKeys = true, keyProperty = "row.id", keyColumn = "id")
    int insert(@Param("row") PlanViewRow row, @Param("operatorId") long operatorId);

    @Update("UPDATE plan_view SET criteria = CAST(#{criteria} AS jsonb),"
        + " updated_by = #{operatorId}, updated_at = now()"
        + " WHERE id = #{id} AND owner_id = #{ownerId} AND deleted_at IS NULL")
    int updateCriteria(@Param("id") long id, @Param("ownerId") long ownerId,
                       @Param("criteria") String criteria, @Param("operatorId") long operatorId);

    @Update("UPDATE plan_view SET deleted_at = now(), updated_by = #{operatorId},"
        + " updated_at = now() WHERE id = #{id} AND owner_id = #{ownerId} AND deleted_at IS NULL")
    int softDelete(@Param("id") long id, @Param("ownerId") long ownerId,
                   @Param("operatorId") long operatorId);

    /** 行载体：与 {@code plan_view} 列对应，{@code criteria} 为 JSON 文本。 */
    class PlanViewRow {
        public Long id;
        public Long planId;
        public Long ownerId;
        public String viewName;
        public String criteria;
    }
}