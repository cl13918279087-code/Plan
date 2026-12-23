package com.bank.cutplan.task.domain.repository;

import java.time.Instant;

/**
 * 重算结果的一次批量写入（T-S2-10）。
 *
 * <p>只写排程会动的三个字段：计划开始、计划完成、工期。
 * 名称、责任人、WBS 这些不是重算的结果，写回去只会覆盖别人刚改的东西。
 *
 * <p>{@code durationMinutes} 为 null 表示「工期不变」，此时不写该列。
 * 重算只挪时间不改工期，级联时绝大多数行都走这一支。
 *
 * <p>{@code expectedVersion} 是乐观锁的凭据：写入时要求库里的版本仍等于它，
 * 不等就说明这行在预览之后被人动过。批次里只要有一行对不上，整批不写。
 *
 * <p>{@code clearTime} 为 true 时表示「把计划时间清空」（置 NULL），此时
 * {@code planStart}/{@code planFinish} 必须为 null——它服务的是「撤销首次排程」：
 * 排程之前的任务本来就没有时间，撤销要回到那个状态，写一个 null 之外的值都是错的（L-81）。
 *
 * @param taskPk          任务主键
 * @param planStart       新的计划开始时刻
 * @param planFinish      新的计划完成时刻
 * @param durationMinutes 新的工期（分钟）；null 表示不变
 * @param expectedVersion 期望的当前版本
 * @param clearTime       是否清空计划时间（true 时前两项必须为 null）
 */
public record ScheduleUpdate(
    Long taskPk,
    Instant planStart,
    Instant planFinish,
    Integer durationMinutes,
    int expectedVersion,
    boolean clearTime
) {

    /** 常规写时间：{@code clearTime} 恒为 false。 */
    public ScheduleUpdate(Long taskPk, Instant planStart, Instant planFinish,
                          Integer durationMinutes, int expectedVersion) {
        this(taskPk, planStart, planFinish, durationMinutes, expectedVersion, false);
    }

    /**
     * 清空计划时间（撤销首次排程）。
     *
     * <p>不塞计划时间进来，就是为了从类型上堵住「清空又给了个时间」这种自相矛盾的调用。
     */
    public static ScheduleUpdate clearing(Long taskPk, int expectedVersion) {
        return new ScheduleUpdate(taskPk, null, null, null, expectedVersion, true);
    }

    public ScheduleUpdate {
        if (taskPk == null) {
            throw new IllegalArgumentException("taskPk 不能为空");
        }
        if (expectedVersion < 0) {
            throw new IllegalArgumentException("expectedVersion 不能为负：" + expectedVersion);
        }
        if (clearTime && (planStart != null || planFinish != null)) {
            throw new IllegalArgumentException("清空计划时间时不能再带开始/完成时刻");
        }
        // 注意：非 clearTime 时允许时间为 null（只改工期不动时间的既有契约），
        // 但那种行由调用方保证不落到「写 NULL」的 SQL 分支上；真正的清空必须显式 clearTime。
    }
}
