package com.bank.cutplan.infrastructure.task.persistence;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.Duration;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.repository.ScheduleUpdate;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import com.bank.cutplan.task.domain.repository.WbsUpdate;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 任务仓储的 MyBatis 实现（T-S1-08）。
 *
 * <p>三条硬约束：
 * <ol>
 *   <li>字段编辑一律走 {@code version} 条件更新，冲突抛 E30220，**不允许降级为覆盖写**</li>
 *   <li>{@code updateWbsBatch} 是刻意的例外：只改 wbs/sort/level，不递增 version，
 *       因为重排是结构维护，不是用户意图，递增会让前端假冲突爆发</li>
 *   <li>子树重写用一条 SQL 完成，不做 N 次查询后逐条更新</li>
 * </ol>
 */
public class MyBatisTaskRepository implements TaskRepository {

    /** 批量写分片上限：单片太大既拖长事务，也会撞上驱动的参数上限。 */
    private static final int CHUNK = 500;

    /**
     * 重算批量写的分片上限：设计 §8.6「大批重算落库 1000 行/批，单事务」。
     *
     * <p>比 {@link #CHUNK} 大是因为这里每行只占 5 个数组元素（而不是 5 个独立参数），
     * 驱动的参数压力小得多；行数取 1000 是为了单条语句的解析开销可控。
     */
    private static final int SCHEDULE_CHUNK = 1000;

    private final TaskMapper mapper;

    public MyBatisTaskRepository(TaskMapper mapper) {
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @Override
    public Optional<Task> findById(Long taskPk) {
        if (taskPk == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(mapper.findById(taskPk)).map(r -> Task.restore(r.toSnapshot()));
    }

    @Override
    public Optional<Task> findByTaskId(String taskId) {
        if (taskId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(mapper.findByTaskId(taskId))
            .map(r -> Task.restore(r.toSnapshot()));
    }

    @Override
    public boolean existsByTaskId(String taskId) {
        return taskId != null && mapper.countByTaskId(taskId) > 0;
    }

    @Override
    public List<Task> findByParent(Long planId, Long parentId) {
        return toTasks(mapper.findByParent(planId, parentId));
    }

    @Override
    public List<Task> findByPlan(Long planId) {
        return toTasks(mapper.findByPlan(planId));
    }

    @Override
    public List<Task> findByIds(Collection<Long> taskPks) {
        if (taskPks == null || taskPks.isEmpty()) {
            return List.of();
        }
        List<Long> ids = new ArrayList<>(taskPks);
        List<Task> result = new ArrayList<>();
        for (int from = 0; from < ids.size(); from += CHUNK) {
            int to = Math.min(from + CHUNK, ids.size());
            result.addAll(toTasks(mapper.findByIds(ids.subList(from, to))));
        }
        return result;
    }

    @Override
    public List<Task> findByPlanWindow(Long planId, java.time.Instant windowStart,
                                       java.time.Instant windowEnd, int limit, int offset) {
        if (limit <= 0) {
            return List.of();
        }
        return toTasks(mapper.findByPlanWindow(planId, windowStart, windowEnd, limit, offset));
    }

    @Override
    public int countByPlanWindow(Long planId, java.time.Instant windowStart,
                                 java.time.Instant windowEnd) {
        return mapper.countByPlanWindow(planId, windowStart, windowEnd);
    }

    @Override
    public List<ScheduleDerived> findScheduleDerived(List<Long> taskPks) {
        if (taskPks == null || taskPks.isEmpty()) {
            return List.of();
        }
        Long[] ids = taskPks.toArray(new Long[0]);
        List<ScheduleDerived> out = new ArrayList<>();
        for (TaskMapper.DerivedRow row : mapper.findDerivedByPks(ids)) {
            out.add(new ScheduleDerived(row.id, Boolean.TRUE.equals(row.critical),
                row.totalFloatMinutes));
        }
        return out;
    }

    @Override
    public int updateScheduleBatch(List<ScheduleUpdate> updates, long operatorId) {
        if (updates == null || updates.isEmpty()) {
            return 0;
        }
        // 清空行与写时间行走两条语句：前者写 NULL、不带工期，后者写值（L-81）。
        // 分成两条而不是给 UNNEST 加 boolean[]，见 TaskMapper#clearScheduleBatch 注释。
        List<ScheduleUpdate> writes = new ArrayList<>(updates.size());
        List<ScheduleUpdate> clears = new ArrayList<>();
        for (ScheduleUpdate update : updates) {
            if (update.clearTime()) {
                clears.add(update);
            } else {
                writes.add(update);
            }
        }
        int affected = 0;
        for (int from = 0; from < writes.size(); from += SCHEDULE_CHUNK) {
            int to = Math.min(from + SCHEDULE_CHUNK, writes.size());
            ScheduleUpdateArrays arrays = toArrays(writes.subList(from, to));
            affected += mapper.updateScheduleBatch(arrays.ids(), arrays.starts(),
                arrays.finishes(), arrays.durations(), arrays.versions(), operatorId);
        }
        for (int from = 0; from < clears.size(); from += SCHEDULE_CHUNK) {
            int to = Math.min(from + SCHEDULE_CHUNK, clears.size());
            List<ScheduleUpdate> chunk = clears.subList(from, to);
            Long[] ids = new Long[chunk.size()];
            Integer[] versions = new Integer[chunk.size()];
            for (int i = 0; i < chunk.size(); i++) {
                ids[i] = chunk.get(i).taskPk();
                versions[i] = chunk.get(i).expectedVersion();
            }
            affected += mapper.clearScheduleBatch(ids, versions, operatorId);
        }
        return affected;
    }

    @Override
    public int normalizeTimeSource(List<Long> taskPks, long operatorId) {
        if (taskPks == null || taskPks.isEmpty()) {
            return 0;
        }
        int affected = 0;
        for (int from = 0; from < taskPks.size(); from += SCHEDULE_CHUNK) {
            int to = Math.min(from + SCHEDULE_CHUNK, taskPks.size());
            Long[] ids = taskPks.subList(from, to).toArray(new Long[0]);
            affected += mapper.normalizeTimeSource(ids, operatorId);
        }
        return affected;
    }

    @Override
    public int updateDerivedBatch(List<DerivedUpdate> updates, long operatorId) {
        if (updates == null || updates.isEmpty()) {
            return 0;
        }
        int affected = 0;
        for (int from = 0; from < updates.size(); from += SCHEDULE_CHUNK) {
            int to = Math.min(from + SCHEDULE_CHUNK, updates.size());
            List<DerivedUpdate> chunk = updates.subList(from, to);
            int size = chunk.size();
            Long[] ids = new Long[size];
            Boolean[] criticals = new Boolean[size];
            Integer[] floats = new Integer[size];
            for (int i = 0; i < size; i++) {
                DerivedUpdate u = chunk.get(i);
                ids[i] = u.taskPk();
                criticals[i] = u.critical();
                floats[i] = u.totalFloatMinutes();
            }
            affected += mapper.updateDerivedBatch(ids, criticals, floats, operatorId);
        }
        return affected;
    }

    /** 把更新行拆成 UNNEST 需要的五个平行数组。 */
    private static ScheduleUpdateArrays toArrays(List<ScheduleUpdate> updates) {
        int size = updates.size();
        Long[] ids = new Long[size];
        OffsetDateTime[] starts = new OffsetDateTime[size];
        OffsetDateTime[] finishes = new OffsetDateTime[size];
        Integer[] durations = new Integer[size];
        Integer[] versions = new Integer[size];
        for (int i = 0; i < size; i++) {
            ScheduleUpdate update = updates.get(i);
            ids[i] = update.taskPk();
            starts[i] = toOffsetDateTime(update.planStart());
            finishes[i] = toOffsetDateTime(update.planFinish());
            durations[i] = update.durationMinutes();
            versions[i] = update.expectedVersion();
        }
        return new ScheduleUpdateArrays(ids, starts, finishes, durations, versions);
    }

    /**
     * 瞬时值转带偏移量的时间。
     *
     * <p>用 UTC 而不是本地时区：带偏移量的类型送进 {@code timestamptz} 时，
     * 偏移量只用来消歧，存进去的就是同一个瞬时点，与服务器时区无关。
     */
    private static OffsetDateTime toOffsetDateTime(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

    @Override
    public List<Task> findSubtree(Long planId, String prefix) {
        if (prefix == null || prefix.isEmpty()) {
            return new ArrayList<>();
        }
        return toTasks(mapper.findSubtree(planId, prefix));
    }

    @Override
    public Long save(Task task) {
        Objects.requireNonNull(task, "task");
        TaskMapper.TaskRow row = toRow(task);
        if (task.id() == null) {
            try {
                mapper.insert(row);
            } catch (RuntimeException e) {
                // 全局唯一编号（uk_task_taskid_global，DD-1）撞号必须说清是哪个号被占：
                // 编号由 DB 序列发放，一旦序列落后于存量（回退/重建/导入后未对齐），
                // 每个新建任务都会撞这条约束。不翻译就只剩一句「系统繁忙」500，
                // 运维与用户都看不出是编号序列的问题（S-102 / G-98-1(d)）。
                if (isTaskIdConflict(e)) {
                    throw new BusinessException(ErrorCode.E30103, task.taskId().value());
                }
                throw e;
            }
            // 主键回填后同步给领域对象，否则同一事务内后续操作拿不到 id
            task.restoreIdentity(row.id, 0);
            return row.id;
        }
        int affected = mapper.updateWithVersion(row);
        if (affected == 0) {
            throw new BusinessException(ErrorCode.E30220);
        }
        task.restoreIdentity(task.id(), task.version() + 1);
        return task.id();
    }

    /**
     * 是否 {@code uk_task_taskid_global} 唯一键违反（PostgreSQL 23505）。
     *
     * <p>只认 23505 而不按约束名分辨：本表带唯一约束的列只有计划内编号
     * {@code uk_task_plan_taskid} 与全局编号 {@code uk_task_taskid_global}，而任务编号
     * 创建后不可改（E30104），两者撞的都只可能是「这个编号已被占用」。
     */
    private static boolean isTaskIdConflict(Throwable e) {
        for (Throwable t = e; t != null && t != t.getCause(); t = t.getCause()) {
            if (t instanceof java.sql.SQLException sql && "23505".equals(sql.getSQLState())) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void saveAll(List<Task> tasks) {
        if (tasks == null || tasks.isEmpty()) {
            return;
        }
        for (int from = 0; from < tasks.size(); from += CHUNK) {
            int to = Math.min(from + CHUNK, tasks.size());
            for (Task task : tasks.subList(from, to)) {
                save(task);
            }
        }
    }

    @Override
    public void updateWbsBatch(List<WbsUpdate> updates) {
        if (updates == null || updates.isEmpty()) {
            return;
        }
        for (WbsUpdate u : updates) {
            mapper.updateWbs(u.taskPk(), u.wbsCode().value(), u.sortNo(), u.wbsCode().level());
        }
    }

    @Override
    public int rewriteSubtreePrefix(Long planId, String oldPrefix, String newPrefix, Long excludePk) {
        if (oldPrefix == null || oldPrefix.isEmpty() || oldPrefix.equals(newPrefix)) {
            return 0;
        }
        return mapper.rewriteSubtreePrefix(planId, oldPrefix, newPrefix, excludePk);
    }

    @Override
    public void markSummary(Long taskPk, boolean summary) {
        mapper.markSummary(taskPk, summary);
    }

    @Override
    public int markDeletedSubtree(Long planId, String wbsPrefix) {
        return mapper.markDeletedSubtree(planId, wbsPrefix);
    }

    @Override
    public int countChildren(Long planId, Long parentId) {
        return mapper.countChildren(planId, parentId);
    }

    @Override
    public java.util.Set<Long> findParentIdsWithChildren(Long planId) {
        return new java.util.HashSet<>(mapper.findParentIdsWithChildren(planId));
    }

    @Override
    public Optional<WbsCode> findWbsCode(Long taskPk) {
        String raw = mapper.findWbsCode(taskPk);
        return raw == null ? Optional.empty() : Optional.of(WbsCode.of(raw));
    }

    private static List<Task> toTasks(List<TaskMapper.TaskRow> rows) {
        List<Task> out = new ArrayList<>(rows.size());
        for (TaskMapper.TaskRow row : rows) {
            out.add(Task.restore(row.toSnapshot()));
        }
        return out;
    }

    private static TaskMapper.TaskRow toRow(Task task) {
        TaskMapper.TaskRow row = new TaskMapper.TaskRow();
        row.id = task.id();
        row.taskId = task.taskId().value();
        row.planId = task.planId();
        row.parentId = task.parentId();
        row.wbsCode = task.wbsCode().value();
        row.sortNo = task.sortNo();
        row.level = task.wbsCode().level();
        row.summary = task.isSummary();
        row.name = task.name();
        row.stageId = task.stageId();
        row.systemId = task.systemId();
        if (task.planTime() != null) {
            row.planStart = Timestamp.from(task.planTime().start());
            row.planFinish = Timestamp.from(task.planTime().finish());
        }
        row.durationMinutes = (task.duration() == null ? Duration.zero() : task.duration()).minutes();
        row.durationUnit = task.durationUnit() == null ? null : task.durationUnit().name();
        row.calendarId = task.calendarId();
        row.milestone = task.isMilestone();
        row.timeLocked = task.isTimeLocked();
        row.constraintType = task.constraintType().name();
        row.constraintDate = task.constraintDate() == null ? null
            : Timestamp.from(task.constraintDate());
        row.timeSource = task.timeSource().name();
        row.timeSourceBy = task.timeSourceBy();
        row.timeSourceAt = task.timeSourceAt() == null ? null : Timestamp.from(task.timeSourceAt());
        row.status = task.status().name();
        row.progress = task.progress();
        row.ownerId = task.ownerId();
        row.executorIds = new ArrayList<>(
            task.executorIds() == null ? List.<Long>of() : task.executorIds());
        row.version = task.version();
        row.deletedAt = task.deletedAt() == null ? null : Timestamp.from(task.deletedAt());
        row.deadline = task.deadline() == null ? null : Timestamp.from(task.deadline());
        row.actualStart = task.actualStart() == null ? null : Timestamp.from(task.actualStart());
        row.actualFinish = task.actualFinish() == null ? null : Timestamp.from(task.actualFinish());
        row.active = task.active();
        return row;
    }

    /** UNNEST 批量写需要的五个平行数组。 */
    private record ScheduleUpdateArrays(Long[] ids, OffsetDateTime[] starts,
                                        OffsetDateTime[] finishes, Integer[] durations,
                                        Integer[] versions) {
    }

}
