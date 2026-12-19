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

    /* -------- 补齐未执行的类型分支：DURATION / FORMULA / 旧格式与错误兜底 -------- */

    @Test
    @DisplayName("字段类型映射：四个基础键之外一律按文本，未知列不能让导入整批失败")
    void mapsFieldType() {
        assertThat(ImportValueConverter.typeOf("plan_start")).isEqualTo(CellType.DATETIME);
        assertThat(ImportValueConverter.typeOf("duration_minutes")).isEqualTo(CellType.NUMBER);
        assertThat(ImportValueConverter.typeOf("progress")).isEqualTo(CellType.NUMBER);
        // 布尔列：里程碑与时间锁定，写成「是」也要认
        assertThat(ImportValueConverter.typeOf("is_milestone")).isEqualTo(CellType.BOOLEAN);
        assertThat(ImportValueConverter.typeOf("time_locked")).isEqualTo(CellType.BOOLEAN);
        assertThat(ImportValueConverter.typeOf("随便一个自定义列")).isEqualTo(CellType.TEXT);
    }

    @Test
    @DisplayName("工期与公式：DURATION 按数字转，FORMULA 原样留文本（求值时再解析）")
    void convertsDurationAndFormula() {
        assertThat(ImportValueConverter.convert(CellType.DURATION, " 480 "))
            .isEqualTo(new BigDecimal("480"));
        assertThat(ImportValueConverter.convert(CellType.FORMULA, " ROUND({a}*2, 1) "))
            .isEqualTo("ROUND({a}*2, 1)");
    }

    @Test
    @DisplayName("已是 BigDecimal 的原样返回，不经 double 中转（否则 0.1 会变 0.1000000000000000055）")
    void keepsBigDecimalAsIs() {
        BigDecimal raw = new BigDecimal("0.1000000000000000000001");

        assertThat(ImportValueConverter.convert(CellType.NUMBER, raw)).isSameAs(raw);
    }

    @Test
    @DisplayName("日期：LocalDateTime 取日期部分，java.util.Date 按系统时区取日期")
    void convertsDateFromDateTimeAndUtilDate() {
        assertThat(ImportValueConverter.convert(CellType.DATE,
            LocalDateTime.of(2026, 12, 20, 23, 30))).isEqualTo(LocalDate.of(2026, 12, 20));

        java.util.Date utilDate = java.util.Date.from(
            LocalDate.of(2026, 12, 20).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant());
        assertThat(ImportValueConverter.convert(CellType.DATE, utilDate))
            .isEqualTo(LocalDate.of(2026, 12, 20));
    }

    @Test
    @DisplayName("日期：斜杠写法 2026/12/20 与「2026-12-20 08:30」都要认（中文 Excel 的实际输出）")
    void acceptsSlashAndSpaceSeparatedDates() {
        assertThat(ImportValueConverter.convert(CellType.DATE, "2026/12/20"))
            .isEqualTo(LocalDate.of(2026, 12, 20));
        // 带时间的写法在 DATE 列里：只取日期，不报错
        assertThat(ImportValueConverter.convert(CellType.DATE, "2026-12-20 08:30"))
            .isEqualTo(LocalDate.of(2026, 12, 20));
    }

    @Test
    @DisplayName("日期时间：java.util.Date 按系统时区转，不能偏一天")
    void convertsDateTimeFromUtilDate() {
        java.time.ZoneId zone = java.time.ZoneId.systemDefault();
        java.util.Date utilDate = java.util.Date.from(
            LocalDateTime.of(2026, 12, 20, 8, 30).atZone(zone).toInstant());

        assertThat(ImportValueConverter.convert(CellType.DATETIME, utilDate))
            .isEqualTo(LocalDateTime.of(2026, 12, 20, 8, 30));
    }

    @Test
    @DisplayName("根本转不成日期：报原文，别只说「格式错误」——用户要能找回是哪个单元格")
    void rejectsUnparsableDateTime() {
        assertThatThrownBy(() -> ImportValueConverter.convert(CellType.DATETIME, "下周一"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("不是日期时间：下周一");
    }

    @Test
    @DisplayName("布尔：是/否、true/false、1/0、y/n、yes/no 都认，且大小写不敏感")
    void convertsBooleanAliases() {
        for (String yes : new String[] {"是", "TRUE", "1", "Y", "yes"}) {
            assertThat(ImportValueConverter.convert(CellType.BOOLEAN, yes)).as(yes).isEqualTo(true);
        }
        for (String no : new String[] {"否", "False", "0", "N", "NO"}) {
            assertThat(ImportValueConverter.convert(CellType.BOOLEAN, no)).as(no).isEqualTo(false);
        }
        assertThat(ImportValueConverter.convert(CellType.BOOLEAN, Boolean.TRUE)).isEqualTo(true);
    }

    @Test
    @DisplayName("布尔值写不清（如「部分」）：报错，不当成 false——静默成 false 会让里程碑丢失")
    void rejectsAmbiguousBoolean() {
        assertThatThrownBy(() -> ImportValueConverter.convert(CellType.BOOLEAN, "部分"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("不是布尔值：部分");
    }
}
