package com.bank.cutplan.formula.domain.model;

/**
 * 自定义公式列（T-S5-02，映射 {@code meta_custom_field} 中 {@code field_type='FORMULA'} 的行）。
 *
 * <p>复用 {@code meta_custom_field} 而不是另建表：一个"能算出来的列"和"用户自己加的数据列"
 * 在列表、导出、权限眼里是同一个东西，分成两张表会让所有按列遍历的代码都写两遍。
 *
 * @param id             主键；未保存时为 {@code null}
 * @param planId         所属计划
 * @param fieldKey       列键，公式里写作 {@code {fieldKey}}
 * @param fieldName      展示标题
 * @param formulaExpr    公式原文（AST 不落库：解析器升级后旧 AST 会变成死数据）
 * @param decimals       结果小数位，0~2
 * @param sortNo         展示顺序，0 起连续
 * @param formulaVersion 表达式版本，表达式变更时自增，用于结果缓存失效
 * @param summaryRule    摘要任务取值规则（缺省 SELF）
 * @param summaryAggregation 摘要任务聚合方式（summaryRule=AGGREGATE 时生效，缺省 SUM）
 */
public record FormulaColumn(Long id, long planId, String fieldKey, String fieldName,
                            String formulaExpr, int decimals, int sortNo, int formulaVersion,
                            SummaryRule summaryRule,
                            AggregationFunction summaryAggregation) {

    /** 紧凑构造：规则与聚合方式为空时回落缺省（存量快照/旧行读回）。 */
    public FormulaColumn {
        summaryRule = SummaryRule.orDefault(summaryRule);
        summaryAggregation = summaryAggregation == null
            ? AggregationFunction.SUM : summaryAggregation;
    }

    /** 摘要任务上是否对子任务聚合。 */
    public boolean aggregatesOnSummary() {
        return summaryRule == SummaryRule.AGGREGATE;
    }

    /** 列键最大长度，与 {@code meta_custom_field.field_key varchar(50)} 一致。 */
    public static final int MAX_KEY_LENGTH = 50;

    /** 标题最大长度，与 {@code field_name varchar(100)} 一致。 */
    public static final int MAX_NAME_LENGTH = 100;

    /** 小数位上限，与 {@code ck_decimals CHECK (decimals BETWEEN 0 AND 2)} 一致。 */
    public static final int MAX_DECIMALS = 2;

    /** 单计划公式列超过该数量时提示性能风险（设计 §5.8.5：只告警，不阻断）。 */
    public static final int PERFORMANCE_WARN_THRESHOLD = 10;

    /** 列表接口默认返回的公式列数量（设计 §5.8.5）。 */
    public static final int DEFAULT_LIST_COLUMNS = 3;
}