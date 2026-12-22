package com.bank.cutplan.io.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 导出的数据行（T-S4-02）。
 *
 * <p>核心语义只有两条，但两条都曾被踩过：
 *
 * <ul>
 *   <li>按字段名取值，不按位置——字段与列的对应由 {@link ExportColumn} 决定；
 *       业务侧组装数据不必关心「模板里第几列放什么」；</li>
 *   <li>{@code values} **允许 null 值**（字段为空是常态），所以不能用 {@code Map.copyOf}：
 *       它不接受 null 值，会在构造阶段直接 NPE，表现为「有一条任务缺工期，整张表导不出」。</li>
 * </ul>
 */
@DisplayName("ExportRow")
class ExportRowTest {

    @Test
    @DisplayName("values 为 null：归一成空 Map，不是 NPE")
    void nullValuesBecomeEmptyMap() {
        ExportRow row = new ExportRow(null);

        assertThat(row.values()).isNotNull().isEmpty();
        assertThat(row.valueOf("taskId")).isNull();
    }

    @Test
    @DisplayName("允许 null 值：字段为空是常态，用 Map.copyOf 会在这里抛 NPE")
    void allowsNullCellValues() {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("taskId", "T000001");
        values.put("durationMinutes", null);

        ExportRow row = new ExportRow(values);

        assertThat(row.valueOf("taskId")).isEqualTo("T000001");
        assertThat(row.values()).containsKey("durationMinutes");
        assertThat(row.valueOf("durationMinutes")).isNull();
    }

    @Test
    @DisplayName("取不存在的字段返回 null：缺失字段留空单元格，不写 0")
    void missingFieldReturnsNull() {
        ExportRow row = new ExportRow(Map.of("taskId", "T000001"));

        assertThat(row.valueOf("planStart")).isNull();
    }

    @Test
    @DisplayName("防御性拷贝且保持字段序：组装后改自己的 Map 不影响已构造的行")
    void valuesAreCopiedAndOrdered() {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("taskId", "T000001");
        values.put("name", "任务甲");

        ExportRow row = new ExportRow(values);
        values.put("name", "改过的名称");
        values.put("extra", "多出来的");

        assertThat(row.valueOf("name")).isEqualTo("任务甲");
        assertThat(row.values()).doesNotContainKey("extra");
        assertThat(row.values().keySet()).containsExactly("taskId", "name");
        assertThatThrownBy(() -> row.values().put("x", "y"))
            .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("空 Map 也能构造：整份文件没有数据行时不该抛异常")
    void emptyMapIsAllowed() {
        ExportRow row = new ExportRow(new HashMap<>());

        assertThat(row.values()).isEmpty();
    }
}