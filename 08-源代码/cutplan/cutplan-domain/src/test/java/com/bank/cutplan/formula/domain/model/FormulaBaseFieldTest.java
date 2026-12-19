package com.bank.cutplan.formula.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.cutplan.formula.domain.model.FormulaBaseField.Kind;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 公式基础字段白名单（T-S5-02）。
 *
 * <p>这个枚举的每一行都是**对外的契约**，不是内部实现：
 * 字段键写进公式文本、存进数据库列，字段类型决定它能不能进四则运算。
 * 改一个键名等于让线上所有引用它的公式失效，且失效方式是「求值期报未知字段」，
 * 所以这里把键名逐条钉死——不是为了覆盖数字，而是为了让改名必须先改测试。
 */
@DisplayName("FormulaBaseField")
class FormulaBaseFieldTest {

    @Test
    @DisplayName("四个基础字段的键与类型就是对外契约：改名等于让线上公式失效")
    void keysAndKindsAreContract() {
        assertThat(FormulaBaseField.DURATION_MINUTES.key()).isEqualTo("duration_minutes");
        assertThat(FormulaBaseField.DURATION_MINUTES.kind()).isEqualTo(Kind.NUMBER);

        assertThat(FormulaBaseField.PROGRESS.key()).isEqualTo("progress");
        assertThat(FormulaBaseField.PROGRESS.kind()).isEqualTo(Kind.NUMBER);

        assertThat(FormulaBaseField.PLAN_START.key()).isEqualTo("plan_start");
        assertThat(FormulaBaseField.PLAN_START.kind()).isEqualTo(Kind.DATE);

        assertThat(FormulaBaseField.PLAN_FINISH.key()).isEqualTo("plan_finish");
        assertThat(FormulaBaseField.PLAN_FINISH.kind()).isEqualTo(Kind.DATE);
    }

    @Test
    @DisplayName("of 按写入公式的键命中：大小写敏感（{Progress} 与 {progress} 是两回事）")
    void ofLooksUpByExactKey() {
        assertThat(FormulaBaseField.of("duration_minutes")).isEqualTo(FormulaBaseField.DURATION_MINUTES);
        assertThat(FormulaBaseField.of("plan_finish")).isEqualTo(FormulaBaseField.PLAN_FINISH);

        assertThat(FormulaBaseField.of("Progress")).isNull();
        assertThat(FormulaBaseField.of("PROGRESS")).isNull();
        assertThat(FormulaBaseField.of("progress ")).isNull();
    }

    @Test
    @DisplayName("不是基础字段就返回 null：调用方据此区分「引用自定义列」与「引用基础字段」")
    void unknownKeysAreNotBaseFields() {
        assertThat(FormulaBaseField.of("总工期")).isNull();
        assertThat(FormulaBaseField.of("")).isNull();
        assertThat(FormulaBaseField.of("duration_minute")).isNull();
    }

    @Test
    @DisplayName("键必须互不重复：重复会让 of 只能命中先注册的那个，另一行永远取不到值")
    void keysAreUnique() {
        List<String> keys = Arrays.stream(FormulaBaseField.values())
            .map(FormulaBaseField::key)
            .toList();

        assertThat(keys).doesNotHaveDuplicates();
        assertThat(keys).hasSize(FormulaBaseField.values().length);
    }

    @Test
    @DisplayName("枚举顺序即展示顺序：配置面板按声明顺序列字段，不额外排序")
    void declarationOrderIsDisplayOrder() {
        assertThat(FormulaBaseField.values()).containsExactly(
            FormulaBaseField.DURATION_MINUTES,
            FormulaBaseField.PROGRESS,
            FormulaBaseField.PLAN_START,
            FormulaBaseField.PLAN_FINISH);
    }

    @Test
    @DisplayName("只有日期字段能进 DAYS：类型分两类是为了求值期判类型而不是配置期")
    void kindsSplitIntoNumberAndDate() {
        assertThat(Kind.values()).containsExactly(Kind.NUMBER, Kind.DATE);
        assertThat(Arrays.stream(FormulaBaseField.values())
            .filter(f -> f.kind() == Kind.DATE)
            .map(FormulaBaseField::key))
            .containsExactly("plan_start", "plan_finish");
    }
}
