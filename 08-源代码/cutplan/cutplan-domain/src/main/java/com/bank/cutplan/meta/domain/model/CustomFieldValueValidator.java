package com.bank.cutplan.meta.domain.model;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 自定义字段值校验（4.19.3）。
 *
 * <p>返回「第一条不满足的原因」而不是布尔值：保存/导入都要给用户一句能看懂的话，
 * 导入侧把它塞进 {@code E30602} 的行列错误清单。
 *
 * <p>空值语义：{@code null} 或空白文本视为「未填」；必填时返回原因，非必填时直接通过。
 * 因此非必填字段的其余约束只对非空值生效。
 */
final class CustomFieldValueValidator {

    private CustomFieldValueValidator() {
    }

    /**
     * 校验一个原始输入值。
     *
     * @return {@code null} 表示通过；否则为可读的失败原因
     */
    static String validate(CustomFieldType type, CustomFieldValidation validation, Object raw) {
        boolean blank = raw == null || (raw instanceof String text && text.isBlank());
        if (blank) {
            return validation.required() ? "不能为空" : null;
        }
        return switch (type) {
            case TEXT -> validateText(validation, raw);
            case NUMBER -> validateNumber(validation, raw);
            case DATE -> validateDate(validation, raw);
            case ENUM -> validateEnum(validation, raw);
        };
    }

    private static String validateText(CustomFieldValidation validation, Object raw) {
        if (!(raw instanceof String text)) {
            return "应为文本";
        }
        int length = text.length();
        if (validation.minLength() != null && length < validation.minLength()) {
            return "长度不能小于 " + validation.minLength();
        }
        if (validation.maxLength() != null && length > validation.maxLength()) {
            return "长度不能大于 " + validation.maxLength();
        }
        Pattern pattern = validation.compiledPattern();
        if (pattern != null && !pattern.matcher(text).find()) {
            return "不匹配格式 " + validation.pattern();
        }
        return null;
    }

    private static String validateNumber(CustomFieldValidation validation, Object raw) {
        BigDecimal number;
        if (raw instanceof BigDecimal decimal) {
            number = decimal;
        } else if (raw instanceof Number num) {
            try {
                number = new BigDecimal(num.toString());
            } catch (NumberFormatException e) {
                return "应为数值";
            }
        } else if (raw instanceof String text) {
            try {
                number = new BigDecimal(text.trim());
            } catch (NumberFormatException e) {
                return "应为数值";
            }
        } else {
            return "应为数值";
        }
        if (validation.minimum() != null && number.compareTo(validation.minimum()) < 0) {
            return "不能小于 " + validation.minimum().toPlainString();
        }
        if (validation.maximum() != null && number.compareTo(validation.maximum()) > 0) {
            return "不能大于 " + validation.maximum().toPlainString();
        }
        return null;
    }

    private static String validateDate(CustomFieldValidation validation, Object raw) {
        if (raw instanceof LocalDate) {
            return null;
        }
        if (!(raw instanceof String text)) {
            return "应为日期（yyyy-MM-dd）";
        }
        try {
            LocalDate.parse(text.trim());
        } catch (DateTimeParseException e) {
            return "应为日期（yyyy-MM-dd）";
        }
        return null;
    }

    private static String validateEnum(CustomFieldValidation validation, Object raw) {
        if (!(raw instanceof String text)) {
            return "应为选项文本";
        }
        List<String> options = validation.options();
        if (options.isEmpty()) {
            return "枚举字段未配置选项";
        }
        if (!options.contains(text)) {
            return "不在选项集内：" + text;
        }
        return null;
    }
}
