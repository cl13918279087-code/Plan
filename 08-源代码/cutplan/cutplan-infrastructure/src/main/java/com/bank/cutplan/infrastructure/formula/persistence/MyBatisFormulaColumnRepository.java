package com.bank.cutplan.infrastructure.formula.persistence;

import com.bank.cutplan.formula.domain.model.FormulaColumn;
import com.bank.cutplan.formula.domain.repository.FormulaColumnRepository;
import com.bank.cutplan.infrastructure.formula.persistence.FormulaColumnMapper.FormulaColumnRow;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Repository;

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
@Repository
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
        Map<String, FormulaColumnRow> existing = new LinkedHashMap<>();
        for (FormulaColumnRow row : mapper.findByPlan(planId)) {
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
            int versionDelta = expressionChanged(old, column) ? 1 : 0;
            mapper.update(row, versionDelta, operatorId);
        }
        for (FormulaColumnRow row : existing.values()) {
            if (!kept.contains(row.getFieldKey())) {
                mapper.softDelete(row.getId(), operatorId);
            }
        }
        return findFormulaColumns(planId);
    }

    private static boolean expressionChanged(FormulaColumnRow old, FormulaColumn column) {
        int oldDecimals = old.getDecimals() == null ? 0 : old.getDecimals();
        return !old.getFormulaExpr().equals(column.formulaExpr())
            || oldDecimals != column.decimals();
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
        return row;
    }

    private static FormulaColumn toDomain(FormulaColumnRow row) {
        return new FormulaColumn(row.getId(), row.getPlanId(), row.getFieldKey(),
            row.getFieldName(), row.getFormulaExpr(),
            row.getDecimals() == null ? 0 : row.getDecimals(),
            row.getSortNo() == null ? 0 : row.getSortNo(),
            row.getFormulaVersion() == null ? 1 : row.getFormulaVersion());
    }
}