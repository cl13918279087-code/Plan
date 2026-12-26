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
    TimeSource timeSource,
    Long timeSourceBy,
    Instant timeSourceAt,
    TaskStatus status,
    int progress,
    Long ownerId,
    List<Long> executorIds,
    int version,
    Instant deletedAt,
    /** 截止日期（需求 4.24）；追加在末尾以免打乱既有位置参数。 */
    Instant deadline,
    /** 实际开始（需求 4.14.2）；追加在末尾，语义同 deadline。 */
    Instant actualStart,
    /** 实际完成（需求 4.14.2）。 */
    Instant actualFinish,
    /** 是否活动（需求 4.23）；追加在末尾以免打乱既有位置参数。 */
    boolean active
) {

    public TaskSnapshot {
        // SpotBugs EI_EXPOSE_REP2：record 的 List 组件默认可变，仓储读回来的列表
        // 若被调用方改掉会污染快照。拷贝一次成本可忽略（每任务几条执行人）。
        executorIds = executorIds == null ? List.of() : List.copyOf(executorIds);
    }

}
