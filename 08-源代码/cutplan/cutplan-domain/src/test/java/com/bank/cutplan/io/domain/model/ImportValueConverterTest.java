package com.bank.cutplan.io.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 导入值转换（T-S4-04）。
 */
class ImportValueConverterTest {

    @Test
    @DisplayName("文本：保留前导零")
    void keepsLeadingZeros() {
        assertThat(ImportValueConverter.toText(CellType.TEXT, "000123")).isEqualTo("000123");
    }

    @Test
    @DisplayName("数字：普通数字与带千分位都能转")
    void convertsNumber() {
        assertThat(ImportValueConverter.toText(CellType.NUMBER, 12.5)).isEqualTo("12.5");
        assertThat(ImportValueConverter.toText(CellType.NUMBER, "1200")).isEqualTo("1200");
    }

    @Test
    @DisplayName("数字：不是数字就报错，不静默取 0")
    void rejectsNonNumber() {
        assertThatThrownBy(() -> ImportValueConverter.toText(CellType.NUMBER, "2.5 天"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("不是数字");
    }

    @Test
    @DisplayName("日期：多种写法都认")
    void convertsDate() {
        assertThat(ImportValueConverter.toText(CellType.DATE, "2026-12-14"))
            .isEqualTo("2026-12-14");
        assertThat(ImportValueConverter.toText(CellType.DATE, "2026/12/14"))
            .isEqualTo("2026-12-14");
        assertThat(ImportValueConverter.toText(CellType.DATE, LocalDate.of(2026, 12, 14)))
            .isEqualTo("2026-12-14");
    }

    @Test
    @DisplayName("日期：不是日期就报错")
    void rejectsNonDate() {
        assertThatThrownBy(() -> ImportValueConverter.toText(CellType.DATE, "下周一"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("不是日期");
    }

    @Test
    @DisplayName("布尔：中文是/否与 true/false 都认")
    void convertsBoolean() {
        assertThat(ImportValueConverter.toText(CellType.BOOLEAN, "是")).isEqualTo("true");
        assertThat(ImportValueConverter.toText(CellType.BOOLEAN, "FALSE")).isEqualTo("false");
    }

    @Test
    @DisplayName("空单元格当空值，不当错")
    void treatsBlankAsNull() {
        assertThat(ImportValueConverter.toText(CellType.TEXT, "  ")).isNull();
        assertThat(ImportValueConverter.toText(CellType.NUMBER, null)).isNull();
    }

    @Test
    @DisplayName("字段类型按标准列名固定")
    void typeOfField() {
        // 计划起止是分时字段，不能按日期截断（D-26）
        assertThat(ImportValueConverter.typeOf("plan_start")).isEqualTo(CellType.DATETIME);
        assertThat(ImportValueConverter.typeOf("duration_minutes")).isEqualTo(CellType.NUMBER);
        assertThat(ImportValueConverter.typeOf("task_id")).isEqualTo(CellType.TEXT);
    }

    @Test
    @DisplayName("分时时间：带时间的单元格保留到分钟，零点的仍写成纯日期")
    void convertsDateTime() {
        assertThat(ImportValueConverter.toText(CellType.DATETIME, "2026-12-20 08:30"))
            .isEqualTo("2026-12-20T08:30");
        assertThat(ImportValueConverter.toText(CellType.DATETIME,
            LocalDateTime.of(2026, 12, 20, 23, 45))).isEqualTo("2026-12-20T23:45");
        // 只填日期的旧模板 → 零点 → 回写成纯日期，不能多出 T00:00
        assertThat(ImportValueConverter.toText(CellType.DATETIME, "2026-12-20"))
            .isEqualTo("2026-12-20");
        assertThat(ImportValueConverter.toText(CellType.DATETIME,
            LocalDate.of(2026, 12, 20))).isEqualTo("2026-12-20");
    }

    @Test
    @DisplayName("分时时间：同一行的开始/结束不再被压成同一瞬间（D-26 回归）")
    void keepsStartBeforeFinishWithinOneDay() {
        Object start = ImportValueConverter.convert(CellType.DATETIME, "2026-12-20 08:00");
        Object finish = ImportValueConverter.convert(CellType.DATETIME, "2026-12-20 09:00");

        assertThat(start).isInstanceOf(LocalDateTime.class);
        assertThat(((LocalDateTime) start).isBefore((LocalDateTime) finish)).isTrue();
    }

    @Test
    @DisplayName("转成领域值：数字用 BigDecimal，不丢精度")
    void convertsToDomainValue() {
        Object value = ImportValueConverter.convert(CellType.NUMBER, "0.1");

        assertThat(value).isInstanceOf(BigDecimal.class);
        assertThat((BigDecimal) value).isEqualByComparingTo("0.1");
    }
}
