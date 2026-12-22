package com.bank.cutplan.formula.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.formula.domain.model.FormulaAst;
import com.bank.cutplan.formula.domain.model.FormulaContext;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 公式求值器（T-S5-02）—— 只补「求值期才暴露」的那几条口子。
 *
 * <p>与 {@code FormulaEngineTest} 的分工：那边走「写一条像业务会写的公式，看算得对不对」的路子；
 * 这边专门钉校验分支——参数个数、ROUND 位数、聚合零参数、比较运算符余下的三个。
 * 它们的共同点是**解析期都合法**：`ROUND(1)`、`SUM()`、`ROUND(1, 1.5)` 都能被解析器收下，
 * 只有在真正算这一行的时候才会炸。业务方的体感是「公式保存成功了，但一应用就报错」，
 * 所以每条校验都必须给出能照着改的文案。
 */
@DisplayName("FormulaEvaluator")
class FormulaEvaluatorTest {

    private final FormulaEvaluator evaluator = new FormulaEvaluator();

    private BigDecimal eval(String expression) {
        return eval(expression, FormulaContext.empty());
    }

    private BigDecimal eval(String expression, FormulaContext ctx) {
        return evaluator.evaluate(FormulaParser.parse(expression), ctx);
    }

    private static ErrorCode codeOf(Throwable error) {
        return ((BusinessException) error).code();
    }

    private static String messageOf(Throwable error) {
        return ((BusinessException) error).renderMessage();
    }

    @Test
    @DisplayName("比较运算符余下三个：!= < <= 各自返回 1/0（IF 的条件全靠它们）")
    void comparisonOperatorsReturnOneOrZero() {
        assertThat(eval("1 != 2")).isEqualByComparingTo("1");
        assertThat(eval("1 != 1")).isEqualByComparingTo("0");
        assertThat(eval("1 < 2")).isEqualByComparingTo("1");
        assertThat(eval("2 < 1")).isEqualByComparingTo("0");
        assertThat(eval("2 <= 2")).isEqualByComparingTo("1");
        assertThat(eval("3 <= 2")).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("聚合函数零参数：报「至少需要一个参数」，不是算出 0（0 会被人当成真实工期）")
    void aggregateRequiresAtLeastOneArg() {
        for (String fn : new String[] {"SUM()", "AVG()", "MIN()", "MAX()"}) {
            assertThatThrownBy(() -> eval(fn))
                .as(fn)
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> {
                    assertThat(codeOf(e)).isEqualTo(ErrorCode.E30502);
                    assertThat(messageOf(e)).contains("至少需要一个参数");
                });
        }
    }

    @Test
    @DisplayName("参数个数不符：报出「要几个、实际几个」，别只报函数名")
    void arityMismatchIsReported() {
        assertThatThrownBy(() -> eval("ROUND(1)"))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> assertThat(messageOf(e))
                .contains("ROUND 需要 2 个参数，实际 1"));
        assertThatThrownBy(() -> eval("IF(1, 2)"))
            .satisfies(e -> assertThat(messageOf(e))
                .contains("IF 需要 3 个参数，实际 2"));
        assertThatThrownBy(() -> eval("IF(1, 2, 3, 4)"))
            .satisfies(e -> assertThat(messageOf(e))
                .contains("IF 需要 3 个参数，实际 4"));
        assertThatThrownBy(() -> eval("DAYS(1)"))
            .satisfies(e -> assertThat(messageOf(e))
                .contains("DAYS 需要 2 个参数，实际 1"));
    }

    @Test
    @DisplayName("ROUND 位数越界或不是整数：拒绝，不截断（ROUND(x,1.5) 只会让人以为「差不多对」）")
    void roundRejectsInvalidScale() {
        assertThatThrownBy(() -> eval("ROUND(1.234, 1.5)"))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> {
                assertThat(codeOf(e)).isEqualTo(ErrorCode.E30502);
                assertThat(messageOf(e)).contains("ROUND 的位数必须是 0~10 的整数");
            });
        assertThatThrownBy(() -> eval("ROUND(1.234, 11)"))
            .satisfies(e -> assertThat(messageOf(e)).contains("0~10"));
        assertThatThrownBy(() -> eval("ROUND(1.234, -1)"))
            .satisfies(e -> assertThat(messageOf(e)).contains("0~10"));
    }

    @Test
    @DisplayName("ROUND 位数的合法边界：0 与 10 都要能算（10 是上限，不能误判为越界）")
    void roundAcceptsBoundaryScales() {
        assertThat(eval("ROUND(1.6, 0)")).isEqualByComparingTo("2");
        assertThat(eval("ROUND(1, 10)")).isEqualByComparingTo("1");
        // 写成 2.0 也是合法位数：stripTrailingZeros 后 scale 归零
        assertThat(eval("ROUND(1.6, 2.0)")).isEqualByComparingTo("1.6");
    }

    @Test
    @DisplayName("无法识别的表达式节点：sealed 接口外没有别的实现，唯一入口是 null（防御性兜底）")
    void rejectsUnknownNode() {
        assertThatThrownBy(() -> evaluator.evaluate(null, FormulaContext.empty()))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> {
                assertThat(codeOf(e)).isEqualTo(ErrorCode.E30502);
                assertThat(messageOf(e)).contains("无法识别的表达式节点");
            });
    }

    @Test
    @DisplayName("字段缺失报 E30504 并带上字段名：拼错键不能静默算成 0")
    void missingFieldIsReportedWithKey() {
        assertThatThrownBy(() -> eval("{工时} * 2"))
            .satisfies(e -> {
                assertThat(codeOf(e)).isEqualTo(ErrorCode.E30504);
                assertThat(messageOf(e)).contains("工时");
            });
    }

    @Test
    @DisplayName("DAYS 的参数必须是日期字段：写成表达式要在求值期报错，而不是算出一个莫名其妙的数")
    void daysRequiresDateFields() {
        FormulaContext ctx = new FormulaContext(
            Map.of("x", BigDecimal.TEN),
            Map.of("开始", LocalDate.of(2026, 12, 1)));

        assertThat(eval("DAYS({开始}, {开始})", ctx)).isEqualByComparingTo("0");
        // 数值字段当日期用：类型不对，但键存在——报 E30504 并带上键名
        assertThatThrownBy(() -> eval("DAYS({x}, {开始})", ctx))
            .satisfies(e -> {
                assertThat(codeOf(e)).isEqualTo(ErrorCode.E30504);
                assertThat(messageOf(e)).contains("x");
            });
        // 参数不是字段而是表达式：这才是「DAYS 的参数必须是日期字段」那条校验
        assertThatThrownBy(() -> eval("DAYS(1, {开始})", ctx))
            .satisfies(e -> {
                assertThat(codeOf(e)).isEqualTo(ErrorCode.E30502);
                assertThat(messageOf(e)).contains("DAYS 的参数必须是日期字段");
            });
        assertThatThrownBy(() -> eval("DAYS({开始} + 1, {开始})", ctx))
            .satisfies(e -> assertThat(messageOf(e)).contains("DAYS 的参数必须是日期字段"));
    }

    @Test
    @DisplayName("IF 惰性求值的反面：条件本身报错就直接抛，不会先算命中的分支")
    void ifEvaluatesConditionFirst() {
        assertThatThrownBy(() -> eval("IF({缺失}, 1, 2)"))
            .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.E30504));
    }

    @Test
    @DisplayName("不支持函数与除零：两条最容易被业务方撞上的求值期错误")
    void unknownFunctionAndDivideByZero() {
        assertThatThrownBy(() -> eval("FOO(1)"))
            .satisfies(e -> assertThat(messageOf(e)).contains("不支持的函数 FOO"));
        assertThatThrownBy(() -> eval("1 / 0"))
            .satisfies(e -> assertThat(messageOf(e)).contains("除数为 0"));
    }

    @Test
    @DisplayName("比较运算符其余三个：= > >= 各自返回 1/0（不能少一支，否则 IF 条件会静默走错分支）")
    void remainingComparisonOperators() {
        assertThat(eval("2 = 2")).isEqualByComparingTo("1");
        assertThat(eval("2 = 3")).isEqualByComparingTo("0");
        assertThat(eval("3 > 2")).isEqualByComparingTo("1");
        assertThat(eval("2 > 2")).isEqualByComparingTo("0");
        assertThat(eval("2 >= 2")).isEqualByComparingTo("1");
        assertThat(eval("1 >= 2")).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("IF 两支都要能走：条件为真取第二参，为假取第三参")
    void ifEvaluatesBothBranches() {
        assertThat(eval("IF(1, 10, 20)")).isEqualByComparingTo("10");
        assertThat(eval("IF(0, 10, 20)")).isEqualByComparingTo("20");
        // 条件由比较得出：工期大于 0 时取 1，否则取 0
        assertThat(eval("IF(120 > 0, 1, 0)")).isEqualByComparingTo("1");
        assertThat(eval("IF(0 > 120, 1, 0)")).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("IF 惰性求值：未命中的分支即使会除零也不报错（防除零写法的立身之本）")
    void ifSkipsUntakenBranch() {
        // 命中第一支，第三支的 1/0 不应被求值
        assertThat(eval("IF(1, 5, 1 / 0)")).isEqualByComparingTo("5");
        // 命中第三支，第二支的 1/0 同样不该被求值
        assertThat(eval("IF(0, 1 / 0, 7)")).isEqualByComparingTo("7");
        // 反面：真的走到除零那一支就必须报错，不能吞掉
        assertThatThrownBy(() -> eval("IF(1, 1 / 0, 7)"))
            .isInstanceOf(BusinessException.class)
            .extracting(FormulaEvaluatorTest::codeOf)
            .isEqualTo(ErrorCode.E30502);
    }

    @Test
    @DisplayName("MIN/MAX 无值时报错：空集合不能返回 0 或 null，那会被当成真实工期")
    void minMaxOnEmptyValues() {
        FormulaContext emptyField = FormulaContext.empty();

        assertThatThrownBy(() -> evaluator.evaluate(
            FormulaParser.parse("MIN({missing})"), emptyField))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> assertThat(messageOf(e)).contains("missing"));
        assertThatThrownBy(() -> evaluator.evaluate(
            FormulaParser.parse("MAX({missing})"), emptyField))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> assertThat(messageOf(e)).contains("missing"));
    }
}
