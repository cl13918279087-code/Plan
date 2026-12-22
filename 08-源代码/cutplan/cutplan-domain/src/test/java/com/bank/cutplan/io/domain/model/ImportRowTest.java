package com.bank.cutplan.io.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 导入文件里的一行（T-S4-04）。
 *
 * <p>两条容易踩的语义：
 *
 * <ul>
 *   <li>{@code values} **允许 null 值**（空单元格）。所以不能用 {@code Map.copyOf}——
 *       它不接受 null 值，会在构造阶段直接抛 NPE，表现为「含空单元格的文件整份导不进来」；</li>
 *   <li>行号从 1 开始，与业务方在 Excel 里看到的行号一致。报错说「第 12 行」就必须真的是第 12 行，
 *       否则用户对着自己的一行行数是找不到问题的。</li>
 * </ul>
 */
@DisplayName("ImportRow")
class ImportRowTest {

    @Test
    @DisplayName("行号从 1 开始：0 或负数被拒（与 Excel 行号对齐）")
    void rowNoStartsAtOne() {
        assertThatThrownBy(() -> new ImportRow(0, "T000001", Map.of(), null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("行号");
        assertThatThrownBy(() -> new ImportRow(-3, "T000001", Map.of(), null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("行号");
    }

    @Test
    @DisplayName("列值为 null：归一成空 Map，不是 NPE")
    void nullValuesBecomeEmptyMap() {
        ImportRow row = new ImportRow(12, "T000001", null, null);

        assertThat(row.values()).isNotNull().isEmpty();
        assertThat(row.rowNo()).isEqualTo(12);
        assertThat(row.taskId()).isEqualTo("T000001");
    }

    @Test
    @DisplayName("允许空单元格（null 值）：用 Map.copyOf 会在这里抛 NPE，整份文件都导不进来")
    void allowsNullCellValues() {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("任务编号", "T000001");
        values.put("计划开始", null);

        ImportRow row = new ImportRow(12, "T000001", values, null);

        assertThat(row.values()).containsEntry("任务编号", "T000001");
        assertThat(row.values()).containsKey("计划开始");
        assertThat(row.values().get("计划开始")).isNull();
    }

    @Test
    @DisplayName("列值防御性拷贝且保持文件列序：预览要按用户文件里的顺序展示")
    void valuesAreCopiedAndOrdered() {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("任务编号", "T000001");
        values.put("任务名称", "任务甲");
        values.put("工期", "120");

        ImportRow row = new ImportRow(12, "T000001", values, null);
        values.put("任务名称", "改过的名称");

        assertThat(row.values()).containsEntry("任务名称", "任务甲");
        assertThat(row.values().keySet()).containsExactly("任务编号", "任务名称", "工期");
        assertThatThrownBy(() -> row.values().put("x", "y"))
            .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("任务编号缺失不算异常：编号为空是行错误，由用例层汇总成可读提示")
    void missingTaskIdIsNotAnException() {
        ImportRow row = new ImportRow(12, null, Map.of("任务名称", "任务甲"), "任务编号不能为空");

        assertThat(row.taskId()).isNull();
        assertThat(row.hasError()).isTrue();
    }

    @Test
    @DisplayName("hasError 以错误说明是否为 null 判定：空串也算有错（能写出空串说明已经识别到问题）")
    void hasErrorFollowsMessagePresence() {
        assertThat(new ImportRow(12, "T000001", Map.of(), null).hasError()).isFalse();
        assertThat(new ImportRow(12, "T000001", Map.of(), "工期不是数字").hasError()).isTrue();
        assertThat(new ImportRow(12, "T000001", Map.of(), "").hasError()).isTrue();
    }
}
