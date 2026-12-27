package com.bank.cutplan.infrastructure.formula.persistence;

import com.bank.cutplan.formula.domain.model.AggregationFunction;
import com.bank.cutplan.formula.domain.model.FormulaColumn;
import com.bank.cutplan.formula.domain.model.SummaryRule;
import com.bank.cutplan.formula.domain.repository.FormulaColumnRepository;
import com.bank.cutplan.infrastructure.formula.persistence.FormulaColumnMapper.FormulaColumnRow;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 公式列仓储的 MyBatis 实现(T-S5-02)。
 *
 * <p>替换算法:按 {@code fieldKey} 与现有列对账,三类情况分别处理 --
 * <ul>
 *   <li>键还在:原地更新名称/表达式/精度/顺序;表达式变了版本 +1,没变不动版本
 *       (不动版本是为了"只改标题"时不让全部缓存失效)</li>
 *   <li>键被移除:软删</li>
 *   <li>键是新增:插入,版本从 1 起</li>
 * </ul>
 *
 * <p>事务边界由调用方（{@code FormulaColumnService.save}）把控：分层规范要求
 * {@code @Transactional} 只出现在 application 层，且“对账读 + 多次写”必须在同一事务里，
 * 否则中途失败会留下“删了一半”的配置。
 */
public class MyBatisFormulaColumnRepository implements FormulaColumnRepository {

    private final FormulaColumnMapper mapper;

    public MyBatisFormulaColumnRepository(FormulaColumnMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public List<FormulaColumn> findFormulaColumns(long planId) {
        return mapper.findByPlan(planId).stream().map(MyBatisFormulaColumnRepository::toDomain)
            .toList();
    }

    @Override
    public List<FormulaColumn> replaceFormulaColumns(long planId, List<FormulaColumn> columns,
                                                     long operatorId) {
        // 对账要看**含软删行**的全量：唯一键 (plan_id, field_key) 上软删行仍占位，
        // 只看未删行会把「删掉再加回来」当成新增，直接撞唯一约束（L-72）
        Map<String, FormulaColumnRow> existing = new LinkedHashMap<>();
        for (FormulaColumnRow row : mapper.findByPlanIncludingDeleted(planId)) {
            existing.put(row.getFieldKey(), row);
        }
        List<String> kept = new ArrayList<>();
        for (int i = 0; i < columns.size(); i++) {
            FormulaColumn column = columns.get(i);
            kept.add(column.fieldKey());
            FormulaColumnRow row = toRow(planId, column, i);
            FormulaColumnRow old = existing.get(column.fieldKey());
            if (old == null) {
                mapper.insert(row, operatorId);
                continue;
            }
            row.setId(old.getId());
            if (old.getDeletedAt() != null) {
                // 曾软删过：复活而不是插新行，版本重置为 1（对下游是一列新出现的列）
                mapper.revive(row, operatorId);
                continue;
            }
            int versionDelta = expressionChanged(old, column) ? 1 : 0;
            mapper.update(row, versionDelta, operatorId);
        }
        for (FormulaColumnRow row : existing.values()) {
            // 已软删的行不再重复软删（updated_at 会被无谓刷新，审计上看不出真实删除时间）
            if (!kept.contains(row.getFieldKey()) && row.getDeletedAt() == null) {
                mapper.softDelete(row.getId(), operatorId);
            }
        }
        return findFormulaColumns(planId);
    }

    /**
     * 列签名是否变化（表达式/小数位/摘要取值规则/聚合方式）。
     *
     * <p>摘要规则也进签名：规则从 SELF 改 AGGREGATE，列值整列都会变，
     * 不 +1 版本会让缓存继续吐旧口径的数字。
     */
    private static boolean expressionChanged(FormulaColumnRow old, FormulaColumn column) {
        int oldDecimals = old.getDecimals() == null ? 0 : old.getDecimals();
        String oldRule = old.getSummaryRule() == null ? SummaryRule.DEFAULT.name()
            : old.getSummaryRule();
        String oldAgg = old.getSummaryAggregation() == null ? AggregationFunction.SUM.name()
            : old.getSummaryAggregation();
        return !old.getFormulaExpr().equals(column.formulaExpr())
            || oldDecimals != column.decimals()
            || !oldRule.equals(column.summaryRule().name())
            || !oldAgg.equals(column.summaryAggregation().name());
    }

    private static FormulaColumnRow toRow(long planId, FormulaColumn column, int sortNo) {
        FormulaColumnRow row = new FormulaColumnRow();
        row.setId(column.id());
        row.setPlanId(planId);
        row.setFieldKey(column.fieldKey());
        row.setFieldName(column.fieldName());
        row.setFormulaExpr(column.formulaExpr());
        row.setDecimals(column.decimals());
        row.setSortNo(sortNo);
        row.setFormulaVersion(column.formulaVersion());
        row.setSummaryRule(SummaryRule.orDefault(column.summaryRule()).name());
        row.setSummaryAggregation(column.summaryAggregation().name());
        return row;
    }

    private static FormulaColumn toDomain(FormulaColumnRow row) {
        return new FormulaColumn(row.getId(), row.getPlanId(), row.getFieldKey(),
            row.getFieldName(), row.getFormulaExpr(),
            row.getDecimals() == null ? 0 : row.getDecimals(),
            row.getSortNo() == null ? 0 : row.getSortNo(),
            row.getFormulaVersion() == null ? 1 : row.getFormulaVersion(),
            row.getSummaryRule() == null ? SummaryRule.DEFAULT
                : SummaryRule.parse(row.getSummaryRule()),
            row.getSummaryAggregation() == null ? AggregationFunction.SUM
                : AggregationFunction.parse(row.getSummaryAggregation()));
    }
}