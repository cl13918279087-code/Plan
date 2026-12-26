package com.bank.cutplan.task.domain.model;

/**
 * 计划时间的来源（需求 V2.0 §4.26，切片 S-13）。
 *
 * <p>存在的理由：{@code timeLocked} 是个二值开关，「系统算的」和「人手工钉的」在它眼里长得一样。
 * 看板问「这个日期是谁定的、什么时候定的」时只能靠审计日志翻，答不上来。
 *
 * <p>两者语义的差别正是不能合并成 {@code timeLocked} 的原因：
 * <ul>
 *   <li>锁定（{@code timeLocked}）= 不许动：工期变了也不反映</li>
 *   <li>人工（{@code MANUAL}）= 以此为准：按 MSO 约束建模，工期变了完成时间要跟着走</li>
 * </ul>
 */
public enum TimeSource {
    /** 由排程推算得出（重算可覆盖）。 */
    SCHEDULED,
    /** 人工指定（按 MSO 约束建模，重算与之冲突时报 E30413，不静默覆盖）。 */
    MANUAL
}
