package com.bank.cutplan.formula.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.formula.domain.model.FormulaAst;
import com.bank.cutplan.formula.domain.model.FormulaContext;
import com.bank.cutplan.formula.domain.service.FormulaColumnGraph;
import com.bank.cutplan.formula.domain.service.FormulaEvaluator;
import com.bank.cutplan.formula.domain.service.FormulaParser;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 公式引擎：解析、求值、环检测（T-S5-02）。
 */
class FormulaEngineTest {

    private final FormulaEvaluator evaluator = new FormulaEvaluator();

    private static FormulaContext ctx(Map<String, BigDecimal> numbers) {
        return new FormulaContext(numbers, Map.of());
    }

    private static BigDecimal eval(String expression, FormulaContext context) {
        return new FormulaEvaluator().evaluate(FormulaParser.parse(expression), context);
    }

    private static ErrorCode codeOf(Throwable error) {
        return ((BusinessException) error).code();
    }

    @Test
    @DisplayName("先乘除后加减，括号优先")
    void respectsPrecedence() {
        assertThat(eval("1 + 2 * 3", ctx(Map.of()))).isEqualByComparingTo("7");
        assertThat(eval("(1 + 2) * 3", ctx(Map.of()))).isEqualByComparingTo("9");
        assertThat(eval("10 - 2 - 3", ctx(Map.of()))).isEqualByComparingTo("5");
    }

    @Test
    @DisplayName("一元负号与字段引用")
    void handlesUnaryAndFields() {
        assertThat(eval("-3 + 1", ctx(Map.of()))).isEqualByComparingTo("-2");
        assertThat(eval("{工时} * 2", ctx(Map.of("工时", new BigDecimal("30")))))
            .isEqualByComparingTo("60");
    }

    @Test
    @DisplayName("除法保留 4 位，未到列精度前不丢精度")
    void dividesWithScale() {
        assertThat(eval("{a}/{b}", ctx(Map.of("a", BigDecimal.ONE, "b", new BigDecimal("3")))))
            .isEqualByComparingTo("0.3333");
    }

    @Test
    @DisplayName("除零与缺失字段各自报明确错误")
    void reportsDivideByZeroAndMissingField() {
        assertThatThrownBy(() -> eval("{a}/{b}",
            ctx(Map.of("a", BigDecimal.ONE, "b", BigDecimal.ZERO))))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.E30502));
        assertThatThrownBy(() -> eval("{不存在的列} + 1", ctx(Map.of())))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.E30504));
    }

    @Test
    @DisplayName("语法错误在解析期就抛出，带出错位置")
    void rejectsMalformedExpression() {
        assertThatThrownBy(() -> FormulaParser.parse("1 +"))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.E30502));
        assertThatThrownBy(() -> FormulaParser.parse("   "))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("公式表达式语法错误");
        // 未知函数属于「语法对、语义不对」，解析期允许通过，求值期才拒
        assertThatThrownBy(() -> eval("FOO(1)", ctx(Map.of())))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> assertThat(String.valueOf(((BusinessException) e).args()[0]))
                .contains("不支持的函数"));
    }

    @Test
    @DisplayName("聚合函数按参数列表归约")
    void aggregatesArgs() {
        FormulaContext context = ctx(Map.of("a", new BigDecimal("10"),
            "b", new BigDecimal("20"), "c", new BigDecimal("40")));
        assertThat(eval("SUM({a}, {b}, {c})", context)).isEqualByComparingTo("70");
        assertThat(eval("AVG({a}, {b}, {c})", context)).isEqualByComparingTo("23.3333");
        assertThat(eval("MIN({a}, {b}, {c})", context)).isEqualByComparingTo("10");
        assertThat(eval("MAX({a}, {b}, {c})", context)).isEqualByComparingTo("40");
    }

    @Test
    @DisplayName("ROUND 按指定位数四舍五入")
    void roundsToScale() {
        assertThat(eval("ROUND({a} / 3, 2)", ctx(Map.of("a", BigDecimal.ONE))))
            .isEqualByComparingTo("0.33");
        assertThat(eval("ROUND({a} / 3, 0)", ctx(Map.of("a", BigDecimal.ONE))))
            .isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("IF 只求值命中的分支：防除零写法不能先崩一次")
    void evaluatesIfLazily() {
        FormulaContext context = ctx(Map.of("a", new BigDecimal("6"), "b", BigDecimal.ZERO));
        assertThat(eval("IF({b} = 0, 0, {a} / {b})", context)).isEqualByComparingTo("0");
        assertThat(eval("IF({a} > 5, 100, 200)", context)).isEqualByComparingTo("100");
        assertThat(eval("IF({a} >= 6, 1, 0)", context)).isEqualByComparingTo("1");
    }

    @Test
    @DisplayName("DAYS 计算两个日期字段的天数差")
    void computesDaysBetween() {
        FormulaContext context = new FormulaContext(Map.of(), Map.of(
            "开始", LocalDate.of(2026, 12, 1), "完成", LocalDate.of(2026, 12, 11)));
        assertThat(eval("DAYS({开始}, {完成})", context)).isEqualByComparingTo("10");
        assertThatThrownBy(() -> eval("DAYS({开始}, 3)", context))
            .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("成环的列配置在保存时被拒，报出环上的列名")
    void rejectsCycleAtConfigureTime() {
        Map<String, FormulaAst> columns = new LinkedHashMap<>();
        columns.put("总工期", FormulaParser.parse("{准备} + {执行}"));
        columns.put("准备", FormulaParser.parse("{总工期} / 2"));
        columns.put("执行", FormulaParser.parse("{总工期} - {准备}"));

        assertThatThrownBy(() -> FormulaColumnGraph.order(columns))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> {
                assertThat(codeOf(e)).isEqualTo(ErrorCode.E30503);
                String detail = String.valueOf(((BusinessException) e).args()[0]);
                assertThat(detail).contains("总工期").contains("→");
            });
    }

    @Test
    @DisplayName("无环时给出被依赖列在前的求值顺序")
    void ordersColumnsByDependency() {
        Map<String, FormulaAst> columns = new LinkedHashMap<>();
        columns.put("汇总", FormulaParser.parse("{小计} + 1"));
        columns.put("小计", FormulaParser.parse("{基础} * 2"));
        columns.put("基础", FormulaParser.parse("{工期} + 1"));

        List<String> order = FormulaColumnGraph.order(columns);

        assertThat(order).containsExactly("基础", "小计", "汇总");
    }

    @Test
    @DisplayName("引用基础字段不参与拓扑，不会被当成成环")
    void ignoresBaseFields() {
        Map<String, FormulaAst> columns = new LinkedHashMap<>();
        columns.put("双倍工期", FormulaParser.parse("{工期} * 2"));
        columns.put("工期差额", FormulaParser.parse("{工期} - {已用}"));
        columns.put("合计", FormulaParser.parse("{双倍工期} + {工期差额}"));

        assertThat(FormulaColumnGraph.order(columns)).containsExactly("双倍工期", "工期差额", "合计");
    }
}