package com.bank.cutplan.application.formula;

import com.bank.cutplan.formula.domain.model.FormulaColumn;

/**
 * 公式列视图（T-S5-02）。
 *
 * @param id             主键
 * @param fieldKey       列键
 * @param fieldName      标题
 * @param expression     公式原文
 * @param decimals       小数位
 * @param sortNo         展示顺序
 * @param formulaVersion 表达式版本
 */
public record FormulaColumnView(long id, String fieldKey, String fieldName, String expression,
                                int decimals, int sortNo, int formulaVersion) {

    /** 由领域对象转换。 */
    public static FormulaColumnView of(FormulaColumn column) {
        return new FormulaColumnView(column.id(), column.fieldKey(), column.fieldName(),
            column.formulaExpr(), column.decimals(), column.sortNo(), column.formulaVersion());
    }
}