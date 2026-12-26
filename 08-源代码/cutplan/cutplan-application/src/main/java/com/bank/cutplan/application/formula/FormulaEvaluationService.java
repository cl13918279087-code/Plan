package com.bank.cutplan.application.formula;

import com.bank.cutplan.formula.domain.model.FormulaAst;
import com.bank.cutplan.formula.domain.model.FormulaColumn;
import com.bank.cutplan.formula.domain.model.FormulaContext;
import com.bank.cutplan.formula.domain.repository.FormulaColumnRepository;
import com.bank.cutplan.formula.domain.service.FormulaColumnGraph;
import com.bank.cutplan.formula.domain.service.FormulaEvaluator;
import com.bank.cutplan.formula.domain.service.FormulaParser;
import com.bank.cutplan.schedule.domain.service.CalendarCalculator;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 公式列批量求值服务（T-S5-02）。
 *
 * <p>三件事按顺序做，顺序本身是设计：
 * <ol>
 *   <li>按拓扑序算列：公式列之间可以互相引用，被依赖的列必须先算；
 *       每次求值只查一次拓扑序（配置期已保证无环，这里再算只是获取顺序）</li>
 *   <li>逐行求值，单格失败不拖垮整批：未排期任务没有日期，引用日期的列在这一行不可求值，
 *       结果是「这一格空着」，不是「整页 500」</li>
 *   <li>结果按 {@code (taskPk, task.version, 列签名)} 缓存：任务一改版本号就变，
 *       配置一改签名就变，不需要任何显式失效调用</li>
 * </ol>
 *
 * <p>导出不查缓存（{@link #evaluate(long, boolean)} 传 {@code false}）：
 * 一次性全量导出每行只算一次，查缓存只增加哈希开销，还可能读到刚被改过的旧值。
 */
public class FormulaEvaluationService {

    private final FormulaColumnRepository columnRepository;
    private final TaskRepository taskRepository;
    private final FormulaValueCache cache;
    private final FormulaEvaluator evaluator = new FormulaEvaluator();

    public FormulaEvaluationService(FormulaColumnRepository columnRepository,
                                    TaskRepository taskRepository,
                                    FormulaValueCache cache) {
        this.columnRepository = Objects.requireNonNull(columnRepository, "columnRepository");
        this.taskRepository = Objects.requireNonNull(taskRepository, "taskRepository");
        this.cache = Objects.requireNonNull(cache, "cache");
    }

    /**
     * 对某计划的全部任务批量求值（列表页口径，走缓存）。
     *
     * @param planId 计划主键
     * @return 列定义与逐行结果
     */
    public FormulaEvaluationResult evaluate(long planId) {
        return evaluate(planId, true);
    }

    /**
     * 对某计划的全部任务批量求值。
     *
     * @param planId   计划主键
     * @param useCache 是否使用结果缓存（导出传 {@code false}）
     * @return 列定义与逐行结果
     */
    public FormulaEvaluationResult evaluate(long planId, boolean useCache) {
        List<FormulaColumn> columns = columnRepository.findFormulaColumns(planId);
        if (columns.isEmpty()) {
            return new FormulaEvaluationResult(List.of(), List.of(), 0);
        }
        Map<String, FormulaAst> asts = parse(columns);
        List<String> ordered = FormulaColumnGraph.order(asts);
        String signature = signatureOf(columns);
        List<Task> tasks = taskRepository.findByPlan(planId).stream()
            .filter(task -> !task.isDeleted())
            .toList();
        List<FormulaRow> rows = new ArrayList<>(tasks.size());
        int failedCells = 0;
        for (Task task : tasks) {
            String cacheKey = planId + ":" + task.id() + ":" + task.version() + ":" + signature;
            Map<String, BigDecimal> cached = useCache ? cache.get(cacheKey) : null;
            if (cached != null) {
                // 只有整行无失败才进缓存，所以命中缓存的行走这里必然 failures 为空
                rows.add(new FormulaRow(task.id(), task.taskId().value(), cached,
                    countMissing(columns, cached), Map.of()));
                failedCells += countMissing(columns, cached);
                continue;
            }
            CellResult result = evaluateRow(task, columns, ordered, asts);
            rows.add(new FormulaRow(task.id(), task.taskId().value(), result.values(),
                result.failed(), result.failures()));
            failedCells += result.failed();
            // 有失败格的行不进缓存：缓存只存值，命中后拿不到失败原因，
            // 会把「计算失败 + 原因」静默退化成「空值」（4.20）。失败行重算代价有界。
            if (useCache && result.failed() == 0) {
                cache.put(cacheKey, result.values());
            }
        }
        return new FormulaEvaluationResult(columns.stream().map(FormulaColumnView::of).toList(),
            rows, failedCells);
    }

    private Map<String, FormulaAst> parse(List<FormulaColumn> columns) {
        Map<String, FormulaAst> asts = new LinkedHashMap<>();
        for (FormulaColumn column : columns) {
            asts.put(column.fieldKey(), FormulaParser.parse(column.formulaExpr()));
        }
        return asts;
    }

    private CellResult evaluateRow(Task task, List<FormulaColumn> columns, List<String> ordered,
                                   Map<String, FormulaAst> asts) {
        Map<String, BigDecimal> values = new HashMap<>();
        Map<String, String> failures = new LinkedHashMap<>();
        Map<String, FormulaColumn> byKey = index(columns);
        for (String key : ordered) {
            FormulaColumn column = byKey.get(key);
            try {
                BigDecimal value = evaluator.evaluate(asts.get(key),
                    contextOf(task, values));
                values.put(key, value.setScale(column.decimals(), RoundingMode.HALF_UP));
            } catch (BusinessException ex) {
                // 单格失败：这一列在本行没有值，继续算下一列（有的列不依赖日期）。
                // 原因必须带出去（4.20），不能只留一个空值让人当 0 用。
                failures.put(key, ex.renderMessage());
            }
        }
        return new CellResult(Map.copyOf(values), failures);
    }

    /**
     * 组装一行的上下文：基础字段 + 本行已算出的公式列。
     *
     * <p>未排期任务不放日期键：放一个假日期（如 Epoch）会算出「工期 20000 天」这种
     * 看着有值其实荒谬的结果，缺少键则明确报 E30504。
     */
    private static FormulaContext contextOf(Task task, Map<String, BigDecimal> computed) {
        Map<String, BigDecimal> numbers = new HashMap<>(computed);
        numbers.put("duration_minutes", BigDecimal.valueOf(task.duration().minutes()));
        numbers.put("progress", BigDecimal.valueOf(task.progress()));
        Map<String, LocalDate> dates = new HashMap<>();
        TimeRange range = task.planTime();
        if (range != null) {
            dates.put("plan_start", LocalDate.ofInstant(range.start(),
                CalendarCalculator.DEFAULT_ZONE));
            dates.put("plan_finish", LocalDate.ofInstant(range.finish(),
                CalendarCalculator.DEFAULT_ZONE));
        }
        return new FormulaContext(numbers, dates);
    }

    private static Map<String, FormulaColumn> index(List<FormulaColumn> columns) {
        Map<String, FormulaColumn> byKey = new LinkedHashMap<>();
        for (FormulaColumn column : columns) {
            byKey.put(column.fieldKey(), column);
        }
        return byKey;
    }

    private static int countMissing(List<FormulaColumn> columns, Map<String, BigDecimal> values) {
        int missing = 0;
        for (FormulaColumn column : columns) {
            if (!values.containsKey(column.fieldKey())) {
                missing++;
            }
        }
        return missing;
    }

    /** 列签名：id + 版本号，配置或表达式一变签名就变。 */
    private static String signatureOf(List<FormulaColumn> columns) {
        StringBuilder builder = new StringBuilder();
        for (FormulaColumn column : columns) {
            builder.append(column.id()).append('@').append(column.formulaVersion()).append(';');
        }
        return Integer.toHexString(builder.toString().hashCode());
    }

    private record CellResult(Map<String, BigDecimal> values, Map<String, String> failures) {

        int failed() {
            return failures.size();
        }
    }
}