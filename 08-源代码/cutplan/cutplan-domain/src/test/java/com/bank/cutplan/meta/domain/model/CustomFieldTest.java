package com.bank.cutplan.meta.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 自定义字段领域模型（需求 4.19.1 ~ 4.19.3）。
 *
 * <p>断言重点都放在「会静默出错」的分支：未知类型不回落、坏正则不在校验期炸 500、
 * 未知类型的值不被放行、非必填空值不误报。
 */
@DisplayName("CustomField")
class CustomFieldTest {

    @Test
    @DisplayName("类型与库取值一一对应；未知值报 E30505 不回落")
    void typeFromDb() {
        assertThat(CustomFieldType.fromDb("TEXT")).isEqualTo(CustomFieldType.TEXT);
        assertThat(CustomFieldType.fromDb("NUMBER")).isEqualTo(CustomFieldType.NUMBER);
        assertThat(CustomFieldType.fromDb("DATE")).isEqualTo(CustomFieldType.DATE);
        assertThat(CustomFieldType.fromDb("ENUM")).isEqualTo(CustomFieldType.ENUM);

        assertThatThrownBy(() -> CustomFieldType.fromDb("FORMULA"))
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> assertThat(((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30505));
        assertThatThrownBy(() -> CustomFieldType.fromDb(null))
            .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("校验配置自相矛盾或写坏在构造期拦下（E30505）")
    void validationConfigInvariants() {
        assertBad(() -> new CustomFieldValidation(false, -1, null, null, null, null, null));
        assertBad(() -> new CustomFieldValidation(false, null, -1, null, null, null, null));
        assertBad(() -> new CustomFieldValidation(false, 5, 2, null, null, null, null));
        assertBad(() -> new CustomFieldValidation(false, null, null, "[", null, null, null));
        assertBad(() -> new CustomFieldValidation(false, null, null, null,
            new BigDecimal("10"), new BigDecimal("1"), null));
        assertBad(() -> new CustomFieldValidation(false, null, null, null, null, null,
            Arrays.asList("A", null)));
        assertBad(() -> new CustomFieldValidation(false, null, null, null, null, null,
            List.of("A", " ")));
        assertBad(() -> new CustomFieldValidation(false, null, null, null, null, null,
            List.of("A", "A")));

        CustomFieldValidation none = new CustomFieldValidation(false, null, null, null,
            null, null, null);
        assertThat(none.options()).isEmpty();
        assertThat(none.compiledPattern()).isNull();
        assertThat(CustomFieldValidation.NONE.required()).isFalse();
    }

    @Test
    @DisplayName("字段定义键/名/类型/顺序的边界")
    void fieldInvariants() {
        CustomField base = new CustomField(null, 1L, "k", "名称", CustomFieldType.TEXT, null, 0);
        assertThat(base.isPlanScoped()).isTrue();
        assertThat(base.validation()).isEqualTo(CustomFieldValidation.NONE);
        assertThat(new CustomField(null, null, "k", "名称", CustomFieldType.TEXT, null, 0)
            .isPlanScoped()).isFalse();

        assertBadField(null, "n", CustomFieldType.TEXT, 0);
        assertBadField(" ", "n", CustomFieldType.TEXT, 0);
        assertBadField("x".repeat(51), "n", CustomFieldType.TEXT, 0);
        assertBadField("k", null, CustomFieldType.TEXT, 0);
        assertBadField("k", " ", CustomFieldType.TEXT, 0);
        assertBadField("k", "名".repeat(101), CustomFieldType.TEXT, 0);
        assertBadField("k", "n", null, 0);
        assertBadField("k", "n", CustomFieldType.TEXT, -1);
    }

    @Test
    @DisplayName("必填语义：null 与空白都算未填；非必填时空值直接通过")
    void requiredAndBlank() {
        CustomField required = field(CustomFieldType.TEXT,
            new CustomFieldValidation(true, null, null, null, null, null, null));
        assertThat(required.validateValue(null)).isEqualTo("不能为空");
        assertThat(required.validateValue("   ")).isEqualTo("不能为空");

        CustomField optional = field(CustomFieldType.TEXT,
            new CustomFieldValidation(false, 3, null, null, null, null, null));
        assertThat(optional.validateValue(null)).isNull();
        assertThat(optional.validateValue("")).isNull();
    }

    @Test
    @DisplayName("TEXT：非文本类型不放行、长度与正则按 find 语义（非整串匹配）")
    void textRules() {
        CustomField field = field(CustomFieldType.TEXT,
            new CustomFieldValidation(false, 2, 4, "^[A-Z]", null, null, null));
        assertThat(field.validateValue(12)).isEqualTo("应为文本");
        assertThat(field.validateValue("A")).isEqualTo("长度不能小于 2");
        assertThat(field.validateValue("ABCDE")).isEqualTo("长度不能大于 4");
        assertThat(field.validateValue("Abc")).isNull();
        assertThat(field.validateValue("aBc")).isEqualTo("不匹配格式 ^[A-Z]");

        CustomField exact = field(CustomFieldType.TEXT,
            new CustomFieldValidation(false, null, null, "\\d+", null, null, null));
        assertThat(exact.validateValue("abc123")).isNull();
    }

    @Test
    @DisplayName("NUMBER：字符串数值可解析，非数值/NaN 不放行，范围闭区间")
    void numberRules() {
        CustomField field = field(CustomFieldType.NUMBER,
            new CustomFieldValidation(false, null, null, null, new BigDecimal("1.5"),
                new BigDecimal("9"), null));
        assertThat(field.validateValue("2")).isNull();
        assertThat(field.validateValue(9)).isNull();
        assertThat(field.validateValue(new BigDecimal("1.5"))).isNull();
        assertThat(field.validateValue("1.49")).isEqualTo("不能小于 1.5");
        assertThat(field.validateValue(9.1)).isEqualTo("不能大于 9");
        assertThat(field.validateValue("abc")).isEqualTo("应为数值");
        assertThat(field.validateValue(Double.NaN)).isEqualTo("应为数值");
        assertThat(field.validateValue(true)).isEqualTo("应为数值");
    }

    @Test
    @DisplayName("DATE：只认 yyyy-MM-dd 与 LocalDate，非法日期与带时间串不放行")
    void dateRules() {
        CustomField field = field(CustomFieldType.DATE, CustomFieldValidation.NONE);
        assertThat(field.validateValue("2026-12-27")).isNull();
        assertThat(field.validateValue(LocalDate.of(2026, 12, 27))).isNull();
        assertThat(field.validateValue("2026-2-3")).isEqualTo("应为日期（yyyy-MM-dd）");
        assertThat(field.validateValue("2026-02-30")).isEqualTo("应为日期（yyyy-MM-dd）");
        assertThat(field.validateValue("2026-12-27T08:00:00")).isEqualTo("应为日期（yyyy-MM-dd）");
        assertThat(field.validateValue(20261227)).isEqualTo("应为日期（yyyy-MM-dd）");
    }

    @Test
    @DisplayName("ENUM：必须在选项集内；未配选项时任何非空值都拒绝")
    void enumRules() {
        CustomField field = field(CustomFieldType.ENUM,
            new CustomFieldValidation(false, null, null, null, null, null, List.of("高", "中")));
        assertThat(field.validateValue("高")).isNull();
        assertThat(field.validateValue("低")).isEqualTo("不在选项集内：低");
        assertThat(field.validateValue(1)).isEqualTo("应为选项文本");

        CustomField noOptions = field(CustomFieldType.ENUM, CustomFieldValidation.NONE);
        assertThat(noOptions.validateValue("任何值")).isEqualTo("枚举字段未配置选项");
    }

    private static CustomField field(CustomFieldType type, CustomFieldValidation validation) {
        return new CustomField(null, 1L, "k", "名称", type, validation, 0);
    }

    private static void assertBad(org.assertj.core.api.ThrowableAssert.ThrowingCallable callable) {
        assertThatThrownBy(callable)
            .isInstanceOf(BusinessException.class)
            .satisfies(e -> assertThat(((BusinessException) e).code())
                .isEqualTo(ErrorCode.E30505));
    }

    private static void assertBadField(String key, String name, CustomFieldType type, int sortNo) {
        assertBad(() -> new CustomField(null, 1L, key, name, type, null, sortNo));
    }
}
