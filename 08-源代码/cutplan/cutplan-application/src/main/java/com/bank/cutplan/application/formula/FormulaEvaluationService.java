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
        Batch batch = new Batch();
        batch.children = childrenOf(tasks);
        batch.columns = columns;
        batch.ordered = ordered;
        batch.asts = asts;
        batch.planId = planId;
        batch.signature = signature;
        batch.useCache = useCache;
        // 摘要任务上存在 AGGREGATE 列时，父行的值取决于子任务（子任务一改父行就变），
        // 而缓存键只看本行版本 → 摘要行绕过缓存，宁可重算也不吐旧数字
        batch.hasAggregate = columns.stream().anyMatch(FormulaColumn::aggregatesOnSummary);
        for (Task task : tasks) {
            batch.resolve(task);
        }
        List<FormulaRow> rows = new ArrayList<>(tasks.size());
        int failedCells = 0;
        for (Task task : tasks) {
            CellResult result = batch.computed.get(task.id());
            // 缓存命中行只有值没有失败表；缺列数按签名口径从值表数出来，不能当 0
            int failed = result.failures().isEmpty()
                ? countMissing(columns, result.values()) : result.failed();
            rows.add(new FormulaRow(task.id(), task.taskId().value(), result.values(),
                failed, result.failures()));
            failedCells += failed;
        }
        return new FormulaEvaluationResult(columns.stream().map(FormulaColumnView::of).toList(),
            rows, failedCells);
    }

    /** 一批求值的上下文 + 自下而上求值（摘要任务的 AGGREGATE 列要读直接子任务的结果）。 */
    private final class Batch {

        private Map<Long, List<Task>> children;
        private final Map<Long, CellResult> computed = new HashMap<>();
        private List<FormulaColumn> columns;
        private List<String> ordered;
        private Map<String, FormulaAst> asts;
        private long planId;
        private String signature;
        private boolean useCache;
        private boolean hasAggregate;

        private CellResult resolve(Task task) {
            CellResult done = computed.get(task.id());
            if (done != null) {
                return done;
            }
            List<Task> kids = children.getOrDefault(task.id(), List.of());
            for (Task kid : kids) {
                resolve(kid);
            }
            boolean cacheable = useCache && !(task.isSummary() && hasAggregate);
            String cacheKey = planId + ":" + task.id() + ":" + task.version() + ":" + signature;
            Map<String, BigDecimal> cached = cacheable ? cache.get(cacheKey) : null;
            CellResult result;
            if (cached != null) {
                // 只有整行无失败才进缓存，命中行的 failures 必为空
                result = new CellResult(cached, Map.of());
            } else {
                List<CellResult> kidResults = new ArrayList<>(kids.size());
                for (Task kid : kids) {
                    kidResults.add(computed.get(kid.id()));
                }
                result = evaluateRow(task, columns, ordered, asts, kidResults);
                // 有失败格的行不进缓存：缓存只存值，命中后拿不到失败原因，
                // 会把「计算失败 + 原因」静默退化成「空值」（4.20）。失败行重算代价有界。
                if (cacheable && result.failed() == 0) {
                    cache.put(cacheKey, result.values());
                }
            }
            computed.put(task.id(), result);
            return result;
        }
    }

    private static Map<Long, List<Task>> childrenOf(List<Task> tasks) {
        Map<Long, List<Task>> children = new HashMap<>();
        for (Task task : tasks) {
            if (task.parentId() != null) {
                children.computeIfAbsent(task.parentId(), key -> new ArrayList<>()).add(task);
            }
        }
        return children;
    }

    private Map<String, FormulaAst> parse(List<FormulaColumn> columns) {
        Map<String, FormulaAst> asts = new LinkedHashMap<>();
        for (FormulaColumn column : columns) {
            asts.put(column.fieldKey(), FormulaParser.parse(column.formulaExpr()));
        }
        return asts;
    }

    private CellResult evaluateRow(Task task, List<FormulaColumn> columns, List<String> ordered,
                                   Map<String, FormulaAst> asts, List<CellResult> kidResults) {
        Map<String, BigDecimal> values = new HashMap<>();
        Map<String, String> failures = new LinkedHashMap<>();
        Map<String, FormulaColumn> byKey = index(columns);
        for (String key : ordered) {
            FormulaColumn column = byKey.get(key);
            if (task.isSummary() && column.aggregatesOnSummary()) {
                evaluateAggregate(column, kidResults, values, failures);
                continue;
            }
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
     * 摘要任务按子任务聚合：直接子任务在该列上的值 → 按列配置的聚合方式汇总。
     *
     * <p>任一子任务该列失败就把父格标失败，不汇总剩下几条：少算一条的合计
     * 看起来完全正常，是最典型的「照假数字决策」。
     */
    private static void evaluateAggregate(FormulaColumn column, List<CellResult> kidResults,
                                          Map<String, BigDecimal> values,
                                          Map<String, String> failures) {
        String key = column.fieldKey();
        List<BigDecimal> samples = new ArrayList<>();
        String firstReason = null;
        int failed = 0;
        for (CellResult kid : kidResults) {
            String reason = kid.failures().get(key);
            if (reason != null) {
                failed++;
                if (firstReason == null) {
                    firstReason = reason;
                }
                continue;
            }
            BigDecimal kidValue = kid.values().get(key);
            if (kidValue == null) {
                // 无值且无失败说明数据本身缺列：当 0 参与合计会得出偏小的假总额
                failures.put(key, "子任务缺少列值：" + key);
                return;
            }
            samples.add(kidValue);
        }
        if (failed > 0) {
            failures.put(key, "子任务计算失败 " + failed + " 个：" + firstReason);
            return;
        }
        FormulaAggregator.Summary summary = FormulaAggregator.summarize(
            column.summaryAggregation(), samples, 0, column.decimals());
        if (summary.value() == null) {
            failures.put(key, "摘要任务没有可聚合的子任务值");
            return;
        }
        values.put(key, summary.value());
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