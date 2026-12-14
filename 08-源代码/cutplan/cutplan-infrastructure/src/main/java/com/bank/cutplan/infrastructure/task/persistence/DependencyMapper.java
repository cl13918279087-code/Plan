package com.bank.cutplan.infrastructure.task.persistence;

import java.util.Collection;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 依赖表读写（T-S2-01）。
 *
 * <p>SQL 直接写在注解里：这几条都是固定形态，没有动态条件，
 * 拆到 XML 只会让「这条 SQL 长什么样」需要多跳一次文件。
 * {@code deleteByTaskIds} 因为是 IN 列表必须用 {@code <script>}。
 */
@Mapper
public interface DependencyMapper {

    @Select("SELECT id, plan_id AS planId, predecessor_id AS predecessorId,"
        + " successor_id AS successorId, dep_type AS depType, lag_minutes AS lagMinutes"
        + " FROM dependency WHERE plan_id = #{planId}")
    List<DependencyRow> findByPlan(@Param("planId") Long planId);

    @Select("SELECT id, plan_id AS planId, predecessor_id AS predecessorId,"
        + " successor_id AS successorId, dep_type AS depType, lag_minutes AS lagMinutes"
        + " FROM dependency WHERE plan_id = #{planId} AND successor_id = #{taskPk}")
    List<DependencyRow> findBySuccessor(@Param("planId") Long planId,
                                        @Param("taskPk") Long taskPk);

    @Select("SELECT id, plan_id AS planId, predecessor_id AS predecessorId,"
        + " successor_id AS successorId, dep_type AS depType, lag_minutes AS lagMinutes"
        + " FROM dependency WHERE plan_id = #{planId} AND predecessor_id = #{taskPk}")
    List<DependencyRow> findByPredecessor(@Param("planId") Long planId,
                                          @Param("taskPk") Long taskPk);

    @Select("SELECT count(1) FROM dependency WHERE plan_id = #{planId}"
        + " AND predecessor_id = #{predecessorId} AND successor_id = #{successorId}")
    int countByEnds(@Param("planId") Long planId,
                    @Param("predecessorId") Long predecessorId,
                    @Param("successorId") Long successorId);

    @Insert("INSERT INTO dependency (plan_id, predecessor_id, successor_id, dep_type,"
        + " lag_minutes, created_by) VALUES (#{planId}, #{predecessorId}, #{successorId},"
        + " #{depType}, #{lagMinutes}, #{createdBy})")
    int insert(DependencyRow row);

    @Delete("DELETE FROM dependency WHERE plan_id = #{planId}"
        + " AND predecessor_id = #{predecessorId} AND successor_id = #{successorId}")
    int deleteByEnds(@Param("planId") Long planId,
                     @Param("predecessorId") Long predecessorId,
                     @Param("successorId") Long successorId);

    @Delete("<script>DELETE FROM dependency WHERE plan_id = #{planId} AND"
        + " (predecessor_id IN <foreach item='pk' collection='taskPks' open='('"
        + " separator=',' close=')'>#{pk}</foreach>"
        + " OR successor_id IN <foreach item='pk' collection='taskPks' open='('"
        + " separator=',' close=')'>#{pk}</foreach>)</script>")
    int deleteByTaskIds(@Param("planId") Long planId,
                        @Param("taskPks") Collection<Long> taskPks);

    /** 扁平行载体。 */
    class DependencyRow {
        public Long id;
        public Long planId;
        public Long predecessorId;
        public Long successorId;
        public String depType;
        public Integer lagMinutes;
        public Long createdBy;

        public com.bank.cutplan.task.domain.model.Dependency toDomain() {
            return com.bank.cutplan.task.domain.model.Dependency.restore(
                id, planId, predecessorId, successorId, depType,
                lagMinutes == null ? 0 : lagMinutes);
        }
    }
}
