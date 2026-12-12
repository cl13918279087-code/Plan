package com.bank.cutplan.task.domain.model;

/**
 * 排程约束类型。
 *
 * <p>ASAP 是默认值：不约束，尽早排。其余四种都绑定一个 {@code constraintDate}，
 * 语义见 {@code Scheduler} 正推：
 * <ul>
 *   <li>SNET — 不早于某时刻开始</li>
 *   <li>MSO  — 必须某时刻开始</li>
 *   <li>MFO  — 必须某时刻完成</li>
 *   <li>FNLT — 不晚于某时刻完成</li>
 * </ul>
 * 存枚举而非字符串：约束类型会参与排程分支，写错一个字母就静默按 ASAP 处理，
 * 那是最难查的一类 bug。
 */
public enum ConstraintType {
    ASAP,
    SNET,
    MSO,
    MFO,
    FNLT;

    /** 是否需要配套的 constraintDate。ASAP 不需要。 */
    public boolean requiresDate() {
        return this != ASAP;
    }
}
