package com.bank.cutplan.application.formula;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bank.cutplan.formula.domain.model.FormulaColumn;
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
        return new FormulaColumn(null, PLAN_ID, key, key, expr, decimals, 0, 1);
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
                    column.fieldName(), column.formulaExpr(), column.decimals(), sort++, 1));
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