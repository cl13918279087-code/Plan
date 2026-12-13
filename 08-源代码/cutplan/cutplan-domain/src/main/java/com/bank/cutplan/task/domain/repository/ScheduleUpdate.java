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
 * @param taskPk          任务主键
 * @param planStart       新的计划开始时刻
 * @param planFinish      新的计划完成时刻
 * @param durationMinutes 新的工期（分钟）；null 表示不变
 * @param expectedVersion 期望的当前版本
 */
public record ScheduleUpdate(
    Long taskPk,
    Instant planStart,
    Instant planFinish,
    Integer durationMinutes,
    int expectedVersion
) {

    public ScheduleUpdate {
        if (taskPk == null) {
            throw new IllegalArgumentException("taskPk 不能为空");
        }
        if (expectedVersion < 0) {
            throw new IllegalArgumentException("expectedVersion 不能为负：" + expectedVersion);
        }
    }
}
