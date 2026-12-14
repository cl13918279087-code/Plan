package com.bank.cutplan.application.formula;

import java.util.List;

/**
 * 批量公式求值结果（T-S5-02）。
 *
 * @param columns     列定义（按展示顺序）
 * @param rows        每行的结果
 * @param failedCells 全批不可求值的单元格数（监控与前端提示用）
 */
public record FormulaEvaluationResult(List<FormulaColumnView> columns, List<FormulaRow> rows,
                                      int failedCells) {

    public FormulaEvaluationResult {
        columns = List.copyOf(columns);
        rows = List.copyOf(rows);
    }
}