package com.bank.cutplan.task.domain.event;

import com.bank.cutplan.task.domain.model.TaskId;
import java.time.Instant;
import java.util.Objects;

/**
 * 任务位置变更（升降级、拖拽排序）。**不触发排程重算**，只触发 WBS 重排。
 *
 * @param oldParentId 原父任务物理 id，顶级为 null
 * @param newParentId 新父任务物理 id，顶级为 null
 */
public record TaskMovedEvent(
    TaskId taskId,
    Long oldParentId,
    Long newParentId,
    int newSortNo,
    Instant occurredAt
) implements DomainEvent {

    public TaskMovedEvent {
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(occurredAt, "occurredAt");
    }

    @Override
    public TaskId subject() {
        return taskId;
    }
}
