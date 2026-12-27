package com.bank.cutplan.application.formula;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.formula.domain.repository.FormulaColumnRepository;
import com.bank.cutplan.task.domain.repository.TaskRepository;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 汇总行服务测试（4.20）。
 *
 * <p>钉住三条静默错：范围不显式时必须报错而不是默认全部；VISIBLE 只在给定任务里聚合；
 * 失败格不计入基数也不当 0 参与平均。
 */
class FormulaAggregateServiceTest {

    private static final long PLAN_ID = 7L;

    private StubEvaluationService evaluationService;
    private FormulaAggregateService service;

    @BeforeEach
    void setUp() {
        evaluationService = new StubEvaluationService(result());
        service = new FormulaAggregateService(evaluationService);
    }

    @Test
    @DisplayName("ALL 范围：默认每列 SUM，基数与失败数分别回传")
    void sumsAllTasksByDefault() {
        FormulaAggregateService.AggregateResult result =
            service.summarize(PLAN_ID, "ALL", null, null);

        assertEquals("ALL", result.scope());
        assertEquals(3, result.totalRows());
        assertEquals(2, result.columns().size());
        FormulaAggregateService.ColumnSummary a = result.columns().get(0);
        assertEquals("c_a", a.fieldKey());
        assertEquals("SUM", a.function());
        assertEquals(new BigDecimal("30.00"), a.value());
        assertEquals(2, a.counted());
        assertEquals(1, a.failed());
        assertEquals(3, a.total());
        assertEquals(new BigDecimal("6"), result.columns().get(1).value());
    }

    @Test
    @DisplayName("VISIBLE 范围：只聚合给定任务，totalRows 同步变成可见行数")
    void aggregatesVisibleTasksOnly() {
        FormulaAggregateService.AggregateResult result =
            service.summarize(PLAN_ID, "visible", List.of(12L), Map.of("c_a", "avg"));

        assertEquals("VISIBLE", result.scope());
        assertEquals(1, result.totalRows());
        assertEquals(1, result.columns().size());
        FormulaAggregateService.ColumnSummary a = result.columns().get(0);
        assertEquals("AVG", a.function());
        assertEquals(new BigDecimal("20.00"), a.value());
        assertEquals(1, a.counted());
        assertEquals(0, a.failed());
    }

    @Test
    @DisplayName("VISIBLE 范围：可见列表里的陌生主键被忽略，空交集时值为 null 不是 0")
    void ignoresUnknownVisibleTasks() {
        FormulaAggregateService.AggregateResult result =
            service.summarize(PLAN_ID, "VISIBLE", List.of(99L), Map.of("c_a", "SUM"));

        assertEquals(0, result.totalRows());
        assertNull(result.columns().get(0).value());
        assertEquals(0, result.columns().get(0).counted());
    }

    @Test
    @DisplayName("VISIBLE 空列表是合法显式范围（零行），与「没传」不同")
    void emptyVisibleListIsExplicitZero() {
        FormulaAggregateService.AggregateResult result =
            service.summarize(PLAN_ID, "VISIBLE", List.of(), Map.of("c_a", "COUNT"));

        assertEquals(0, result.totalRows());
        assertEquals(BigDecimal.ZERO, result.columns().get(0).value());
    }

    @Test
    @DisplayName("范围必须显式：空/未知 scope、VISIBLE 缺列表、列表含空值都抛 E10001")
    void requiresExplicitScope() {
        assertEquals(ErrorCode.E10001, assertThrows(BusinessException.class,
            () -> service.summarize(PLAN_ID, null, null, null)).code());
        assertEquals(ErrorCode.E10001, assertThrows(BusinessException.class,
            () -> service.summarize(PLAN_ID, " ", null, null)).code());
        assertEquals(ErrorCode.E10001, assertThrows(BusinessException.class,
            () -> service.summarize(PLAN_ID, "SOME", null, null)).code());
        assertEquals(ErrorCode.E10001, assertThrows(BusinessException.class,
            () -> service.summarize(PLAN_ID, "VISIBLE", null, null)).code());
        assertTrue(assertThrows(BusinessException.class,
            () -> service.summarize(PLAN_ID, "VISIBLE", Arrays.asList(1L, null), null))
            .renderMessage().contains("空值"));
    }

    @Test
    @DisplayName("显式聚合方式：只返回指定列；未知列键与未知方式都抛 E10001")
    void validatesAggregationSpec() {
        FormulaAggregateService.AggregateResult result =
            service.summarize(PLAN_ID, "ALL", null, Map.of("c_b", "COUNT"));

        assertEquals(1, result.columns().size());
        assertEquals("c_b", result.columns().get(0).fieldKey());
        assertEquals(new BigDecimal("2"), result.columns().get(0).value());
        assertEquals(ErrorCode.E10001, assertThrows(BusinessException.class,
            () -> service.summarize(PLAN_ID, "ALL", null, Map.of("nope", "SUM"))).code());
        assertEquals(ErrorCode.E10001, assertThrows(BusinessException.class,
            () -> service.summarize(PLAN_ID, "ALL", null, Map.of("c_a", "MEDIAN"))).code());
    }

    @Test
    @DisplayName("整列失败：聚合值为 null 且 failed=total，绝不静默返回 0")
    void allFailedColumnYieldsNull() {
        evaluationService.result = new FormulaEvaluationResult(
            List.of(view("c_x", 2)), List.of(
                new FormulaRow(11L, "000001", Map.of(), 1, Map.of("c_x", "失败")),
                new FormulaRow(12L, "000002", Map.of(), 1, Map.of("c_x", "失败"))), 2);

        FormulaAggregateService.AggregateResult result =
            service.summarize(PLAN_ID, "ALL", null, null);

        FormulaAggregateService.ColumnSummary x = result.columns().get(0);
        assertNull(x.value());
        assertEquals(0, x.counted());
        assertEquals(2, x.failed());
        assertEquals(2, x.total());
    }

    /** 求值服务替身：application 模块测试无 mockito，只覆盖 evaluate 两个入口。 */
    private static final class StubEvaluationService extends FormulaEvaluationService {

        private FormulaEvaluationResult result;

        StubEvaluationService(FormulaEvaluationResult result) {
            super(new FormulaColumnRepository() {
                @Override
                public List<com.bank.cutplan.formula.domain.model.FormulaColumn>
                    findFormulaColumns(long planId) {
                    return List.of();
                }

                @Override
                public List<com.bank.cutplan.formula.domain.model.FormulaColumn>
                    replaceFormulaColumns(long planId,
                        List<com.bank.cutplan.formula.domain.model.FormulaColumn> columns,
                        long operatorId) {
                    return List.of();
                }
            }, (TaskRepository) Proxy.newProxyInstance(
                    FormulaAggregateServiceTest.class.getClassLoader(),
                    new Class<?>[] {TaskRepository.class}, (proxy, method, args) -> null),
                new FormulaValueCache());
            this.result = result;
        }

        @Override
        public FormulaEvaluationResult evaluate(long planId) {
            return result;
        }

        @Override
        public FormulaEvaluationResult evaluate(long planId, boolean useCache) {
            return result;
        }
    }

    private static FormulaColumnView view(String key, int decimals) {
        return new FormulaColumnView(1L, key, "列" + key, "{" + key + "}", decimals, 0, 1);
    }

    private static FormulaEvaluationResult result() {
        Map<String, BigDecimal> row1 = new LinkedHashMap<>();
        row1.put("c_a", new BigDecimal("10.00"));
        row1.put("c_b", new BigDecimal("2"));
        Map<String, BigDecimal> row2 = new LinkedHashMap<>();
        row2.put("c_a", new BigDecimal("20.00"));
        row2.put("c_b", new BigDecimal("4"));
        return new FormulaEvaluationResult(
            List.of(new FormulaColumnView(1L, "c_a", "列A", "{duration_minutes}", 2, 0, 1),
                new FormulaColumnView(2L, "c_b", "列B", "{duration_minutes} / 2", 0, 1, 1)),
            List.of(new FormulaRow(11L, "000001", row1, 0, Map.of()),
                new FormulaRow(12L, "000002", row2, 0, Map.of()),
                new FormulaRow(13L, "000003", Map.of(), 2,
                    Map.of("c_a", "公式引用了不存在的字段：plan_start",
                        "c_b", "公式引用了不存在的字段：plan_start"))),
            2);
    }
}
