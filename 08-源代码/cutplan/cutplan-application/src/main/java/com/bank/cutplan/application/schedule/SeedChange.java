package com.bank.cutplan.application.schedule;

import com.bank.cutplan.shared.BusinessException;
import com.bank.cutplan.shared.ErrorCode;
import java.time.Instant;
import java.util.Objects;

/**
 * 重算预览的变更种子（T-S2-09）。
 *
 * <p>两种形态，区别只在「改动是否已经落库」：
 * <ul>
 *   <li>只给 {@code taskPk} —— 该任务的改动已经保存（设计 A-10 的报文形态），
 *       预览只负责算出下游的级联影响</li>
 *   <li>带上拟改的时间或工期 —— 改动还没落库，预览把新值带进计算，
 *       让用户先看结果再决定保存还是取消（需求 F-4.4.3 的「仅预览不生效 / 取消」）</li>
 * </ul>
 *
 * <p>时间与工期同时给出时以时间为准：拖拽定的是位置，工期跟着单独填。
 * 把两者混在一起推算会得到一个用户没要求的完成时刻。
 */
public record SeedChange(Long taskPk, Instant planStart, Instant planFinish,
                          Integer durationMinutes) {

    public SeedChange {
        Objects.requireNonNull(taskPk, "taskPk");
        if ((planStart == null) != (planFinish == null)) {
            throw new BusinessException(ErrorCode.E30225);
        }
        if (durationMinutes != null && durationMinutes < 0) {
            throw new BusinessException(ErrorCode.E30501, String.valueOf(durationMinutes));
        }
    }

    /** 改动已落库，只算级联。 */
    public static SeedChange ofTask(Long taskPk) {
        return new SeedChange(taskPk, null, null, null);
    }

    /** 拟改计划时间（尚未落库）。 */
    public static SeedChange withTime(Long taskPk, Instant start, Instant finish) {
        return new SeedChange(taskPk, start, finish, null);
    }

    /** 拟改工期（尚未落库）。 */
    public static SeedChange withDuration(Long taskPk, int minutes) {
        return new SeedChange(taskPk, null, null, minutes);
    }

    /** 是否带了拟改的时间。 */
    public boolean hasProposedTime() {
        return planStart != null;
    }

    /** 是否带了拟改的工期。 */
    public boolean hasProposedDuration() {
        return durationMinutes != null;
    }
}
