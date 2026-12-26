package com.bank.cutplan.application.formula;

import java.math.BigDecimal;
import java.util.Map;

/**
 * 一行的公式求值结果（T-S5-02）。
 *
 * <p>{@code values} 里可能缺少某些列：公式在本行不可求值（例如未排期任务没有日期）时
 * 只丢这一格而不是整批失败——批量求值是给列表页用的，
 * 一行算不出来就让整页报错，用户会以为系统坏了。
 *
 * <p>缺的格子必须在 {@code failures} 里给出原因（4.20：求值失败不得静默返回 0/空）。
 * {@code failures} 的键集合应与「列定义 - values 键」一致；理论上空原因也会被记录成
 * 一条失败，宁可显示「计算失败」也不让人把缺失当 0 用。
 *
 * @param taskPk     任务主键
 * @param taskId     任务业务编号
 * @param values     列键 → 结果，缺失表示该列在本行不可求值
 * @param failedCols 不可求值的列数
 * @param failures   不可求值的列键 → 失败原因（已渲染文案）
 */
public record FormulaRow(long taskPk, String taskId, Map<String, BigDecimal> values,
                         int failedCols, Map<String, String> failures) {

    public FormulaRow {
        values = Map.copyOf(values);
        failures = Map.copyOf(failures);
    }
}
