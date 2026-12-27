package com.bank.cutplan.application.formula;

import com.bank.cutplan.formula.domain.model.AggregationFunction;
import com.bank.cutplan.formula.domain.model.FormulaColumn;
import com.bank.cutplan.formula.domain.model.SummaryRule;

/**
 * 公式列视图（T-S5-02 / 4.20）。
 *
 * @param id                 主键
 * @param fieldKey           列键
 * @param fieldName          标题
 * @param expression         公式原文
 * @param decimals           小数位
 * @param sortNo             展示顺序
 * @param formulaVersion     表达式版本
 * @param summaryRule        摘要任务取值规则
 * @param summaryAggregation 摘要任务聚合方式
 */
public record FormulaColumnView(long id, String fieldKey, String fieldName, String expression,
                                int decimals, int sortNo, int formulaVersion,
                                SummaryRule summaryRule,
                                AggregationFunction summaryAggregation) {

    /** 旧七参形态：规则缺省 SELF + SUM。 */
    public FormulaColumnView(long id, String fieldKey, String fieldName, String expression,
                             int decimals, int sortNo, int formulaVersion) {
        this(id, fieldKey, fieldName, expression, decimals, sortNo, formulaVersion,
            SummaryRule.DEFAULT, AggregationFunction.SUM);
    }

    /** 由领域对象转换。 */
    public static FormulaColumnView of(FormulaColumn column) {
        return new FormulaColumnView(column.id(), column.fieldKey(), column.fieldName(),
            column.formulaExpr(), column.decimals(), column.sortNo(), column.formulaVersion(),
            column.summaryRule(), column.summaryAggregation());
    }
}
