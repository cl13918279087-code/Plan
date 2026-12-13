package com.bank.cutplan.schedule.domain.model;

import com.bank.cutplan.task.domain.model.TimeRange;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * 一条字段级变更（T-S2-08）。
 *
 * <p>以字符串保存新旧值而不是强类型：三个字段的类型不同（时刻 / 时刻 / 分钟数），
 * 落库又是同一张 {@code text} 列，强行泛型只会让仓储层多一层转换。
 * 类型语义由 {@link ChangeField} 保证，读写各在一处收口。
 *
 * <p>{@code afterVersion} 是撤销时的比对依据：撤销前必须确认任务版本仍是
 * 「本次变更后的版本」，否则说明中间有人改过，直接回退会覆盖别人的修改。
 */
public record ChangeItem(
    Long id,
    Long changeSetId,
    Long taskPk,
    ChangeField field,
    String beforeValue,
    String afterValue,
    int afterVersion
) {

    public ChangeItem {
        Objects.requireNonNull(taskPk, "taskPk");
        Objects.requireNonNull(field, "field");
        if (afterVersion < 0) {
            throw new IllegalArgumentException("afterVersion 不能为负：" + afterVersion);
        }
    }

    /** 时刻类字段（plan_start / plan_finish）。{@code before} 为 null 表示此前没有计划时间。 */
    public static ChangeItem ofTime(Long taskPk, ChangeField field, Instant before, Instant after,
                                    int afterVersion) {
        if (field == ChangeField.DURATION_MINUTES) {
            throw new IllegalArgumentException("时长字段请用 ofDuration：" + field);
        }
        Objects.requireNonNull(after, "after");
        return new ChangeItem(null, null, taskPk, field,
            before == null ? null : before.toString(), after.toString(), afterVersion);
    }

    /** 工期字段。 */
    public static ChangeItem ofDuration(Long taskPk, Duration before, Duration after, int afterVersion) {
        Objects.requireNonNull(after, "after");
        return new ChangeItem(null, null, taskPk, ChangeField.DURATION_MINUTES,
            before == null ? null : String.valueOf(before.toMinutes()),
            String.valueOf(after.toMinutes()), afterVersion);
    }

    /** 从 {@link TimeRange} 差异生成开始/完成两项；区间完全一致时返回空列表。 */
    public static java.util.List<ChangeItem> ofShift(Long taskPk, TimeRange before, TimeRange after,
                                                    int afterVersion) {
        Objects.requireNonNull(after, "after");
        Instant beforeStart = before == null ? null : before.start();
        Instant beforeFinish = before == null ? null : before.finish();
        return java.util.List.of(
            ofTime(taskPk, ChangeField.PLAN_START, beforeStart, after.start(), afterVersion),
            ofTime(taskPk, ChangeField.PLAN_FINISH, beforeFinish, after.finish(), afterVersion));
    }

    /** 撤销用的反向项：新旧值互换，版本取撤销后的新版本。 */
    public ChangeItem reversed(int reversedVersion) {
        return new ChangeItem(null, null, taskPk, field, afterValue, beforeValue, reversedVersion);
    }

    /** 是否属于某个任务。 */
    public boolean belongsTo(Long pk) {
        return taskPk.equals(pk);
    }
}
