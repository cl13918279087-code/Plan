package com.bank.cutplan.formula.domain.model;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;

/**
 * 求值上下文：一行任务能看到的字段值（T-S5-02）。
 *
 * <p>数值与日期分开存：工期、金额这类是数值，计划开始/完成是日期，
 * 两者混在一个 Map 里求值时就得靠 instanceof 判类型，
 * 而 {@code DAYS({计划开始}, {计划完成})} 需要的正是「这两个键是日期」这个事实。
 *
 * <p>字段不存在一律抛 E30504 而不是当成 0：公式引用了拼错的键，
 * 静默算成 0 会让整列数据看着「有值」却全错，比直接报错难查得多。
 */
public record FormulaContext(Map<String, BigDecimal> numbers, Map<String, LocalDate> dates) {

    public FormulaContext {
        numbers = Map.copyOf(numbers);
        dates = Map.copyOf(dates);
    }

    /** 空上下文，用于纯字面量公式与配置期校验。 */
    public static FormulaContext empty() {
        return new FormulaContext(Map.of(), Map.of());
    }

    /**
     * 取数值字段。
     *
     * @param key 字段键
     * @return 字段值
     * @throws BusinessException 字段不存在（E30504）
     */
    public BigDecimal number(String key) {
        BigDecimal value = numbers.get(key);
        if (value == null) {
            throw new BusinessException(ErrorCode.E30504, key);
        }
        return value;
    }

    /**
     * 取日期字段。
     *
     * @param key 字段键
     * @return 字段值
     * @throws BusinessException 字段不存在或不是日期（E30504）
     */
    public LocalDate date(String key) {
        LocalDate value = dates.get(key);
        if (value == null) {
            throw new BusinessException(ErrorCode.E30504, key);
        }
        return value;
    }
}