package com.bank.cutplan.formula.domain.model;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 公式可直接引用的基础字段白名单（T-S5-02）。
 *
 * <p>为什么用白名单而不是"任务对象上有什么就能引什么"：
 * 公式配置会长期存活并被复制到其他计划，一旦允许引用任意属性，
 * 重构任务模型就等于悄悄改掉别人线上公式的含义。白名单让"能引什么"成为契约。
 *
 * <p>值的类型只分两类：数值（参与四则运算）与日期（只参与 {@code DAYS}）。
 * 类型判断放在求值期而不是配置期：同一表达式可能既有合法行也有缺日期的行（未排期任务），
 * 配置期硬判类型会让"先配公式、后排期"这种正常流程走不通。
 */
public enum FormulaBaseField {

    /** 工期（分钟）。 */
    DURATION_MINUTES("duration_minutes", Kind.NUMBER),

    /** 完成百分比 0~100。 */
    PROGRESS("progress", Kind.NUMBER),

    /** 计划开始日期。 */
    PLAN_START("plan_start", Kind.DATE),

    /** 计划完成日期。 */
    PLAN_FINISH("plan_finish", Kind.DATE);

    /** 字段类型。 */
    public enum Kind {
        /** 数值。 */
        NUMBER,
        /** 日期。 */
        DATE
    }

    private static final Map<String, FormulaBaseField> BY_KEY = index();

    private final String key;
    private final Kind kind;

    FormulaBaseField(String key, Kind kind) {
        this.key = key;
        this.kind = kind;
    }

    /** 公式中书写的字段键。 */
    public String key() {
        return key;
    }

    /** 字段类型。 */
    public Kind kind() {
        return kind;
    }

    /** 按字段键查找；不是基础字段时返回 {@code null}。 */
    public static FormulaBaseField of(String key) {
        return BY_KEY.get(key);
    }

    private static Map<String, FormulaBaseField> index() {
        Map<String, FormulaBaseField> map = new LinkedHashMap<>();
        for (FormulaBaseField field : values()) {
            map.put(field.key, field);
        }
        return Map.copyOf(map);
    }
}