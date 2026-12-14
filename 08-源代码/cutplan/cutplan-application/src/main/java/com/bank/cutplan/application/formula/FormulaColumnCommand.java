package com.bank.cutplan.application.formula;

/**
 * 保存公式列的入参（T-S5-02）。
 *
 * @param fieldKey   列键（公式里写作 {@code {fieldKey}}）
 * @param fieldName  展示标题
 * @param expression 公式原文
 * @param decimals   结果小数位 0~2
 */
public record FormulaColumnCommand(String fieldKey, String fieldName, String expression,
                                   int decimals) {
}