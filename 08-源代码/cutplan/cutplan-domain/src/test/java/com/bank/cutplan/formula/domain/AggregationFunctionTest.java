package com.bank.cutplan.formula.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bank.cutplan.formula.domain.model.AggregationFunction;
import com.bank.cutplan.formula.domain.model.AggregationFunction.ValueType;
import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 聚合方式类型约束测试（4.20）。
 *
 * <p>钉住矩阵：数值五种全可；日期只可 MIN/MAX/COUNT；文本只可 COUNT。
 * 解析非法文本必须报 E10001，不能静默退化。
 */
class AggregationFunctionTest {

    @Test
    @DisplayName("数值类型：五种聚合全部支持")
    void supportsAllOnNumber() {
        for (AggregationFunction fn : AggregationFunction.values()) {
            assertTrue(fn.supports(ValueType.NUMBER), fn + " 应支持 NUMBER");
        }
    }

    @Test
    @DisplayName("日期类型：只支持 MIN/MAX/COUNT")
    void dateSupportsOnlyMinMaxCount() {
        assertFalse(AggregationFunction.SUM.supports(ValueType.DATE));
        assertFalse(AggregationFunction.AVG.supports(ValueType.DATE));
        assertTrue(AggregationFunction.MIN.supports(ValueType.DATE));
        assertTrue(AggregationFunction.MAX.supports(ValueType.DATE));
        assertTrue(AggregationFunction.COUNT.supports(ValueType.DATE));
    }

    @Test
    @DisplayName("文本类型：只支持 COUNT")
    void textSupportsOnlyCount() {
        assertFalse(AggregationFunction.SUM.supports(ValueType.TEXT));
        assertFalse(AggregationFunction.AVG.supports(ValueType.TEXT));
        assertFalse(AggregationFunction.MIN.supports(ValueType.TEXT));
        assertFalse(AggregationFunction.MAX.supports(ValueType.TEXT));
        assertTrue(AggregationFunction.COUNT.supports(ValueType.TEXT));
    }

    @Test
    @DisplayName("解析：去空白、大小写不敏感")
    void parsesNames() {
        assertEquals(AggregationFunction.SUM, AggregationFunction.parse("sum"));
        assertEquals(AggregationFunction.MIN, AggregationFunction.parse(" Min "));
        assertEquals(AggregationFunction.COUNT, AggregationFunction.parse("COUNT"));
    }

    @Test
    @DisplayName("解析：空与未知值报 E10001")
    void rejectsBlankAndUnknown() {
        assertEquals(ErrorCode.E10001, assertThrows(BusinessException.class,
            () -> AggregationFunction.parse(null)).code());
        assertEquals(ErrorCode.E10001, assertThrows(BusinessException.class,
            () -> AggregationFunction.parse("  ")).code());
        assertEquals(ErrorCode.E10001, assertThrows(BusinessException.class,
            () -> AggregationFunction.parse("MEDIAN")).code());
    }
}
