package com.bank.cutplan.io.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 导出列定义（T-S4-02）。
 *
 * <p>取值类型写在列定义上而不是渲染时临时判断：「编号必须写成文本」这类规则
 * 要能从定义上看出来，否则迟早有人按数字写，{@code 000123} 就变成 {@code 123}——
 * 这类错不会报错，只会让业务方在 Excel 里看到一堆「编号变了」。
 *
 * <p>所以三个字段的校验都是「早失败」：列定义是模板的一部分，配错了整张表都错。
 */
@DisplayName("ExportColumn")
class ExportColumnTest {

    @Test
    @DisplayName("正常构造：序号、字段名、类型原样带回")
    void constructs() {
        ExportColumn column = new ExportColumn(0, "taskId", CellType.TEXT);

        assertThat(column.index()).isZero();
        assertThat(column.field()).isEqualTo("taskId");
        assertThat(column.type()).isEqualTo(CellType.TEXT);
    }

    @Test
    @DisplayName("列序号为负：拒——序号是相对锚点的偏移，负数说明配置算错了")
    void rejectsNegativeIndex() {
        assertThatThrownBy(() -> new ExportColumn(-1, "taskId", CellType.TEXT))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("列序号");
    }

    @Test
    @DisplayName("字段名为 null 或空白：拒——渲染时按名字取值，空名字取不到任何东西")
    void rejectsBlankField() {
        assertThatThrownBy(() -> new ExportColumn(0, null, CellType.TEXT))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("字段名");
        assertThatThrownBy(() -> new ExportColumn(0, "   ", CellType.TEXT))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("字段名");
    }

    @Test
    @DisplayName("类型为 null：拒——类型决定单元格格式，缺了就等于放弃「编号写成文本」这条保护")
    void rejectsNullType() {
        assertThatThrownBy(() -> new ExportColumn(0, "taskId", null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("类型");
    }

    @Test
    @DisplayName("同序号同字段同类型即相等：模板比对靠这个判断有没有被改过")
    void equalityIsByValue() {
        ExportColumn a = new ExportColumn(2, "planStart", CellType.DATETIME);
        ExportColumn b = new ExportColumn(2, "planStart", CellType.DATETIME);

        assertThat(a).isEqualTo(b).hasSameHashCodeAs(b);
        assertThat(a).isNotEqualTo(new ExportColumn(3, "planStart", CellType.DATETIME));
    }
}
