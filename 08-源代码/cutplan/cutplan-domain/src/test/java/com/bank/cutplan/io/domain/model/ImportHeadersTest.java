package com.bank.cutplan.io.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 表头归一与字段匹配（T-S4-04）。
 */
class ImportHeadersTest {

    @Test
    @DisplayName("归一：去空格、去括号、小写")
    void normalizesHeader() {
        assertThat(ImportHeaders.normalize(" 计划开始（工作日） ")).isEqualTo("计划开始");
        assertThat(ImportHeaders.normalize("Plan Start")).isEqualTo("planstart");
        assertThat(ImportHeaders.normalize("")).isEmpty();
        assertThat(ImportHeaders.normalize(null)).isEmpty();
    }

    @Test
    @DisplayName("匹配：中文表头认到字段名")
    void matchesChineseHeader() {
        Map<Integer, String> map = ImportHeaders.match(
            List.of("编号", "名称", "计划开始", "计划结束", "工期(分钟)", "进度(%)"));

        assertThat(map.get(0)).isEqualTo("task_id");
        assertThat(map.get(1)).isEqualTo("name");
        assertThat(map.get(2)).isEqualTo("plan_start");
        assertThat(map.get(4)).isEqualTo("duration_minutes");
        assertThat(map.get(5)).isEqualTo("progress");
    }

    @Test
    @DisplayName("匹配：英文表头与中文表头等价")
    void matchesEnglishHeader() {
        Map<Integer, String> map = ImportHeaders.match(List.of("task_id", "name"));

        assertThat(map.get(0)).isEqualTo("task_id");
        assertThat(map.get(1)).isEqualTo("name");
    }

    @Test
    @DisplayName("匹配：认不出的列不进映射")
    void ignoresUnknownColumn() {
        Map<Integer, String> map = ImportHeaders.match(List.of("编号", "负责人", "名称"));

        assertThat(map).containsOnlyKeys(0, 2);
        assertThat(map.get(1)).isNull();
    }

    @Test
    @DisplayName("匹配：同一字段出现两次只认第一列")
    void keepsFirstDuplicateColumn() {
        Map<Integer, String> map = ImportHeaders.match(List.of("编号", "编号", "名称"));

        assertThat(map.get(0)).isEqualTo("task_id");
        assertThat(map).doesNotContainKey(1);
    }

    @Test
    @DisplayName("必填列缺失能被点出来")
    void reportsMissingRequired() {
        Map<Integer, String> onlyId = ImportHeaders.match(List.of("编号"));

        assertThat(ImportHeaders.missingRequired(onlyId)).containsExactly("name");
        assertThat(ImportHeaders.missingRequired(ImportHeaders.match(List.of("编号", "名称"))))
            .isEmpty();
    }

    @Test
    @DisplayName("缺列文案用中文叫法（模板里写的是「编号」，不是 task_id）")
    void displayLabelUsesChineseAlias() {
        assertThat(ImportHeaders.displayLabel("task_id")).isEqualTo("编号");
        assertThat(ImportHeaders.displayLabel("name")).isEqualTo("名称");
        // 没有别名表的字段原样返回，不能变成 null 或空串
        assertThat(ImportHeaders.displayLabel("unknown_field")).isEqualTo("unknown_field");
    }
}
