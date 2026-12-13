package com.bank.cutplan.application.schedule;

/**
 * 撤销回退的结果（A-12b）。
 *
 * @param undoChangeSetId      本次回退生成的变更集主键
 * @param undoneChangeSetId    被撤销的变更集主键
 * @param affectedTaskCount    回退影响的任务数
 * @param affectedItemCount    回退的字段级变更条数
 */
public record UndoResult(
    Long undoChangeSetId,
    Long undoneChangeSetId,
    int affectedTaskCount,
    int affectedItemCount
) {
}
