package com.bank.cutplan.task.domain.event;

import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.TimeRange;
import java.time.Instant;
import java.util.Objects;

/**
 * 任务时间被人工改（或被约束/连带推移）——**唯一触发排程重算的事件**。
 *
 * <p>与 {@link TaskMovedEvent} 的分工必须牢记：拖位置只改 WBS，绝不动时间；
 * 改时间才触发重算。同类系统最常见的缺陷就是把两者合并成一个
 * 「任务已更新」事件，结果拖一次树结构全计划重排，几千个任务一起抖。
 *
 * @param before 变更前区间；新建任务时为 null
 * @param after  变更后区间；删除前置清理时不用此事件
 */
public record TaskTimeChangedEvent(
    TaskId taskId,
    TimeRange before,
    TimeRange after,
    ChangeCause cause,
    Instant occurredAt
) implements DomainEvent {

    public TaskTimeChangedEvent {
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(after, "after");
        Objects.requireNonNull(cause, "cause");
        Objects.requireNonNull(occurredAt, "occurredAt");
    }

    @Override
    public TaskId subject() {
        return taskId;
    }

    /** 是否人工直接编辑（区别于系统推导）。撤销栈只记这一类。 */
    public boolean isManual() {
        return cause == ChangeCause.MANUAL;
    }
}
