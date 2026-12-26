package com.bank.cutplan.application.task;

import java.time.Instant;

/**
 * 更新任务命令（A-03，PATCH 语义）。
 *
 * <p>每个字段都允许为 null，null 表示「本次不改」。这意味着**无法用本接口把字段清空**
 * （例如把责任人置空）——那属于显式清空动作，走专门接口，不靠"传 null"猜意图。
 *
 * @param version        客户端读到的版本，用于乐观锁；必填
 * @param name           新名称
 * @param durationValue  新工期数值
 * @param durationUnit   新工期单位
 * @param ownerId        新责任人
 * @param stageId        新投产阶段
 * @param systemId       新所属系统
 * @param planStart      新计划开始
 * @param planFinish     新计划结束
 * @param confirmFinished 已完工任务改时间时的二次确认
 * @param timeLocked     锁定/解锁时间
 * @param deadline       新截止日期（需求 4.24，独立于排程约束；不参与排程）
 */
public record UpdateTaskCommand(
    int version,
    String name,
    Integer durationValue,
    com.bank.cutplan.task.domain.model.DurationUnit durationUnit,
    Long ownerId,
    Long stageId,
    Long systemId,
    Instant planStart,
    Instant planFinish,
    boolean confirmFinished,
    Boolean timeLocked,
    Instant deadline
) {
}
