package com.bank.cutplan.formula.domain.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 摘要任务取值规则测试（4.20，F-4.20.3）。
 *
 * <p>缺省必须是 SELF：存量公式列升级后数字不能变。
 */
class SummaryRuleTest {

    @Test
    @DisplayName("缺省 SELF：null/空白都回落，不能默认成聚合")
    void defaultsToSelf() {
        assertEquals(SummaryRule.SELF, SummaryRule.parse(null));
        assertEquals(SummaryRule.SELF, SummaryRule.parse("  "));
        assertEquals(SummaryRule.SELF, SummaryRule.orDefault(null));
    }

    @Test
    @DisplayName("大小写不敏感解析，两侧空白容忍")
    void parsesCaseInsensitively() {
        assertEquals(SummaryRule.AGGREGATE, SummaryRule.parse(" aggregate "));
        assertEquals(SummaryRule.SELF, SummaryRule.parse("Self"));
    }

    @Test
    @DisplayName("非法值报 E10001，不静默回落 SELF")
    void rejectsUnknown() {
        BusinessException ex = assertThrows(BusinessException.class,
            () -> SummaryRule.parse("SUM"));
        assertEquals(ErrorCode.E10001, ex.code());
    }

    @Test
    @DisplayName("聚合列在摘要任务上生效，SELF 列不生效")
    void marksAggregateColumns() {
        FormulaColumn aggregate = new FormulaColumn(1L, 2L, "total", "合计", "a+b", 2, 0, 1,
            SummaryRule.AGGREGATE, AggregationFunction.AVG);
        FormulaColumn self = new FormulaColumn(2L, 2L, "own", "自身", "a+b", 2, 1, 1, null, null);

        assertTrue(aggregate.aggregatesOnSummary());
        assertEquals(AggregationFunction.AVG, aggregate.summaryAggregation());
        assertEquals(SummaryRule.SELF, self.summaryRule());
        assertEquals(AggregationFunction.SUM, self.summaryAggregation());
    }
}
