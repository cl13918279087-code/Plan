package com.bank.cutplan.application.formula;

import java.util.List;

/**
 * 保存公式列的结果（T-S5-02）。
 *
 * @param columns 落库后的配置
 * @param warning 性能告警（超过 10 列时非空，设计 §5.8.5 只告警不阻断）；无告警为 {@code null}
 */
public record FormulaColumnSaveResult(List<FormulaColumnView> columns, String warning) {

    public FormulaColumnSaveResult {
        columns = List.copyOf(columns);
    }
}