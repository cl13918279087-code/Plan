package com.bank.cutplan.application.formula;

import com.bank.cutplan.formula.domain.model.AggregationFunction;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 公式列汇总行服务（4.20，F-4.20.1 / F-4.20.2）。
 *
 * <p>「全部任务 vs 筛选后可见任务」由调用方显式声明（{@code scope}）：
 * 不传或传非法值一律报错，不做默认范围——默认「全部」会让筛选视图上的合计
 * 与眼前的行对不上，默认「可见」又会让导出少了被筛掉的任务。
 *
 * <p>每列汇总都回传基数（参与行数）、失败行数与范围内总行数，三者满足
 * {@code total = counted + failed}。
 */
public class FormulaAggregateService {

    /** 聚合范围。 */
    public enum Scope {
        /** 范围内全部任务。 */
        ALL,
        /** 仅调用方给出的可见任务（筛选后）。 */
        VISIBLE
    }

    private final FormulaEvaluationService evaluationService;

    public FormulaAggregateService(FormulaEvaluationService evaluationService) {
        this.evaluationService = Objects.requireNonNull(evaluationService, "evaluationService");
    }

    /**
     * 计算某计划公式列的汇总行。
     *
     * @param planId         计划主键
     * @param scopeRaw       聚合范围原文（ALL / VISIBLE，必填）
     * @param visibleTaskPks VISIBLE 范围下的可见任务主键；ALL 范围忽略
     * @param aggregations   列键 → 聚合方式；为空表示所有列入默认为 SUM
     * @return 汇总结果（含基数）
     */
    public AggregateResult summarize(long planId, String scopeRaw, List<Long> visibleTaskPks,
                                     Map<String, String> aggregations) {
        Scope scope = parseScope(scopeRaw);
        Set<Long> visible = resolveVisible(scope, visibleTaskPks);
        FormulaEvaluationResult evaluated = evaluationService.evaluate(planId);
        List<FormulaColumnView> columns = evaluated.columns();
        Map<String, AggregationFunction> functions = resolveFunctions(columns, aggregations);
        List<FormulaRow> rows = evaluated.rows().stream()
            .filter(row -> scope == Scope.ALL || visible.contains(row.taskPk()))
            .toList();
        List<ColumnSummary> summaries = new ArrayList<>(columns.size());
        for (FormulaColumnView column : columns) {
            AggregationFunction function = functions.get(column.fieldKey());
            if (function == null) {
                continue;
            }
            FormulaAggregator.requireCompatible(function, AggregationFunction.ValueType.NUMBER);
            String key = column.fieldKey();
            List<BigDecimal> values = rows.stream().map(row -> row.values().get(key)).toList();
            int failed = (int) rows.stream().filter(row -> row.failures().containsKey(key)).count();
            FormulaAggregator.Summary summary =
                FormulaAggregator.summarize(function, values, failed, column.decimals());
            summaries.add(new ColumnSummary(key, column.fieldName(), function.name(),
                summary.value(), summary.sampleCount(), summary.failedCount(),
                summary.rowCount()));
        }
        return new AggregateResult(scope.name(), rows.size(), summaries);
    }

    private static Scope parseScope(String scopeRaw) {
        if (scopeRaw == null || scopeRaw.isBlank()) {
            throw new BusinessException(ErrorCode.E10001, "聚合范围必须显式指定（ALL/VISIBLE）");
        }
        try {
            return Scope.valueOf(scopeRaw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(ErrorCode.E10001, "不支持的聚合范围：" + scopeRaw);
        }
    }

    private static Set<Long> resolveVisible(Scope scope, List<Long> visibleTaskPks) {
        if (scope != Scope.VISIBLE) {
            return Set.of();
        }
        if (visibleTaskPks == null) {
            throw new BusinessException(ErrorCode.E10001, "VISIBLE 范围必须携带可见任务列表");
        }
        Set<Long> visible = new HashSet<>();
        for (Long pk : visibleTaskPks) {
            if (pk == null) {
                throw new BusinessException(ErrorCode.E10001, "可见任务列表不能含空值");
            }
            visible.add(pk);
        }
        return visible;
    }

    private static Map<String, AggregationFunction> resolveFunctions(
        List<FormulaColumnView> columns, Map<String, String> aggregations) {
        Map<String, AggregationFunction> functions = new LinkedHashMap<>();
        if (aggregations == null || aggregations.isEmpty()) {
            for (FormulaColumnView column : columns) {
                functions.put(column.fieldKey(), AggregationFunction.SUM);
            }
            return functions;
        }
        Set<String> known = new HashSet<>();
        for (FormulaColumnView column : columns) {
            known.add(column.fieldKey());
        }
        for (Map.Entry<String, String> entry : aggregations.entrySet()) {
            if (!known.contains(entry.getKey())) {
                throw new BusinessException(ErrorCode.E10001, "未知公式列：" + entry.getKey());
            }
            functions.put(entry.getKey(), AggregationFunction.parse(entry.getValue()));
        }
        return functions;
    }

    /**
     * 一列的汇总行。
     *
     * @param fieldKey 列键
     * @param fieldName 列标题
     * @param function 聚合方式名
     * @param value    汇总值；无有效样本时为 {@code null}
     * @param counted  参与聚合的行数（基数）
     * @param failed   范围内该列求值失败的行数
     * @param total    范围内的总行数
     */
    public record ColumnSummary(String fieldKey, String fieldName, String function,
                                BigDecimal value, int counted, int failed, int total) {
    }

    /**
     * 汇总行结果。
     *
     * @param scope     实际使用的范围（ALL / VISIBLE）
     * @param totalRows 范围内总行数
     * @param columns   各列汇总
     */
    public record AggregateResult(String scope, int totalRows, List<ColumnSummary> columns) {
        public AggregateResult {
            columns = columns == null ? List.of() : List.copyOf(columns);
        }
    }
}
