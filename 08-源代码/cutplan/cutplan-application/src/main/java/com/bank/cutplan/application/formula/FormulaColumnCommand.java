package com.bank.cutplan.application.formula;

/**
 * 保存公式列的入参（T-S5-02 / 4.20）。
 *
 * @param fieldKey           列键（公式里写作 {@code {fieldKey}}）
 * @param fieldName          展示标题
 * @param expression         公式原文
 * @param decimals           结果小数位 0~2
 * @param summaryRule        摘要任务取值规则 SELF/AGGREGATE；null/空白 = SELF（存量行为）
 * @param summaryAggregation 摘要任务聚合方式；null/空白 = SUM（仅 AGGREGATE 生效）
 */
public record FormulaColumnCommand(String fieldKey, String fieldName, String expression,
                                   int decimals, String summaryRule,
                                   String summaryAggregation) {

    /** 旧四参形态：摘要规则取缺省 SELF + SUM。 */
    public FormulaColumnCommand(String fieldKey, String fieldName, String expression,
                                int decimals) {
        this(fieldKey, fieldName, expression, decimals, null, null);
    }
}
