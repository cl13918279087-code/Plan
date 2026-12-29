package com.bank.cutplan.infrastructure.task.persistence;

import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.query.TaskGroup;
import com.bank.cutplan.task.domain.query.TaskQueryCriteria;
import com.bank.cutplan.task.domain.query.TaskQueryPort;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 任务列表分页查询的 MyBatis 实现（S-06，需求 4.17.1~4.17.3）。
 *
 * <p>为什么单独一个类而不是往 {@code MyBatisTaskRepository} 里加：
 * 那个类已经 350 行、扛着写路径与重算批量写；筛选 SQL 是纯读侧需求，
 * 混进去只会让「哪些是领域语义、哪些是查询便利」更模糊（同 {@link TaskQueryPort} 的理由）。
 *
 * <p>这里只做三件事：把 criteria 的排序翻译成白名单文本、把分页换算成 limit/offset、
 * 把行对象转回领域对象。任何筛选语义都不在这一层——它们全在 SQL 里。
 */
public class MyBatisTaskQueryPort implements TaskQueryPort {

    private final TaskMapper mapper;

    public MyBatisTaskQueryPort(TaskMapper mapper) {
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @Override
    public List<Task> findPage(long planId, TaskQueryCriteria query) {
        TaskQueryCriteria q = query == null ? TaskQueryCriteria.unpaged() : query;
        List<TaskMapper.TaskRow> rows =
            mapper.findPage(planId, q.filters(), q.orderBy(), q.limit(), q.offset(), q.keyword(),
                q.customField());
        List<Task> out = new ArrayList<>(rows.size());
        for (TaskMapper.TaskRow row : rows) {
            out.add(Task.restore(row.toSnapshot()));
        }
        return out;
    }

    @Override
    public int countPage(long planId, TaskQueryCriteria query) {
        TaskQueryCriteria q = query == null ? TaskQueryCriteria.unpaged() : query;
        return mapper.countPage(planId, q.filters(), q.keyword(), q.customField());
    }

    @Override
    public List<TaskGroup> groupBy(long planId, TaskQueryCriteria query, TaskGroup.GroupBy groupBy) {
        Objects.requireNonNull(groupBy, "groupBy");
        TaskQueryCriteria q = query == null ? TaskQueryCriteria.unpaged() : query;
        List<TaskMapper.GroupRow> rows = mapper.groupPage(planId, q.filters(), groupBy.column(), q.keyword(),
            q.customField());
        List<TaskGroup> out = new ArrayList<>(rows.size());
        for (TaskMapper.GroupRow row : rows) {
            out.add(TaskGroup.of(groupBy, row.groupKey,
                row.cnt == null ? 0 : row.cnt,
                row.durationSum == null ? 0L : row.durationSum,
                row.weightedSum == null ? 0L : row.weightedSum));
        }
        return out;
    }

    @Override
    public List<TaskGroup> groupByCustom(long planId, TaskQueryCriteria query, String fieldKey) {
        if (fieldKey == null || fieldKey.isBlank()) {
            throw new IllegalArgumentException("自定义字段分组列键不能为空");
        }
        TaskQueryCriteria q = query == null ? TaskQueryCriteria.unpaged() : query;
        List<TaskMapper.GroupRow> rows = mapper.groupCustomPage(planId, q.filters(), fieldKey,
            q.keyword(), q.customField());
        List<TaskGroup> out = new ArrayList<>(rows.size());
        for (TaskMapper.GroupRow row : rows) {
            out.add(TaskGroup.of(TaskGroup.GroupBy.CUSTOM_FIELD, row.groupKey,
                row.cnt == null ? 0 : row.cnt,
                row.durationSum == null ? 0L : row.durationSum,
                row.weightedSum == null ? 0L : row.weightedSum));
        }
        return out;
    }
}