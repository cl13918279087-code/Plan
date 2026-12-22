package com.bank.cutplan.io.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 导入表头识别（T-S4-04）。
 *
 * <p>表头识别错了，整份文件都是废的——所以这里有两条硬规则：
 *
 * <ul>
 *   <li>{@code headers == null} 返回空映射而不是抛异常：模板前几行可能是标题，
 *       调用方会逐行试探「这一行像不像表头」，试探失败必须安静；</li>
 *   <li>同一个字段只认**第一次**出现的那一列：模板里重复出现「工期」时，
 *       取后面的列会让用户看着 A 列的数字、改的却是 B 列。</li>
 * </ul>
 */
@DisplayName("ImportHeaders")
class ImportHeadersExtraTest {

    @Test
    @DisplayName("headers 为 null：返回空映射，不抛异常（试探表头行时本来就可能失败）")
    void nullHeadersReturnEmptyMap() {
        assertThat(ImportHeaders.match(null)).isEmpty();
    }

    @Test
    @DisplayName("空列名被跳过：模板常有末尾空列，不能因此错位")
    void blankHeaderCellsAreSkipped() {
        Map<Integer, String> matched = ImportHeaders.match(List.of("", "  ", "任务编号"));

        assertThat(matched).containsOnlyKeys(2);
        assertThat(matched.get(2)).isEqualTo("task_id");
    }

    @Test
    @DisplayName("同一字段重复出现时只认第一次：取后面的列会让人改错位置")
    void duplicateFieldKeepsFirstOccurrence() {
        Map<Integer, String> matched = ImportHeaders.match(List.of("工期（分钟）", "工期"));

        assertThat(matched).containsOnlyKeys(0);
        assertThat(matched.get(0)).isEqualTo("duration_minutes");
    }

    @Test
    @DisplayName("缺必填列能被指出：task_id 与 name 缺哪个就报哪个")
    void missingRequiredFieldsReported() {
        Map<Integer, String> onlyId = ImportHeaders.match(List.of("任务编号"));

        assertThat(ImportHeaders.missingRequired(onlyId)).containsExactly("name");
        assertThat(ImportHeaders.missingRequired(ImportHeaders.match(List.of("任务名称"))))
            .containsExactly("task_id");
        assertThat(ImportHeaders.missingRequired(
            ImportHeaders.match(List.of("任务编号", "任务名称")))).isEmpty();
    }
}