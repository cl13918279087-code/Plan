package com.bank.cutplan.formula.domain.model;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.util.Locale;
import java.util.Objects;

/**
 * 汇总行聚合方式（4.20，F-4.20.1）。
 *
 * <p>五种方式对字段类型有硬约束：文本不能求和/求平均（没有意义的数字），
 * 日期只能取 min/max（"两个日期相加"不是业务概念）。约束在这里集中声明，
 * 调用方不各自 if，避免前端允许 SUM 而后端算出乱值。
 */
public enum AggregationFunction {

    /** 求和。仅数值。 */
    SUM,
    /** 平均。仅数值。 */
    AVG,
    /** 最小值。数值或日期（日期按 epoch 毫秒比较）。 */
    MIN,
    /** 最大值。数值或日期。 */
    MAX,
    /** 计数（非空值个数）。任意类型。 */
    COUNT;

    /** 被聚合列的值类型。公式列当前恒为 {@link #NUMBER}。 */
    public enum ValueType {
        /** 数值。 */
        NUMBER,
        /** 日期。 */
        DATE,
        /** 文本。 */
        TEXT
    }

    /**
     * 该聚合方式是否支持给定的值类型。
     *
     * @param type 列值类型
     * @return 支持返回 true
     */
    public boolean supports(ValueType type) {
        Objects.requireNonNull(type, "type");
        return switch (this) {
            case SUM, AVG -> type == ValueType.NUMBER;
            case MIN, MAX -> type == ValueType.NUMBER || type == ValueType.DATE;
            case COUNT -> true;
        };
    }

    /**
     * 解析外部传入的聚合方式（大小写不敏感）。
     *
     * @param raw 原始文本
     * @return 聚合方式
     */
    public static AggregationFunction parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BusinessException(ErrorCode.E10001, "聚合方式不能为空");
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(ErrorCode.E10001, "不支持的聚合方式：" + raw);
        }
    }
}
