package com.bank.cutplan.infrastructure.schedule.persistence;

import java.time.Instant;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 变更集与变更项读写（T-S2-08）。
 *
 * <p>主表插入后用 {@code useGeneratedKeys} 回填 id，明细再带着该 id 批量插入：
 * 明细的 {@code change_set_id} 是外键，没有主键就没法写。
 */
@Mapper
public interface ChangeSetMapper {

    @Insert("INSERT INTO sch_change_set (plan_id, cause, summary, item_count, reversed_from,"
        + " operator_id) VALUES (#{planId}, #{cause}, #{summary}, #{itemCount},"
        + " #{reversedFrom}, #{operatorId})")
    @Options(useGeneratedKeys = true, keyProperty = "id", keyColumn = "id")
    int insertSet(ChangeSetRow row);

    @Insert("<script>INSERT INTO sch_change_item (change_set_id, task_pk, field, before_value,"
        + " after_value, after_version) VALUES"
        + " <foreach item='it' collection='items' separator=','>"
        + " (#{it.changeSetId}, #{it.taskPk}, #{it.field}, #{it.beforeValue},"
        + " #{it.afterValue}, #{it.afterVersion})</foreach></script>")
    int insertItems(@Param("items") List<ChangeItemRow> items);

    @Select("SELECT id, plan_id AS planId, cause, summary, item_count AS itemCount,"
        + " reversed_from AS reversedFrom, undone_by AS undoneBy, operator_id AS operatorId,"
        + " created_at AS createdAt FROM sch_change_set WHERE id = #{id}")
    ChangeSetRow findSetById(@Param("id") Long id);

    @Select("SELECT id, change_set_id AS changeSetId, task_pk AS taskPk, field,"
        + " before_value AS beforeValue, after_value AS afterValue,"
        + " after_version AS afterVersion FROM sch_change_item"
        + " WHERE change_set_id = #{changeSetId} ORDER BY id")
    List<ChangeItemRow> findItems(@Param("changeSetId") Long changeSetId);

    @Select("SELECT id, plan_id AS planId, cause, summary, item_count AS itemCount,"
        + " reversed_from AS reversedFrom, undone_by AS undoneBy, operator_id AS operatorId,"
        + " created_at AS createdAt FROM sch_change_set WHERE plan_id = #{planId}"
        + " ORDER BY created_at DESC, id DESC LIMIT #{limit}")
    List<ChangeSetRow> findRecent(@Param("planId") Long planId, @Param("limit") int limit);

    /**
     * 撤销栈栈顶：跳过已撤销的与撤销自身。
     *
     * <p>{@code cause <> 'UNDO'} 是关键：撤销动作本身也记变更集，
     * 若把它算进栈，连续撤销会把「撤销」再撤销一次，时间会来回弹。
     */
    @Select("SELECT id, plan_id AS planId, cause, summary, item_count AS itemCount,"
        + " reversed_from AS reversedFrom, undone_by AS undoneBy, operator_id AS operatorId,"
        + " created_at AS createdAt FROM sch_change_set WHERE plan_id = #{planId}"
        + " AND undone_by IS NULL AND cause <> 'UNDO'"
        + " ORDER BY created_at DESC, id DESC LIMIT 1")
    ChangeSetRow findUndoableTop(@Param("planId") Long planId);

    /**
     * 最近 N 个原始变更集（{@code cause <> 'UNDO'}），按创建时间升序。
     *
     * <p>先倒序取 N 个再反转：撤销栈的深度判定需要「最早的排在前面」，
     * 而索引 {@code idx_change_plan_time} 是倒序的。
     */
    @Select("SELECT id, plan_id AS planId, cause, summary, item_count AS itemCount,"
        + " reversed_from AS reversedFrom, undone_by AS undoneBy, operator_id AS operatorId,"
        + " created_at AS createdAt FROM sch_change_set WHERE plan_id = #{planId}"
        + " AND cause <> 'UNDO' ORDER BY created_at DESC, id DESC LIMIT #{limit}")
    List<ChangeSetRow> findRecentOriginals(@Param("planId") Long planId, @Param("limit") int limit);

    /**
     * 某变更集之后还有多少次变更。
     *
     * <p>排除 {@code cause = 'UNDO'}：撤销记录不是「他人修订」，
     * 把它算进去会让提示里的数字每次回退都自己涨一。
     */
    @Select("SELECT count(1) FROM sch_change_set WHERE plan_id = #{planId} AND id > #{id}"
        + " AND cause <> 'UNDO'")
    int countAfter(@Param("planId") Long planId, @Param("id") Long id);

    /**
     * 标记撤销。
     *
     * <p>{@code AND undone_by IS NULL} 是必需的：不加条件时，第二次撤销只会把
     * 已撤销行的 {@code undone_by} 改成新的值，唯一约束也不会报（值仍各不相同），
     * 结果就是一个变更被两次撤销却无人察觉。
     */
    @Update("UPDATE sch_change_set SET undone_by = #{undoChangeSetId}"
        + " WHERE id = #{id} AND undone_by IS NULL")
    int markUndone(@Param("id") Long id, @Param("undoChangeSetId") Long undoChangeSetId);

    /** 主表扁平行。 */
    class ChangeSetRow {
        public Long id;
        public Long planId;
        public String cause;
        public String summary;
        public Integer itemCount;
        public Long reversedFrom;
        public Long undoneBy;
        public Long operatorId;
        public Instant createdAt;
    }

    /** 明细扁平行。 */
    class ChangeItemRow {
        public Long changeSetId;
        public Long taskPk;
        public String field;
        public String beforeValue;
        public String afterValue;
        public Integer afterVersion;
    }
}
