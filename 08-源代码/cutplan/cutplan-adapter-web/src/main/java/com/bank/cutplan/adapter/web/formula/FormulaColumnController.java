package com.bank.cutplan.adapter.web.formula;

import com.bank.cutplan.adapter.web.common.ApiResponse;
import com.bank.cutplan.adapter.web.common.TraceIdFilter;
import com.bank.cutplan.application.formula.FormulaAggregateService;
import com.bank.cutplan.application.formula.FormulaColumnCommand;
import com.bank.cutplan.application.formula.FormulaColumnSaveResult;
import com.bank.cutplan.application.formula.FormulaColumnService;
import com.bank.cutplan.application.formula.FormulaColumnView;
import com.bank.cutplan.application.formula.FormulaEvaluationResult;
import com.bank.cutplan.application.formula.FormulaEvaluationService;
import com.bank.cutplan.application.formula.FormulaRow;
import java.math.BigDecimal;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 自定义公式列接口（T-S5-02）。
 *
 * <p>接口形状：配置整体 GET / PUT，结果单独 POST 求值。
 * 不把求值塞进配置 GET 的原因：配置页要的是"有哪些列"（小、稳定），
 * 数据页要的是"每行每列的算出来的值"（大、随时变）。
 * 合并成一个接口会让配置页拖着一屏数据跑，也让求值请求无法独立限流。
 *
 * <p>列表默认只返回前 3 个公式列（设计 §5.8.5）：公式列越多单页越慢，
 * 而用户首屏真正关心的是最靠前的几列；其余由前端按需再请求。
 */
@RestController
@RequestMapping("/api/v1/plans/{planId}/formula-columns")
public class FormulaColumnController {

    private final FormulaColumnService columnService;
    private final FormulaEvaluationService evaluationService;
    private final FormulaAggregateService aggregateService;

    public FormulaColumnController(FormulaColumnService columnService,
                                   FormulaEvaluationService evaluationService,
                                   FormulaAggregateService aggregateService) {
        this.columnService = columnService;
        this.evaluationService = evaluationService;
        this.aggregateService = aggregateService;
    }

    /** A-18：查询公式列配置。 */
    @GetMapping
    public ApiResponse<List<FormulaColumnView>> list(@PathVariable long planId) {
        return ApiResponse.ok(columnService.list(planId), TraceIdFilter.current());
    }

    /** A-18：整表保存公式列配置（顺序即展示顺序）。 */
    @PutMapping
    public ApiResponse<SaveResponse> save(
        @PathVariable long planId,
        @RequestHeader(value = "X-User-Id", required = false) String userId,
        @RequestBody SaveRequest request) {
        List<FormulaColumnCommand> commands = request.columns() == null ? List.of()
            : request.columns().stream().map(SaveRequest.Item::toCommand).toList();
        FormulaColumnSaveResult result = columnService.save(planId, commands, parseUser(userId));
        return ApiResponse.ok(new SaveResponse(result.columns(), result.warning()),
            TraceIdFilter.current());
    }

    /**
     * A-19：批量求值。
     *
     * @param planId 计划
     * @param limit  返回前几列；不传表示全部（前端首屏应传 3）
     * @param all    {@code true} 表示忽略 limit（导出/调试用）
     */
    @GetMapping("/values")
    public ApiResponse<ValuesResponse> values(
        @PathVariable long planId,
        @RequestParam(value = "limit", required = false) Integer limit,
        @RequestParam(value = "all", required = false, defaultValue = "false") boolean all) {
        FormulaEvaluationResult result = evaluationService.evaluate(planId);
        List<FormulaColumnView> columns = result.columns();
        int keep = all || limit == null || limit < 1
            ? columns.size() : Math.min(limit, columns.size());
        List<FormulaColumnView> visible = columns.subList(0, keep);
        List<Row> rows = result.rows().stream().map(row -> Row.of(row, visible)).toList();
        return ApiResponse.ok(new ValuesResponse(visible, rows, result.failedCells(),
            columns.size() > keep), TraceIdFilter.current());
    }

    /**
     * 汇总行（4.20）：按显式范围对公式列聚合，回传基数与失败数。
     *
     * @param planId  计划
     * @param request 范围 + 可见任务 + 每列聚合方式
     * @return 汇总行
     */
    @PostMapping("/summary")
    public ApiResponse<SummaryResponse> summary(@PathVariable long planId,
                                                @RequestBody SummaryRequest request) {
        FormulaAggregateService.AggregateResult result = aggregateService.summarize(
            planId, request.scope(), request.visibleTaskPks(), request.aggregations());
        List<SummaryItem> items = result.columns().stream().map(SummaryItem::of).toList();
        return ApiResponse.ok(new SummaryResponse(result.scope(), result.totalRows(), items),
            TraceIdFilter.current());
    }

    private static long parseUser(String userId) {
        if (userId == null || userId.isBlank()) {
            return 0L;
        }
        try {
            return Long.parseLong(userId.trim());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    /** 保存请求体。 */
    public record SaveRequest(List<Item> columns) {
    public SaveRequest {
        columns = columns == null ? List.of() : List.copyOf(columns);
    }

        /** 单列配置。 */
        public record Item(String fieldKey, String fieldName, String expression, Integer decimals,
                           String summaryRule, String summaryAggregation) {

            FormulaColumnCommand toCommand() {
                return new FormulaColumnCommand(fieldKey, fieldName, expression,
                    decimals == null ? 0 : decimals, summaryRule, summaryAggregation);
            }
        }
    }

    /** 保存结果。 */
    public record SaveResponse(List<FormulaColumnView> columns, String warning) {
    public SaveResponse {
        columns = columns == null ? List.of() : List.copyOf(columns);
    }
    }

    /** 求值结果。 */
    public record ValuesResponse(List<FormulaColumnView> columns, List<Row> rows, int failedCells,
                                 boolean truncated) {
    public ValuesResponse {
        columns = columns == null ? List.of() : List.copyOf(columns);
        rows = rows == null ? List.of() : List.copyOf(rows);
    }
    }

    /** 汇总行请求体。{@code scope} 必填，不做默认。 */
    public record SummaryRequest(String scope, List<Long> visibleTaskPks,
                                 Map<String, String> aggregations) {
    }

    /** 单列汇总。 */
    public record SummaryItem(String fieldKey, String fieldName, String function, BigDecimal value,
                              int counted, int failed, int total) {

        static SummaryItem of(FormulaAggregateService.ColumnSummary summary) {
            return new SummaryItem(summary.fieldKey(), summary.fieldName(), summary.function(),
                summary.value(), summary.counted(), summary.failed(), summary.total());
        }
    }

    /** 汇总行响应。 */
    public record SummaryResponse(String scope, int totalRows, List<SummaryItem> columns) {
    public SummaryResponse {
        columns = columns == null ? List.of() : List.copyOf(columns);
    }
    }

    /** 一行结果（只带请求的列）。{@code failures} 与 values 同过滤：被截掉的列不泄失败原因。 */
    public record Row(long taskPk, String taskId, Map<String, BigDecimal> values,
                      Map<String, String> failures) {
    public Row {
        values = values == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(values));
        failures = failures == null ? Map.of()
            : Collections.unmodifiableMap(new LinkedHashMap<>(failures));
    }

        static Row of(FormulaRow row, List<FormulaColumnView> visible) {
            Map<String, BigDecimal> filtered = new LinkedHashMap<>();
            Map<String, String> failed = new LinkedHashMap<>();
            for (FormulaColumnView column : visible) {
                BigDecimal value = row.values().get(column.fieldKey());
                if (value != null) {
                    filtered.put(column.fieldKey(), value);
                }
                String reason = row.failures().get(column.fieldKey());
                if (reason != null) {
                    failed.put(column.fieldKey(), reason);
                }
            }
            return new Row(row.taskPk(), row.taskId(), filtered, failed);
        }
    }
}