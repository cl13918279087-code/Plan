package com.bank.cutplan.application.schedule;

import java.util.List;

/**
 * 重算应用的结果（A-11）。
 *
 * @param changeSetId      生成的变更集主键；撤销时用它回退
 * @param summary          变更摘要（人话版）
 * @param changedTaskCount 受影响的任务数
 * @param changedItemCount 字段级变更项条数
 */
public record ApplyResult(
    Long changeSetId,
    String summary,
    int changedTaskCount,
    int changedItemCount
) {
}
