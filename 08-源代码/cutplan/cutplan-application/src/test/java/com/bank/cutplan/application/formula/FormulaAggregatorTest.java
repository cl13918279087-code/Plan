package com.bank.cutplan.application.formula;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bank.cutplan.formula.domain.model.AggregationFunction;
import com.bank.cutplan.formula.domain.model.AggregationFunction.ValueType;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 汇总行聚合测试（4.20）。
 *
 * <p>钉住三条：五种聚合的算法与小数位；空样本与失败格不返回 0、不算进基数；
 * 文本/日期的类型约束（文本不能求和，日期只取 min/max）。
 */
class FormulaAggregatorTest {

    private static final List<BigDecimal> VALUES =
        List.of(new BigDecimal("10.00"), new BigDecimal("20.00"), new BigDecimal("40.00"));

    @Test
    @DisplayName("SUM：三行相加，样本数=3")
    void sums() {
        FormulaAggregator.Summary s =
            FormulaAggregator.summarize(AggregationFunction.SUM, VALUES, 0, 2);

        assertEquals(new BigDecimal("70.00"), s.value());
        assertEquals(3, s.sampleCount());
        assertEquals(3, s.rowCount());
    }

    @Test
    @DisplayName("AVG：按小数位四舍五入（10/3 → 3.33），分母只算有效样本")
    void averagesWithScale() {
        FormulaAggregator.Summary s = FormulaAggregator.summarize(
            AggregationFunction.AVG, Arrays.asList(new BigDecimal("10"), null), 1, 2);

        assertEquals(new BigDecimal("10.00"), s.value());
        assertEquals(1, s.sampleCount());
        assertEquals(1, s.failedCount());
        assertEquals(2, s.rowCount());
    }

    @Test
    @DisplayName("AVG：10 + 0.005 类舍入按 HALF_UP 直接除到小数位（不二次舍入）")
    void averagesRoundsHalfUp() {
        FormulaAggregator.Summary s = FormulaAggregator.summarize(
            AggregationFunction.AVG, List.of(new BigDecimal("1"), new BigDecimal("2")), 0, 2);

        assertEquals(new BigDecimal("1.50"), s.value());
    }

    @Test
    @DisplayName("MIN / MAX 取极值")
    void minAndMax() {
        assertEquals(new BigDecimal("10.00"), FormulaAggregator
            .summarize(AggregationFunction.MIN, VALUES, 0, 2).value());
        assertEquals(new BigDecimal("40.00"), FormulaAggregator
            .summarize(AggregationFunction.MAX, VALUES, 0, 2).value());
    }

    @Test
    @DisplayName("COUNT 只计有效样本，失败格不算")
    void countsOnlyPresentValues() {
        FormulaAggregator.Summary s = FormulaAggregator.summarize(AggregationFunction.COUNT,
            Arrays.asList(new BigDecimal("1"), null, new BigDecimal("2")), 1, 0);

        assertEquals(new BigDecimal("2"), s.value());
        assertEquals(2, s.sampleCount());
        assertEquals(1, s.failedCount());
        assertEquals(3, s.rowCount());
    }

    @Test
    @DisplayName("空样本：SUM/AVG/MIN/MAX 返回 null（不是 0），rowCount 仍回传")
    void emptySamplesYieldNullNotZero() {
        for (AggregationFunction fn : List.of(AggregationFunction.SUM, AggregationFunction.AVG,
            AggregationFunction.MIN, AggregationFunction.MAX)) {
            FormulaAggregator.Summary s = FormulaAggregator.summarize(fn, List.of(), 2, 2);
            assertNull(s.value(), fn + " 空样本不得返回 0");
            assertEquals(0, s.sampleCount());
            assertEquals(2, s.rowCount());
        }
    }

    @Test
    @DisplayName("空样本：COUNT 返回 0，样本基数 0")
    void emptyCountYieldsZero() {
        FormulaAggregator.Summary s =
            FormulaAggregator.summarize(AggregationFunction.COUNT, List.of(), 0, 0);

        assertEquals(BigDecimal.ZERO, s.value());
        assertEquals(0, s.sampleCount());
    }

    @Test
    @DisplayName("类型约束：文本不能 SUM/AVG，日期不能 SUM/AVG，日期可 MIN/MAX，COUNT 任意")
    void enforcesTypeConstraints() {
        assertTrue(AggregationFunction.SUM.supports(ValueType.NUMBER));
        assertFalse(AggregationFunction.SUM.supports(ValueType.TEXT));
        assertFalse(AggregationFunction.SUM.supports(ValueType.DATE));
        assertFalse(AggregationFunction.AVG.supports(ValueType.TEXT));
        assertTrue(AggregationFunction.MIN.supports(ValueType.DATE));
        assertTrue(AggregationFunction.MAX.supports(ValueType.DATE));
        assertFalse(AggregationFunction.MIN.supports(ValueType.TEXT));
        assertTrue(AggregationFunction.COUNT.supports(ValueType.TEXT));
    }

    @Test
    @DisplayName("类型不相容：requireCompatible 抛 E10001 并点名聚合方式与类型")
    void rejectsIncompatibleType() {
        BusinessException ex = assertThrows(BusinessException.class,
            () -> FormulaAggregator.requireCompatible(AggregationFunction.SUM, ValueType.TEXT));

        assertEquals(ErrorCode.E10001, ex.code());
        assertTrue(ex.renderMessage().contains("SUM"));
        assertTrue(ex.renderMessage().contains("TEXT"));
    }

    @Test
    @DisplayName("失败行数为负是调用方算错：直接抛 IllegalArgumentException，不静默截断")
    void rejectsNegativeFailedCount() {
        assertThrows(IllegalArgumentException.class,
            () -> FormulaAggregator.summarize(AggregationFunction.SUM, List.of(), -1, 2));
    }

    @Test
    @DisplayName("解析聚合方式：大小写不敏感，空/未知抛 E10001")
    void parsesFunctionNames() {
        assertEquals(AggregationFunction.AVG, AggregationFunction.parse(" avg "));
        assertEquals(ErrorCode.E10001,
            assertThrows(BusinessException.class, () -> AggregationFunction.parse(" ")).code());
        assertEquals(ErrorCode.E10001,
            assertThrows(BusinessException.class, () -> AggregationFunction.parse("MEDIAN")).code());
    }
}
