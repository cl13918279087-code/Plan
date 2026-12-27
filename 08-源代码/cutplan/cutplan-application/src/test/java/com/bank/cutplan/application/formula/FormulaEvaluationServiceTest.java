package com.bank.cutplan.application.formula;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bank.cutplan.formula.domain.model.AggregationFunction;
import com.bank.cutplan.formula.domain.model.FormulaColumn;
import com.bank.cutplan.formula.domain.model.SummaryRule;
import com.bank.cutplan.formula.domain.repository.FormulaColumnRepository;
import com.bank.cutplan.task.domain.model.ChangeCause;
import com.bank.cutplan.task.domain.model.Duration;
import com.bank.cutplan.task.domain.model.DurationUnit;
import com.bank.cutplan.task.domain.model.Task;
import com.bank.cutplan.task.domain.model.TaskId;
import com.bank.cutplan.task.domain.model.TaskStatus;
import com.bank.cutplan.task.domain.model.TimeRange;
import com.bank.cutplan.task.domain.model.WbsCode;
import com.bank.cutplan.task.domain.repository.InMemoryTaskRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 批量求值服务测试（T-S5-02）。
 *
 * <p>覆盖四件事：基础字段参与运算、列间引用按拓扑序、日期列对未排期任务只丢一格、
 * 以及缓存键里的任务版本 / 列版本能让旧值自然失效。
 */
class FormulaEvaluationServiceTest {

    private static final long PLAN_ID = 3L;

    private InMemoryTaskRepository taskRepository;
    private InMemoryColumns columns;
    private FormulaValueCache cache;
    private FormulaEvaluationService service;

    @BeforeEach
    void setUp() {
        taskRepository = new InMemoryTaskRepository();
        columns = new InMemoryColumns();
        cache = new FormulaValueCache();
        service = new FormulaEvaluationService(columns, taskRepository, cache);
    }

    @Test
    @DisplayName("基础字段 + 列间引用：按依赖顺序算对")
    void evaluatesDependentColumns() {
        columns.set(List.of(column("hours", "{duration_minutes} / 60", 2),
            column("double_hours", "{hours} * 2", 2)));
        long pk = saveTask("000001", 90, true);

        FormulaEvaluationResult result = service.evaluate(PLAN_ID);

        assertEquals(1, result.rows().size());
        FormulaRow row = result.rows().get(0);
        assertEquals(pk, row.taskPk());
        assertEquals(new BigDecimal("1.50"), row.values().get("hours"));
        assertEquals(new BigDecimal("3.00"), row.values().get("double_hours"));
        assertEquals(0, result.failedCells());
    }

    @Test
    @DisplayName("未排期任务：日期列只丢一格，工期列照常算")
    void unscheduledTaskOnlyLosesDateCells() {
        columns.set(List.of(column("days", "DAYS({plan_start},{plan_finish})", 0),
            column("hours", "{duration_minutes} / 60", 1)));
        saveTask("000001", 120, false);

        FormulaEvaluationResult result = service.evaluate(PLAN_ID);

        FormulaRow row = result.rows().get(0);
        assertFalse(row.values().containsKey("days"));
        assertEquals(new BigDecimal("2.0"), row.values().get("hours"));
        assertEquals(1, row.failedCols());
        assertEquals(1, result.failedCells());
        assertEquals("公式引用了不存在的字段：plan_start",
            row.failures().get("days"));
        assertFalse(row.failures().containsKey("hours"));
    }

    @Test
    @DisplayName("有失败格的行不进缓存：第二次仍带回失败原因，不退化成空值")
    void failedRowIsNotCachedSoReasonSurvives() {
        columns.set(List.of(column("days", "DAYS({plan_start},{plan_finish})", 0),
            column("ratio", "1 / ({duration_minutes} - {duration_minutes})", 2)));
        saveTask("000001", 120, false);

        FormulaEvaluationResult first = service.evaluate(PLAN_ID);
        FormulaEvaluationResult second = service.evaluate(PLAN_ID);

        assertEquals(0, cache.size());
        assertEquals(2, first.failedCells());
        assertEquals(first.rows().get(0).failures(), second.rows().get(0).failures());
        assertEquals("公式表达式语法错误：除数为 0",
            second.rows().get(0).failures().get("ratio"));
    }

    @Test
    @DisplayName("小数为 0 时按 HALF_UP 取整")
    void roundsHalfUp() {
        columns.set(List.of(column("rounded", "{duration_minutes} / 60", 0)));
        saveTask("000001", 90, true);

        FormulaRow row = service.evaluate(PLAN_ID).rows().get(0);

        assertEquals(new BigDecimal("2"), row.values().get("rounded"));
    }

    @Test
    @DisplayName("缓存命中：第二次求值得到同一结果且缓存只有一条")
    void usesCacheOnSecondCall() {
        columns.set(List.of(column("hours", "{duration_minutes} / 60", 2)));
        saveTask("000001", 60, true);

        FormulaEvaluationResult first = service.evaluate(PLAN_ID);
        FormulaEvaluationResult second = service.evaluate(PLAN_ID);

        assertEquals(first.rows().get(0).values(), second.rows().get(0).values());
        assertEquals(1, cache.size());
    }

    @Test
    @DisplayName("任务版本变化后缓存键失效，拿到新值")
    void taskVersionInvalidatesCache() {
        columns.set(List.of(column("hours", "{duration_minutes} / 60", 2)));
        long pk = saveTask("000001", 60, true);
        assertEquals(new BigDecimal("1.00"),
            service.evaluate(PLAN_ID).rows().get(0).values().get("hours"));

        Task task = taskRepository.findById(pk).orElseThrow();
        task.changeDuration(Duration.of(120, DurationUnit.MINUTE), DurationUnit.MINUTE);
        // 版本号由持久化层乐观锁推进，内存仓储不模拟，故手工推一版来验证缓存键
        task.restoreIdentity(pk, task.version() + 1);
        taskRepository.save(task);

        assertEquals(new BigDecimal("2.00"),
            service.evaluate(PLAN_ID).rows().get(0).values().get("hours"));
    }

    @Test
    @DisplayName("没有公式列时不读任务表")
    void noColumnsMeansEmptyResult() {
        saveTask("000001", 60, true);

        FormulaEvaluationResult result = service.evaluate(PLAN_ID);

        assertTrue(result.columns().isEmpty());
        assertTrue(result.rows().isEmpty());
    }

    @Test
    @DisplayName("摘要列 AGGREGATE：嵌套摘要逐层聚合，孙任务只经子摘要计一次")
    void aggregateColumnSumsDirectChildrenOnly() {
        columns.set(List.of(aggregateColumn("hours", "{duration_minutes} / 60",
            AggregationFunction.SUM, 2)));
        long parent = saveTask("000001", 0, true);
        long childA = saveTask("000002", 60, false);
        long childB = saveTask("000003", 120, false);
        long grandChild = saveTask("000004", 600, false);
        attach(childA, parent);
        attach(childB, parent);
        attach(grandChild, childA);

        FormulaEvaluationResult result = service.evaluate(PLAN_ID);

        // childA 自身也是摘要：先聚合孙任务 10h，父行 = childA(10) + childB(2)，不是 1+2+10
        assertEquals(new BigDecimal("12.00"), valueOf(result, parent, "hours"));
        assertEquals(new BigDecimal("10.00"), valueOf(result, childA, "hours"));
        assertEquals(new BigDecimal("2.00"), valueOf(result, childB, "hours"));
        assertEquals(0, result.failedCells());
    }

    @Test
    @DisplayName("摘要列 AGGREGATE COUNT：基数是整数，不按小数位补零")
    void aggregateCountKeepsIntegerScale() {
        columns.set(List.of(aggregateColumn("kids", "1", AggregationFunction.COUNT, 2)));
        long parent = saveTask("000001", 0, true);
        attach(saveTask("000002", 10, false), parent);
        attach(saveTask("000003", 10, false), parent);

        FormulaEvaluationResult result = service.evaluate(PLAN_ID);

        assertEquals(new BigDecimal("2"), valueOf(result, parent, "kids"));
    }

    @Test
    @DisplayName("摘要列 AGGREGATE：子任务该列失败则父格失败并带原因，不给部分合计")
    void aggregateChildFailureFailsParentCell() {
        columns.set(List.of(aggregateColumn("hours", "{duration_minutes} / {missing_field}",
            AggregationFunction.SUM, 2)));
        long parent = saveTask("000001", 0, true);
        attach(saveTask("000002", 60, false), parent);

        FormulaEvaluationResult result = service.evaluate(PLAN_ID);

        FormulaRow parentRow = rowOf(result, parent);
        assertFalse(parentRow.values().containsKey("hours"));
        assertTrue(parentRow.failures().get("hours").startsWith("子任务计算失败 1 个："),
            parentRow.failures().get("hours"));
    }

    @Test
    @DisplayName("摘要列 AGGREGATE 且无子任务：明确失败，不返回 0")
    void aggregateWithoutChildrenFails() {
        columns.set(List.of(aggregateColumn("hours", "{duration_minutes} / 60",
            AggregationFunction.SUM, 2)));
        long parent = saveTask("000001", 0, true);
        markSummary(parent);

        FormulaRow row = rowOf(service.evaluate(PLAN_ID), parent);

        assertEquals("摘要任务没有可聚合的子任务值", row.failures().get("hours"));
        assertFalse(row.values().containsKey("hours"));
    }

    @Test
    @DisplayName("摘要列 SELF：即使有子任务也按自身字段算")
    void selfRuleIgnoresChildren() {
        columns.set(List.of(aggregateColumn("hours", "{duration_minutes} / 60",
            SummaryRule.SELF, AggregationFunction.SUM, 2)));
        long parent = saveTask("000001", 30, true);
        attach(saveTask("000002", 60, false), parent);

        FormulaEvaluationResult result = service.evaluate(PLAN_ID);

        assertEquals(new BigDecimal("0.50"), valueOf(result, parent, "hours"));
    }

    @Test
    @DisplayName("摘要 AGGREGATE 行不进缓存：子任务改了父行跟着变")
    void aggregateRowBypassesCache() {
        columns.set(List.of(aggregateColumn("hours", "{duration_minutes} / 60",
            AggregationFunction.SUM, 2)));
        long parent = saveTask("000001", 0, true);
        long child = saveTask("000002", 60, false);
        attach(child, parent);
        assertEquals(new BigDecimal("1.00"),
            valueOf(service.evaluate(PLAN_ID), parent, "hours"));

        Task task = taskRepository.findById(child).orElseThrow();
        task.changeDuration(Duration.of(120, DurationUnit.MINUTE), DurationUnit.MINUTE);
        task.restoreIdentity(child, task.version() + 1);
        taskRepository.save(task);

        // 父行版本没变：若摘要行进了缓存会继续吐 1.00
        assertEquals(new BigDecimal("2.00"),
            valueOf(service.evaluate(PLAN_ID), parent, "hours"));
        // 缓存里只有子行两个版本（v1/v2），摘要行从不入缓存
        assertEquals(2, cache.size());
    }

    private static BigDecimal valueOf(FormulaEvaluationResult result, long taskPk, String key) {
        return rowOf(result, taskPk).values().get(key);
    }

    private static FormulaRow rowOf(FormulaEvaluationResult result, long taskPk) {
        return result.rows().stream().filter(row -> row.taskPk() == taskPk)
            .findFirst().orElseThrow();
    }

    private void attach(long childPk, long parentPk) {
        Task child = taskRepository.findById(childPk).orElseThrow();
        child.moveTo(parentPk, PLAN_ID, WbsCode.of("1.1"), 1);
        child.restoreIdentity(childPk, child.version() + 1);
        taskRepository.save(child);
        markSummary(parentPk);
    }

    private void markSummary(long parentPk) {
        Task parent = taskRepository.findById(parentPk).orElseThrow();
        parent.markSummary(true);
        parent.restoreIdentity(parentPk, parent.version() + 1);
        taskRepository.save(parent);
    }

    private static FormulaColumn aggregateColumn(String key, String expr,
                                                 AggregationFunction function, int decimals) {
        return aggregateColumn(key, expr, SummaryRule.AGGREGATE, function, decimals);
    }

    private static FormulaColumn aggregateColumn(String key, String expr, SummaryRule rule,
                                                 AggregationFunction function, int decimals) {
        return new FormulaColumn(null, PLAN_ID, key, key, expr, decimals, 0, 1, rule, function);
    }

    private long saveTask(String taskId, int minutes, boolean scheduled) {
        Task task = Task.create(PLAN_ID, TaskId.of(taskId), "任务" + taskId, null,
            WbsCode.of("1"), 1);
        task.changeDuration(Duration.of(minutes, DurationUnit.MINUTE), DurationUnit.MINUTE);
        if (scheduled) {
            task.applySchedule(TimeRange.of(Instant.parse("2026-12-14T01:00:00Z"),
                Instant.parse("2026-12-14T03:00:00Z")), ChangeCause.MANUAL);
        }
        task.changeStatus(TaskStatus.NOT_STARTED, 40);
        return taskRepository.save(task);
    }

    private static FormulaColumn column(String key, String expr, int decimals) {
        return new FormulaColumn(null, PLAN_ID, key, key, expr, decimals, 0, 1, null, null);
    }

    /** 可统计读取次数的公式列仓储。 */
    private static final class InMemoryColumns implements FormulaColumnRepository {

        private List<FormulaColumn> current = new ArrayList<>();
        private long reads;

        void set(List<FormulaColumn> columns) {
            List<FormulaColumn> withIds = new ArrayList<>();
            int sort = 0;
            for (FormulaColumn column : columns) {
                withIds.add(new FormulaColumn((long) (sort + 1), PLAN_ID, column.fieldKey(),
                    column.fieldName(), column.formulaExpr(), column.decimals(), sort++, 1,
                    column.summaryRule(), column.summaryAggregation()));
            }
            this.current = withIds;
        }

        long reads() {
            return reads;
        }

        @Override
        public List<FormulaColumn> findFormulaColumns(long planId) {
            reads++;
            return List.copyOf(current);
        }

        @Override
        public List<FormulaColumn> replaceFormulaColumns(long planId, List<FormulaColumn> columns,
                                                         long operatorId) {
            set(columns);
            return List.copyOf(current);
        }
    }
}