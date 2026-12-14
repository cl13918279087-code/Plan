package com.bank.cutplan.application.io;

/**
 * 导入应用结果（T-S4-05）。
 *
 * <p>四个数字就是业务方关心的全部：新增多少、更新多少、忽略多少、删除多少。
 *
 * @param created 新增条数
 * @param updated 更新条数
 * @param ignored 忽略条数（文件与库中一致，或 SKIP 策略下跳过）
 * @param deleted 删除条数（只在 REPLACE 策略下非零）
 */
public record ImportApplyResult(int created, int updated, int ignored, int deleted) {
}
