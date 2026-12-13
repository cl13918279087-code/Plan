package com.bank.cutplan.task.domain.model;

import java.time.Instant;
import java.util.List;

/**
 * Task 的持久化快照（还原用）。
 *
 * <p>存在的理由：{@link Task} 刻意不提供 setter，也不允许业务代码直接 new 出带主键的实例。
 * 但仓储把一行数据读回来时必须还原全部字段，于是用这个 record 走一条**唯一**的受控入口
 * {@link Task#restore(TaskSnapshot)}。除仓储外，任何代码都不该构造它。
 */
public record TaskSnapshot(
    Long id,
    TaskId taskId,
    Long planId,
    Long parentId,
    WbsCode wbsCode,
    int sortNo,
    boolean summary,
    String name,
    Long stageId,
    Long systemId,
    TimeRange planTime,
    Duration duration,
    DurationUnit durationUnit,
    Long calendarId,
    boolean milestone,
    boolean timeLocked,
    ConstraintType constraintType,
    Instant constraintDate,
    TaskStatus status,
    int progress,
    Long ownerId,
    List<Long> executorIds,
    int version,
    Instant deletedAt
) {
}
