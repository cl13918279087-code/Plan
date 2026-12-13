package com.bank.cutplan.application.task;

/**
 * 新增依赖命令。
 *
 * <p>后继任务在主键在路径里（{@code POST /tasks/{successorPk}/dependencies}），
 * 不在命令里重复一份：同一个值出现两处，迟早出现「路径写 A、体里写 B」的请求，
 * 到时候服务端只能靠猜该信哪个。
 *
 * @param predecessorPk 前置任务主键
 * @param lagMinutes    滞后分钟数，可为负（提前开工）
 */
public record AddDependencyCommand(Long predecessorPk, int lagMinutes) {
}
