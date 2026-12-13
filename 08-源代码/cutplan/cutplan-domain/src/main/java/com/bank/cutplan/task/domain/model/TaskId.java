package com.bank.cutplan.task.domain.model;

import com.bank.cutplan.shared.ErrorCode;
import com.bank.cutplan.shared.BusinessException;
import java.util.regex.Pattern;

/**
 * 6 位纯数字任务编号，创建后不可变（身份证，不是门牌号）。
 *
 * <p>为什么不用 {@code long}：编号要出现在导出表、通知、审计里，一旦是数字就会被
 * Excel 吃掉前导零；用字符串且强制 6 位，展示与存储天然一致。
 *
 * <p>上限 999999。超过说明业务规模已经超出本系统设计容量（5000 任务/计划 × 数百计划
 * 仍在量级内），此时应当扩位而不是静默溢出——扩位是破坏性变更，必须走 ADR。
 */
public final class TaskId implements Comparable<TaskId> {

    private static final Pattern FORMAT = Pattern.compile("^\\d{6}$");
    /** 编号池上限。6 位数字的天花板，到顶即须扩容。 */
    public static final long MAX_SEQ = 999_999L;

    private final String value;

    private TaskId(String value) {
        this.value = value;
    }

    /** 由已有字符串还原。格式不符抛 E30101。 */
    public static TaskId of(String raw) {
        if (raw == null || !FORMAT.matcher(raw).matches()) {
            throw new BusinessException(ErrorCode.E30101, String.valueOf(raw));
        }
        return new TaskId(raw);
    }

    /** 由序列值生成，零填充到 6 位。越界抛 E30102。 */
    public static TaskId ofSequence(long seq) {
        if (seq < 1 || seq > MAX_SEQ) {
            throw new BusinessException(ErrorCode.E30102, String.valueOf(seq));
        }
        return new TaskId(String.format("%06d", seq));
    }

    public String value() {
        return value;
    }

    public long asSequence() {
        return Long.parseLong(value);
    }

    @Override
    public int compareTo(TaskId o) {
        return value.compareTo(o.value);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        return o instanceof TaskId other && value.equals(other.value);
    }

    @Override
    public int hashCode() {
        return value.hashCode();
    }

    @Override
    public String toString() {
        return value;
    }
}
