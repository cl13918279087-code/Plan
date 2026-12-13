package com.bank.cutplan.schedule.domain.model;

/**
 * 变更项记录的字段（T-S2-08）。
 *
 * <p>只记时间三要素，不记名称、责任人、WBS：那些是任务自身的属性，
 * 变更集要回答的是「这次重排把哪些任务的时间改成了什么」，字段越窄，
 * 撤销时反向写回就越安全。{@code column} 与 DDL 的 {@code ck_change_field} 一一对应。
 */
public enum ChangeField {

    /** 计划开始时刻。 */
    PLAN_START("plan_start"),

    /** 计划完成时刻。 */
    PLAN_FINISH("plan_finish"),

    /** 工期（分钟）。 */
    DURATION_MINUTES("duration_minutes");

    private final String column;

    ChangeField(String column) {
        this.column = column;
    }

    /** 落库值。 */
    public String column() {
        return column;
    }

    /** 从落库值还原；未知值直接抛，避免脏数据被静默吞掉。 */
    public static ChangeField ofColumn(String column) {
        for (ChangeField field : values()) {
            if (field.column.equals(column)) {
                return field;
            }
        }
        throw new IllegalArgumentException("未知的变更字段：" + column);
    }
}
