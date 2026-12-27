package com.bank.cutplan.application.formula;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bank.cutplan.formula.domain.model.AggregationFunction;
import com.bank.cutplan.formula.domain.model.FormulaColumn;
import com.bank.cutplan.formula.domain.model.SummaryRule;
import com.bank.cutplan.formula.domain.repository.FormulaColumnRepository;
import com.bank.cutplan.plan.domain.Plan;
import com.bank.cutplan.plan.domain.PlanStatus;
import com.bank.cutplan.plan.domain.repository.PlanRepository;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.task.domain.model.TimeRange;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 公式列配置服务测试（T-S5-02）。
 *
 * <p>重点验证「保存期四类校验」的报错码与顺序，以及性能告警只告警不阻断。
 * 仓储用内存假实现：这里考的是用例层规则，真库语义归 IT。
 */
class FormulaColumnServiceTest {

    private static final long PLAN_ID = 7L;
    private static final long OPERATOR = 101L;

    private InMemoryFormulaColumnRepository repository;
    private Plan plan;
    private FormulaColumnService service;

    @BeforeEach
    void setUp() {
        repository = new InMemoryFormulaColumnRepository();
        plan = Plan.create("P-001", "批次计划", "B-2026", window(), 1L);
        plan.restoreIdentity(PLAN_ID, PlanStatus.DRAFT, 0L);
        PlanRepository planRepository = new PlanRepository() {
            @Override
            public Optional<Plan> findById(Long planPk) {
                return planPk == PLAN_ID ? Optional.of(plan) : Optional.empty();
            }
        };
        service = new FormulaColumnService(repository, planRepository);
    }

    @Test
    @DisplayName("查询公式列：按仓储顺序返回视图；列数不能凭空少（少一列前端就不显示，用户以为配丢了）")
    void listReturnsViewsInOrder() {
        service.save(PLAN_ID, List.of(command("c1", "预算(元)", "1+1", 0),
            command("c2", "占比%", "2+2", 2)), OPERATOR);

        List<FormulaColumnView> views = service.list(PLAN_ID);

        assertThat(views).extracting(FormulaColumnView::fieldKey).containsExactly("c1", "c2");
        assertThat(views).extracting(FormulaColumnView::fieldName)
            .containsExactly("预算(元)", "占比%");
        assertThat(views).extracting(FormulaColumnView::decimals).containsExactly(0, 2);
    }

    @Test
    @DisplayName("查询公式列：计划不存在报 E20002，不能返回空列表（空列表会被前端当成「没配过」）")
    void listRejectsUnknownPlan() {
        assertThatThrownBy(() -> service.list(999L))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E20002);
    }

    @Test
    @DisplayName("保存合法配置：顺序按下标重排，无告警")
    void savesValidColumns() {
        FormulaColumnSaveResult result = service.save(PLAN_ID, List.of(
            command("total", "总工期", "{duration_minutes} + 60", 0),
            command("double_total", "双倍总工期", "{total} * 2", 0)), OPERATOR);

        assertEquals(2, result.columns().size());
        assertEquals("total", result.columns().get(0).fieldKey());
        assertEquals(0, result.columns().get(0).sortNo());
        assertEquals(1, result.columns().get(1).sortNo());
        assertNull(result.warning());
    }

    @Test
    @DisplayName("超过 10 列只告警不阻断")
    void warnsButDoesNotBlockOverTenColumns() {
        List<FormulaColumnCommand> commands = new ArrayList<>();
        for (int i = 0; i < 11; i++) {
            commands.add(command("c" + i, "列" + i, "1", 0));
        }
        FormulaColumnSaveResult result = service.save(PLAN_ID, commands, OPERATOR);

        assertEquals(11, result.columns().size());
        assertNotNull(result.warning());
        assertTrue(result.warning().contains("10"));
    }

    @Test
    @DisplayName("列键格式非法 → E10001")
    void rejectsInvalidKey() {
        BusinessException ex = assertThrows(BusinessException.class,
            () -> service.save(PLAN_ID, List.of(command("Bad-Key", "标题", "1", 0)), OPERATOR));
        assertEquals("E10001", ex.code().name());
    }

    @Test
    @DisplayName("列键重复 → E10001")
    void rejectsDuplicateKey() {
        BusinessException ex = assertThrows(BusinessException.class,
            () -> service.save(PLAN_ID, List.of(command("dup", "甲", "1", 0),
                command("dup", "乙", "2", 0)), OPERATOR));
        assertEquals("E10001", ex.code().name());
    }

    @Test
    @DisplayName("语法错误 → E30502")
    void rejectsBadSyntax() {
        BusinessException ex = assertThrows(BusinessException.class,
            () -> service.save(PLAN_ID, List.of(command("bad", "坏公式", "1 + ", 0)), OPERATOR));
        assertEquals("E30502", ex.code().name());
    }

    @Test
    @DisplayName("引用未声明字段 → E30504")
    void rejectsUnknownField() {
        BusinessException ex = assertThrows(BusinessException.class,
            () -> service.save(PLAN_ID, List.of(command("x", "未知", "{nope} + 1", 0)), OPERATOR));
        assertEquals("E30504", ex.code().name());
        assertTrue(String.valueOf(ex.args()[0]).contains("nope"));
    }

    @Test
    @DisplayName("列间成环 → E30503，且报出环上的列名")
    void rejectsCycle() {
        BusinessException ex = assertThrows(BusinessException.class,
            () -> service.save(PLAN_ID, List.of(
                command("a", "甲", "{b} + 1", 0),
                command("b", "乙", "{a} + 1", 0)), OPERATOR));
        assertEquals("E30503", ex.code().name());
        String detail = String.valueOf(ex.args()[0]);
        assertTrue(detail.contains("a") && detail.contains("b"));
    }

    @Test
    @DisplayName("计划不存在 → E20002")
    void rejectsMissingPlan() {
        BusinessException ex = assertThrows(BusinessException.class,
            () -> service.save(999L, List.of(command("a", "甲", "1", 0)), OPERATOR));
        assertEquals("E20002", ex.code().name());
    }

    @Test
    @DisplayName("计划已归档 → 不允许修改公式列")
    void rejectsArchivedPlan() {
        plan.restoreIdentity(PLAN_ID, PlanStatus.ARCHIVED, 1L);
        BusinessException ex = assertThrows(BusinessException.class,
            () -> service.save(PLAN_ID, List.of(command("a", "甲", "1", 0)), OPERATOR));
        assertEquals("E10001", ex.code().name());
    }

    @Test
    @DisplayName("空列表等价于清空全部公式列")
    void emptyListClearsAll() {
        service.save(PLAN_ID, List.of(command("a", "甲", "1", 0)), OPERATOR);
        FormulaColumnSaveResult result = service.save(PLAN_ID, List.of(), OPERATOR);
        assertTrue(result.columns().isEmpty());
    }

    @Test
    @DisplayName("摘要取值规则逐列保存：AGGREGATE 列透出规则与聚合方式，未填的列回落 SELF+SUM")
    void savesSummaryRulePerColumn() {
        service.save(PLAN_ID, List.of(
            new FormulaColumnCommand("agg", "聚合列", "1+1", 2, "aggregate", "avg"),
            command("own", "自身列", "2+2", 0)), OPERATOR);

        List<FormulaColumnView> views = service.list(PLAN_ID);

        assertThat(views.get(0).summaryRule()).isEqualTo(SummaryRule.AGGREGATE);
        assertThat(views.get(0).summaryAggregation()).isEqualTo(AggregationFunction.AVG);
        assertThat(views.get(1).summaryRule()).isEqualTo(SummaryRule.SELF);
        assertThat(views.get(1).summaryAggregation()).isEqualTo(AggregationFunction.SUM);
    }

    @Test
    @DisplayName("摘要取值规则非法值报 E10001，不静默回落成 SELF")
    void rejectsInvalidSummaryRule() {
        assertThatThrownBy(() -> service.save(PLAN_ID, List.of(
            new FormulaColumnCommand("agg", "聚合列", "1+1", 0, "SUM", null)), OPERATOR))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E10001);
        assertThat(repository.findFormulaColumns(PLAN_ID)).isEmpty();
    }

    @Test
    @DisplayName("摘要聚合方式非法值报 E10001，不静默回落成 SUM")
    void rejectsInvalidSummaryAggregation() {
        assertThatThrownBy(() -> service.save(PLAN_ID, List.of(
            new FormulaColumnCommand("agg", "聚合列", "1+1", 0, "AGGREGATE", "MEDIAN")), OPERATOR))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("code", ErrorCode.E10001);
    }

    private static FormulaColumnCommand command(String key, String name, String expr, int decimals) {
        return new FormulaColumnCommand(key, name, expr, decimals);
    }

    private static TimeRange window() {
        return TimeRange.of(Instant.parse("2026-12-20T00:00:00Z"),
            Instant.parse("2026-12-21T00:00:00Z"));
    }

    /** 内存版公式列仓储：只保留「整表替换」语义。 */
    private static final class InMemoryFormulaColumnRepository implements FormulaColumnRepository {

        private final Map<String, FormulaColumn> store = new LinkedHashMap<>();
        private long seq = 0;

        @Override
        public List<FormulaColumn> findFormulaColumns(long planId) {
            return List.copyOf(store.values());
        }

        @Override
        public List<FormulaColumn> replaceFormulaColumns(long planId, List<FormulaColumn> columns,
                                                         long operatorId) {
            Map<String, FormulaColumn> next = new LinkedHashMap<>();
            for (int i = 0; i < columns.size(); i++) {
                FormulaColumn old = store.get(columns.get(i).fieldKey());
                long id = old == null ? ++seq : old.id();
                int version = old == null ? 1 : old.formulaVersion();
                next.put(columns.get(i).fieldKey(), new FormulaColumn(id, planId,
                    columns.get(i).fieldKey(), columns.get(i).fieldName(),
                    columns.get(i).formulaExpr(), columns.get(i).decimals(), i, version,
                    columns.get(i).summaryRule(), columns.get(i).summaryAggregation()));
            }
            store.clear();
            store.putAll(next);
            return List.copyOf(store.values());
        }
    }
}