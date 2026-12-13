package com.bank.cutplan.infrastructure.task.persistence;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.Duration;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import com.bank.cutplan.task.domain.repository.WbsUpdate;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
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
            mapper.insert(row);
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
    public java.util.Set<Long> findParentIdsWithChildren(Long planId, java.util.Collection<Long> parentPks) {
        if (parentPks == null || parentPks.isEmpty()) {
            return java.util.Set.of();
        }
        return new java.util.HashSet<>(mapper.findParentIdsWithChildren(planId, parentPks));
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
        row.status = task.status().name();
        row.progress = task.progress();
        row.ownerId = task.ownerId();
        row.executorIds = new ArrayList<>(
            task.executorIds() == null ? List.<Long>of() : task.executorIds());
        row.version = task.version();
        row.deletedAt = task.deletedAt() == null ? null : Timestamp.from(task.deletedAt());
        return row;
    }

}
