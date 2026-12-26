package com.bank.cutplan.schedule.domain.model;

/**
 * 截止日期三级预警（需求 V2.0 · 4.24）。
 *
 * <p>只读结果，不参与排程：截止日期是校验与预警用的业务红线，排程约束（FNLT / MFO）才影响结果。
 * 文案必须带数字（分钟差），否则用户只知道「超了」却不知道差多少。
 *
 * @param taskPk  任务主键
 * @param level   预警级别（超自身截止 / 超投产窗口 / 时差耗尽）
 * @param message 带数字的中文文案
 * @param minutes 数字口径：前两级为超出截止/投产窗口的分钟数（正数）；
 *                时差耗尽为总时差分钟数本身（0 或负数）
 */
public record DeadlineWarning(long taskPk, Level level, String message, long minutes) {

    /** 三级预警级别。 */
    public enum Level {
        /** 任务最早完成晚于自身截止日期。 */
        DEADLINE_EXCEEDED,
        /** 任务最早完成晚于投产窗口结束（cutover_finish）。 */
        CUTOVER_EXCEEDED,
        /** 总时差耗尽（<= 0，取自关键路径分析结果）。 */
        FLOAT_EXHAUSTED
    }
}
