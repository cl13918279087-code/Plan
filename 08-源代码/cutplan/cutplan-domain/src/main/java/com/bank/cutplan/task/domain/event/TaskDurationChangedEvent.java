package com.bank.cutplan.task.domain.event;

import com.bank.cutplan.task.domain.model.Duration;
import com.bank.cutplan.task.domain.model.TaskId;
import java.time.Instant;
import java.util.Objects;

/**
 * 任务工期被改。工期变了，后继任务的最早开始时间随之变化，因此触发重算。
 *
 * @param before 变更前工期；新建任务时为 null
 * @param after  变更后工期
 */
public record TaskDurationChangedEvent(
    TaskId taskId,
    Duration before,
    Duration after,
    Instant occurredAt
) implements DomainEvent {

    public TaskDurationChangedEvent {
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(after, "after");
        Objects.requireNonNull(occurredAt, "occurredAt");
    }

    @Override
    public TaskId subject() {
        return taskId;
    }

    /** 工期变长 = true。排程可据此决定是否只需向后推。 */
    public boolean isExtending() {
        return before != null && after.isGreaterThan(before);
    }
}
