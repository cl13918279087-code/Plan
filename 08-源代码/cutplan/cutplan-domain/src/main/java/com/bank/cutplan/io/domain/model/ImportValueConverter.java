package com.bank.cutplan.io.domain.model;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;

/**
 * 导入值转换（T-S4-04）。
 *
 * <p>单元格里的东西都是「文本或数字」，要变成领域值只有一条路：
 * 按字段类型转，转不动就报错。<b>不做静默兜底</b>——
 * 把「2.5 天」悄悄当成 2 分钟写进库，比导入失败严重得多。
 */
public final class ImportValueConverter {

    /** 中文 Excel 常见的日期写法：2026/12/14。 */
    private static final DateTimeFormatter SLASH_DATE = DateTimeFormatter.ofPattern("yyyy/M/d");

    private ImportValueConverter() {
    }

    /**
     * 字段对应的单元格类型。
     *
     * @param field 字段名
     * @return 类型；未知字段按文本处理
     */
    public static CellType typeOf(String field) {
        return switch (field) {
            case "plan_start", "plan_finish" -> CellType.DATETIME;
            case "duration_minutes", "progress" -> CellType.NUMBER;
            case "is_milestone", "time_locked" -> CellType.BOOLEAN;
            default -> CellType.TEXT;
        };
    }

    /**
     * 把单元格值转成规范文本。
     *
     * <p>为什么统一转成文本再存：导入行是「原样保留业务方填的内容」，
     * 保留文本才不会在改一次格式时被悄悄改数；
     * 真要落库时（T-S4-05 应用）再按类型转一次，那时用的是同一套转换规则。
     *
     * @param type  字段类型
     * @param value 单元格值
     * @return 规范文本；空单元格返回 null
     * @throws IllegalArgumentException 转换不了
     */
    public static String toText(CellType type, Object value) {
        Object converted = convert(type, value);
        return converted == null ? null : stringify(type, converted);
    }

    /**
     * 把单元格值转成领域值。
     *
     * @param type  字段类型
     * @param value 单元格值（可能是字符串、数字或 null）
     * @return 转换后的值；空单元格返回 null
     * @throws IllegalArgumentException 转换不了
     */
    public static Object convert(CellType type, Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof String text && text.isBlank()) {
            // 空单元格当作「这一列没填」，而不是错误
            return null;
        }
        return switch (type) {
            case TEXT -> String.valueOf(value).trim();
            case NUMBER -> toNumber(value);
            case DATE -> toDate(value);
            case DATETIME -> toDateTime(value);
            case BOOLEAN -> toBoolean(value);
            case DURATION -> toNumber(value);
            case FORMULA -> String.valueOf(value).trim();
        };
    }

    /** 把领域值转回规范文本。 */
    private static String stringify(CellType type, Object converted) {
        if (converted instanceof LocalDateTime dateTime) {
            // 零点仍是纯日期：业务方只填日期的旧模板回写后要长得跟上一次一样，
            // 不能因为内部改成 DATETIME 就平白多出一截 T00:00
            return dateTime.toLocalTime().equals(java.time.LocalTime.MIDNIGHT)
                ? dateTime.toLocalDate().toString()
                : dateTime.toString();
        }
        if (converted instanceof LocalDate date) {
            return date.toString();
        }
        if (converted instanceof BigDecimal number) {
            return number.stripTrailingZeros().toPlainString();
        }
        if (converted instanceof Boolean bool) {
            return bool ? "true" : "false";
        }
        return String.valueOf(converted);
    }

    private static BigDecimal toNumber(Object value) {
        if (value instanceof BigDecimal number) {
            return number;
        }
        if (value instanceof Number number) {
            return BigDecimal.valueOf(number.doubleValue());
        }
        try {
            return new BigDecimal(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("不是数字：" + value);
        }
    }

    private static LocalDate toDate(Object value) {
        if (value instanceof LocalDate date) {
            return date;
        }
        if (value instanceof LocalDateTime dateTime) {
            return dateTime.toLocalDate();
        }
        if (value instanceof java.util.Date date) {
            return date.toInstant().atZone(java.time.ZoneId.systemDefault()).toLocalDate();
        }
        String text = String.valueOf(value).trim();
        try {
            return LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            try {
                // 「2026-12-20 08:30」这类带时间的文本落在日期列：取日期部分，
                // 与 LocalDateTime 值走同一语义；丢掉时间不比报错更危险，反倒是不认
                // 中文 Excel 的常见输出才会让整批导入失败
                return LocalDateTime.parse(text.replace(' ', 'T')).toLocalDate();
            } catch (DateTimeParseException nested) {
                try {
                    return LocalDate.parse(text, SLASH_DATE);
                } catch (DateTimeParseException third) {
                    throw new IllegalArgumentException("不是日期：" + value);
                }
            }
        }
    }

    private static LocalDateTime toDateTime(Object value) {
        if (value instanceof LocalDateTime dateTime) {
            return dateTime;
        }
        if (value instanceof LocalDate date) {
            return date.atStartOfDay();
        }
        if (value instanceof java.util.Date date) {
            return LocalDateTime.ofInstant(date.toInstant(), java.time.ZoneId.systemDefault());
        }
        String text = String.valueOf(value).trim();
        // 带时间的写法先试，失败再退成纯日期（纯日期按零点）
        String isoish = text.replace(' ', 'T');
        for (String candidate : List.of(isoish, text)) {
            try {
                return LocalDateTime.parse(candidate);
            } catch (DateTimeParseException ignored) {
                // 继续试下一种
            }
        }
        try {
            return toDate(text).atStartOfDay();
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("不是日期时间：" + value);
        }
    }

    private static Boolean toBoolean(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        String text = String.valueOf(value).trim();
        if (List.of("是", "true", "1", "y", "yes").contains(text.toLowerCase(java.util.Locale.ROOT))) {
            return true;
        }
        if (List.of("否", "false", "0", "n", "no").contains(text.toLowerCase(java.util.Locale.ROOT))) {
            return false;
        }
        throw new IllegalArgumentException("不是布尔值：" + value);
    }
}
