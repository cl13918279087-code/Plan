package com.bank.cutplan.infrastructure.task.persistence;

import com.bank.cutplan.task.domain.model.ConstraintType;
import com.bank.cutplan.task.domain.model.DurationUnit;
import com.bank.cutplan.task.domain.model.TaskSnapshot;
import com.bank.cutplan.task.domain.model.TaskStatus;
import com.bank.cutplan.task.domain.model.WbsCode;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/**
 * task 表的 MyBatis 映射接口。
 *
 * <p>行对象用扁平的 {@link TaskRow} 承接,再在仓储里转成 {@link TaskSnapshot}:
 * 领域模型不暴露构造细节,转换只发生在这一层。
 */
public interface TaskMapper {

    String COLUMNS = "id, task_id, plan_id, parent_id, wbs_code, sort_no, level, is_summary,"
        + " name, stage_id, system_id, plan_start, plan_finish, duration_minutes, duration_unit,"
        + " calendar_id, is_milestone, time_locked, constraint_type, constraint_date, status,"
        + " progress, owner_id, executor_ids, version, deleted_at";

    /** 查一行(不含已软删)。 */
    TaskRow findById(@Param("id") Long id);

    TaskRow findByTaskId(@Param("taskId") String taskId);

    int countByTaskId(@Param("taskId") String taskId);

    List<TaskRow> findByParent(@Param("planId") Long planId, @Param("parentId") Long parentId);

    List<TaskRow> findByPlan(@Param("planId") Long planId);

    /** 甘特视窗取数（A-14）：视窗时间范围 + 分页。 */
    List<TaskRow> findByPlanWindow(@Param("planId") Long planId,
                                   @Param("windowStart") java.time.Instant windowStart,
                                   @Param("windowEnd") java.time.Instant windowEnd,
                                   @Param("limit") int limit,
                                   @Param("offset") int offset);

    /** 甘特视窗内的任务总数。 */
    int countByPlanWindow(@Param("planId") Long planId,
                          @Param("windowStart") java.time.Instant windowStart,
                          @Param("windowEnd") java.time.Instant windowEnd);

    /** 按主键批量取（重算应用前做版本校验）。 */
    List<TaskRow> findByIds(@Param("ids") java.util.Collection<Long> ids);

    /**
     * 重算结果批量写回（T-S2-10）：UNNEST 一次提交，只写时间与工期。
     *
     * @return 实际更新行数；少于入参条数表示有行版本漂移
     */
    int updateScheduleBatch(@Param("ids") Long[] ids,
                             @Param("starts") java.time.OffsetDateTime[] starts,
                             @Param("finishes") java.time.OffsetDateTime[] finishes,
                             @Param("durations") Integer[] durations,
                             @Param("versions") Integer[] versions,
                             @Param("operatorId") Long operatorId);

    /**
     * 批量清空计划时间（撤销首次排程，L-81）：同样带乐观锁版本条件。
     *
     * <p>单独一条语句而不是在 {@code updateScheduleBatch} 里加布尔分支：
     * 后者要给 UNNEST 多传一个 boolean[]，而 PgArrayTypeHandler 只处理
     * bigint/timestamptz/integer，加类型等于为了一个分支改公共类型处理器。
     *
     * @return 实际更新行数；少于入参条数表示有行版本漂移
     */
    int clearScheduleBatch(@Param("ids") Long[] ids,
                           @Param("versions") Integer[] versions,
                           @Param("operatorId") Long operatorId);

    /**
     * 批量写回关键路径派生字段（S-03）：UNNEST 一次提交，整行覆盖 is_critical / total_float_minutes。
     *
     * <p>不带版本条件、不递增 version：派生字段不是用户意图（同 updateWbs 口径）。
     * 调用方先把全计划的派生值算齐再整体传入，避免只写 true 的行、残留上一轮的假关键标记。
     */
    int updateDerivedBatch(@Param("ids") Long[] ids,
                           @Param("criticals") Boolean[] criticals,
                           @Param("floats") Integer[] floats,
                           @Param("operatorId") Long operatorId);

    /** 按主键批量读关键路径派生字段（S-05，需求 4.13.3）。 */
    List<DerivedRow> findDerivedByPks(@Param("ids") Long[] ids);

    /**
     * 归一后的来源落库（S-13e2b2）：只写 time_source/time_source_by/time_source_at 与
     * constraint_type/constraint_date，不带版本条件、不递增 version。
     */
    int normalizeTimeSource(@Param("ids") Long[] ids, @Param("operatorId") Long operatorId);

    /**
     * 列表页取数（S-06，需求 4.17.1~4.17.3）：动态筛选 + 白名单排序 + 分页。
     *
     * <p>orderBy 是拼好的 ORDER BY 文本（只能由 {@code TaskQueryCriteria.orderBy()} 产生，
     * 内容仅为枚举列名与 ASC/DESC/NULLS LAST），因此用 ${} 而不是 #{}；
     * limit=0 表示不分页。
     *
     * @param planId  计划主键
     * @param f       筛选条件（空条件时退化为整计划查询）
     * @param orderBy ORDER BY 文本（白名单产物）
     * @param limit   每页条数；0=不分页
     * @param offset  偏移量
     * @param keyword 关键词（null=不按关键词筛）
     * @param cf      自定义字段筛选（S-36a；null=不筛）
     */
    List<TaskRow> findPage(@Param("planId") Long planId,
                           @Param("f") com.bank.cutplan.task.domain.query.TaskQueryCriteria.Filters f,
                           @Param("orderBy") String orderBy,
                           @Param("limit") int limit,
                           @Param("offset") int offset,
                           @Param("keyword") String keyword,
                           @Param("cf") com.bank.cutplan.task.domain.query.TaskQueryCriteria.CustomFieldFilter cf);

    /** 满足同一筛选条件的任务总数（与分页无关）。 */
    int countPage(@Param("planId") Long planId,
                  @Param("f") com.bank.cutplan.task.domain.query.TaskQueryCriteria.Filters f,
                  @Param("keyword") String keyword,
                  @Param("cf") com.bank.cutplan.task.domain.query.TaskQueryCriteria.CustomFieldFilter cf);

    /**
     * 分组小计（S-06d）：一次分组聚合拿回条数/工期和/进度加权分子。
     *
     * @param groupColumn 分组列名：只允许白名单枚举产出（stage_id/owner_id/status）
     */
    List<GroupRow> groupPage(@Param("planId") Long planId,
                             @Param("f") com.bank.cutplan.task.domain.query.TaskQueryCriteria.Filters f,
                             @Param("groupColumn") String groupColumn,
                             @Param("keyword") String keyword,
                             @Param("cf") com.bank.cutplan.task.domain.query.TaskQueryCriteria.CustomFieldFilter cf);

    /**
     * 按自定义字段列分组小计（S-40）：分组键取自 {@code task_custom_value.values ->> fieldKey}。
     *
     * <p>列键只作绑定参数，不进 SQL 文本。未填（无有值或空串）的任务归入 {@code group_key=null} 桶。
     *
     * @param planId   计划主键
     * @param f        筛选条件
     * @param fieldKey 自定义字段列键
     * @param keyword  关键词
     * @param cf       自定义字段筛选
     * @return 分组聚合行
     */
    List<GroupRow> groupCustomPage(@Param("planId") Long planId,
                                   @Param("f") com.bank.cutplan.task.domain.query.TaskQueryCriteria.Filters f,
                                   @Param("fieldKey") String fieldKey,
                                   @Param("keyword") String keyword,
                                   @Param("cf") com.bank.cutplan.task.domain.query.TaskQueryCriteria.CustomFieldFilter cf);

    List<TaskRow> findSubtree(@Param("planId") Long planId, @Param("prefix") String prefix);

    String findWbsCode(@Param("id") Long id);

    int countChildren(@Param("planId") Long planId, @Param("parentId") Long parentId);

    /** 新增,回填自增主键。 */
    int insert(TaskRow row);

    /** 全字段更新,带 version 条件;返回 0 表示版本冲突。 */
    int updateWithVersion(TaskRow row);

    /** WBS 专用批量更新:只改 wbs_code / sort_no / level,不动 version。 */
    int updateWbs(@Param("id") Long id,
                  @Param("wbsCode") String wbsCode,
                  @Param("sortNo") int sortNo,
                  @Param("level") int level);

    /** 子树前缀重写:把 oldPrefix 开头的 wbs 换成 newPrefix。 */
    int rewriteSubtreePrefix(@Param("planId") Long planId,
                             @Param("oldPrefix") String oldPrefix,
                             @Param("newPrefix") String newPrefix,
                             @Param("excludePk") Long excludePk);

    int markSummary(@Param("id") Long id, @Param("summary") boolean summary);

    /** 软删子树。已删的不重复计时,返回受影响行数。 */
    int markDeletedSubtree(@Param("planId") Long planId, @Param("prefix") String prefix);

    /** 哪些父节点还有子任务（树懒加载算 hasChildren）。按 plan 一次扫出。 */
    List<Long> findParentIdsWithChildren(@Param("planId") Long planId);
    /** 一行 task 的扁平载体。字段用可空包装类型,便于识别库里缺值。 */
    class TaskRow {
        public Long id;
        public String taskId;
        public Long planId;
        public Long parentId;
        public String wbsCode;
        public Integer sortNo;
        public Integer level;
        public Boolean summary;
        public String name;
        public Long stageId;
        public Long systemId;
        public Timestamp planStart;
        public Timestamp planFinish;
        public Integer durationMinutes;
        public String durationUnit;
        public Long calendarId;
        public Boolean milestone;
        public Boolean timeLocked;
        public String constraintType;
        public Timestamp constraintDate;
        public String timeSource;
        public Long timeSourceBy;
        public Timestamp timeSourceAt;
        public String status;
        public Integer progress;
        public Long ownerId;
        public List<Long> executorIds;
        public Integer version;
        public Timestamp deletedAt;
        public Timestamp deadline;
        public Timestamp actualStart;
        public Timestamp actualFinish;
        public Boolean active;

        public List<Long> executorIdList() {
            if (executorIds == null) {
                return new ArrayList<>();
            }
            return new ArrayList<>(executorIds);
        }

        public TaskSnapshot toSnapshot() {
            return new TaskSnapshot(
                id,
                com.bank.cutplan.task.domain.model.TaskId.of(taskId),
                planId,
                parentId,
                WbsCode.of(wbsCode),
                sortNo == null ? 1 : sortNo,
                Boolean.TRUE.equals(summary),
                name,
                stageId,
                systemId,
                planStart == null || planFinish == null ? null
                    : com.bank.cutplan.task.domain.model.TimeRange.of(
                        toInstant(planStart), toInstant(planFinish)),
                com.bank.cutplan.task.domain.model.Duration.ofMinutes(
                    durationMinutes == null ? 0 : durationMinutes),
                durationUnit == null ? null : DurationUnit.valueOf(durationUnit),
                calendarId,
                Boolean.TRUE.equals(milestone),
                Boolean.TRUE.equals(timeLocked),
                ConstraintType.valueOf(constraintType),
                toInstant(constraintDate),
                timeSource == null
                    ? com.bank.cutplan.task.domain.model.TimeSource.SCHEDULED
                    : com.bank.cutplan.task.domain.model.TimeSource.valueOf(timeSource),
                timeSourceBy,
                toInstant(timeSourceAt),
                TaskStatus.valueOf(status),
                progress == null ? 0 : progress,
                ownerId,
                executorIdList(),
                version == null ? 0 : version,
                toInstant(deletedAt),
                toInstant(deadline),
                toInstant(actualStart),
                toInstant(actualFinish),
                !Boolean.FALSE.equals(active)
            );
        }

        private static Instant toInstant(Timestamp ts) {
            return ts == null ? null : ts.toInstant();
        }
    }

    /**
     * 派生字段读数行（S-05）：只接 id / is_critical / total_float_minutes。
     *
     * <p>不往 {@link TaskRow} 里加字段：那个行对象要转成领域快照，
     * 而派生字段刻意不进领域模型（见 TaskRepository 的派生写接口注释）。
     */
    class DerivedRow {
        public Long id;
        public Boolean critical;
        public Integer totalFloatMinutes;
    }

    /**
     * 分组小计聚合行（S-06d）。
     *
     * <p>{@code groupKey} 为字符串承接：三个阶段主键、负责人都能被 PG 隐式转文本；
     * 未填（stage_id/owner_id 为 null）时分组桶的键就是 null，不会被合并到别组——
     * 这正是「未分组」桶，页面上必须显示出来，否则小计条数加起来少于总数。
     */
    class GroupRow {
        public String groupKey;
        public Integer cnt;
        public Long durationSum;
        public Long weightedSum;
    }
}
