package com.bank.cutplan.application.task;

/**
 * A-05 移动/升降级命令。
 *
 * @param newParentPk    新父任务物理主键；null 表示升为顶级
 * @param newSortNo      目标位置，1 基
 * @param expectedVersion 客户端持有的版本号，用于乐观锁
 */
public record MoveTaskCommand(Long newParentPk, int newSortNo, int expectedVersion) {
}
